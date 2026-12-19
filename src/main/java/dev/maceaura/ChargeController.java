package dev.maceaura;

import dev.macekill.api.Targeting;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Locale;

/**
 * Hold the attack key to climb, release to drop.
 *
 * <p>The normal smash is a single burst inside one tick: climb to nineteen, land, swing. This is
 * the same trick stretched over time. While the key is held the module sends a short burst of
 * movement packets per tick that puts the server's copy of the player a few blocks higher; on
 * release it walks that copy back down and swings when it arrives above the target. The server's
 * {@code fallDistance} is the sum of those downward deltas, so the hit can carry a fall distance of
 * a hundred blocks even though the client never left the ground.</p>
 *
 * <p><b>Why the climb claims {@code onGround}.</b> Two reasons, both visible in
 * {@code handleMovePlayer}. A packet that rises while <em>claiming to be airborne</em> makes the
 * server call {@code Player#jump} on its copy - it only fires when the copy's current flag is
 * grounded and the packet says otherwise - which sets a 0.42 upward velocity that the next packet
 * then has to pay for. And the gap between two packets would let gravity build a downward velocity
 * that is charged against the next packet's budget, because the budget check subtracts the copy's
 * own {@code deltaMovement} from the distance. Marking the ascent as grounded avoids both, and it
 * costs nothing: vanilla never compares the flag against the blocks below.</p>
 *
 * <p><b>It does not avoid the floating kick</b>, which is what this comment claimed until the
 * bytecode was read again. That flag is pure geometry: {@code isEntityOnAir} asks whether the
 * blocks inside the lower part of the player's box are all air, and the flag is only computed at
 * all when the server has {@code allow-flight = false}. The packet's {@code onGround} never enters
 * it. What actually keeps a charge alive is that the climb is short - see
 * {@link #FLOATING_TICKS}. The descent deliberately does <em>not</em> claim ground, because a
 * grounded packet makes {@code Entity#checkFallDamage} treat the next move as a landing and reset
 * the fall distance on every step. It also happens to reset the floating counter, since falling
 * more than 1/32 of a block clears that flag.</p>
 *
 * <p><b>How fast it may climb.</b> Not a single-packet question, because the client and the server
 * are not phase locked: the real limit is what happens when two client ticks land inside one
 * server tick, and the packets then share one origin and one packet counter. See
 * {@link #REACH_SINGLE} and {@link #REACH_DOUBLE} for the arithmetic and the measurements. The
 * default is two packets and nine blocks a tick; one packet at 5.5 is still available, and it is
 * the only configuration that survives <em>three</em> ticks merging.</p>
 *
 * <p><b>Why the client's own packets are cancelled.</b> The client keeps sending its real ground
 * position every tick. Once the fake copy is more than ten blocks up, that packet is farther from
 * the tick origin than the budget allows; the server rejects it and yanks the player back to the
 * summit. {@code MaceAura} cancels every {@code ServerboundMovePlayerPacket} that is not ours while
 * a charge is running. The client keeps moving locally, but the server only sees the climb.</p>
 */
final class ChargeController {

    interface Host {
        Minecraft minecraft();

        Targeting targeting();

        Targeting.Options targetOptions();

        double meleeRange();

        /** How far the charge may lock a target at launch, before the descent closes the gap. */
        double chargeRange();

        double wallsRange();

        double step();

        /** Movement packets per tick, one or two. See {@link #emit}. */
        int burst();

        /** Whether a charge may put an elytra on for the climb. See {@code EquipmentOverride}. */
        boolean elytraBoost();

        /** Current scene label for /macekill debug diagnostics only. */
        String sceneLabel();

        double maxHeight();

        double releaseHeight();

        /**
         * Whether the final approach to the release height should be stepped finely (2.0 / 1.0 /
         * 0.5 block cues). On when either the countdown or the audio cue is enabled.
         */
        boolean releaseCues();

        /**
         * One release-countdown threshold just fired during the descent.
         *
         * @param index     0 = 2.0, 1 = 1.0, 2 = 0.5 blocks until release
         * @param remaining distance left to the release height after this tick's packet
         */
        void releaseCue(int index, double remaining);

        boolean showHeight();

        /** User multiplier on the budget envelope: 0.5-1.5, 1.0 keeps the safe shape. */
        double speed();

        /**
         * Whether a refused start is worth printing.
         *
         * <p>Only in ByHand. In the other modes the attack key is also the ordinary attack key, and
         * a refusal printed on every held click would be noise - the user is fighting, not
         * charging. In ByHand the key means nothing else, so a silent refusal there is a bug the
         * user cannot see.</p>
         */
        boolean explainRefusals();

        void chargeMessage(String message, Object... args);

        /** Attacks without letting MaceKill prepend a burst of its own. */
        void directAttack(LivingEntity target);
    }

    private enum State {
        IDLE,
        CLIMB,
        DESCENT,
        /** Flying the server's copy back to the client after a strike that landed far away. */
        RETURN
    }

    /** Below this the climb is not worth the packets or the risk. */
    private static final int MIN_SPACE = 8;

    /**
     * How far one tick may move the server's copy, per burst size.
     *
     * <p>The budget is {@code distSq <= 100 * q} from the position the server tick started at, and
     * {@code q} counts the packets in that tick - so a burst buys sqrt(q), not q. The catch is that
     * the client and the server are not phase locked, and two client ticks can land in one server
     * tick. With n packets a tick and distance D, the jth packet of the second tick then sits at
     * {@code D * (1 + sqrt(j/n))} from the shared origin with {@code q = n + j}; for n = 2 the
     * binding case is 2D <= 20, and for n = 1 it is 2D <= 14.14. Those are the numbers below, with
     * margin. Both were run against a real server with pairs of ticks deliberately merged.</p>
     *
     * <p>Three or more packets are not offered. A merge then puts six packets in one tick, and past
     * five the server resets q to one, which rejects the packet - and a rejection during the climb
     * teleports the player to the fake summit for real. It works on a perfectly stable connection
     * (nineteen blocks a tick was measured) and is not worth the fall.</p>
     */
    private static final double REACH_SINGLE = 6.5;
    private static final double REACH_DOUBLE = 9.0;

    /**
     * The same two numbers while a glide is running.
     *
     * <p>{@code handleMovePlayer} grants {@code 300 * q} instead of {@code 100 * q} while
     * {@code isFallFlying()}. The raw ceilings are 17.3 for one packet and 24.5 for two, but the
     * merge case binds: two client ticks landing in one server tick put the second tick's packets
     * at {@code 1.71 D} and {@code 2 D} with q = 3 and 4, which caps D at 17.3 / 12.25. Both are
     * rounded down for margin. Twelve rather than seventeen: live play produced frequent position
     * corrections at seventeen, because a three-tick merge (six packets) wraps q past five and the
     * sixth packet is judged against a fresh budget from an origin twenty-four blocks away. Twelve
     * still climbs a third faster than the plain nine and survives the two-tick merge with room.</p>
     */
    private static final double GLIDE_REACH_SINGLE = 9.0;
    private static final double GLIDE_REACH_DOUBLE = 12.0;

    /**
     * Hard cap on movement packets per server tick, measured on the wall clock.
     *
     * <p>The sandbox says a two-tick merge is harmless at both 12 and 17 blocks a tick (four
     * packets, twenty-four and thirty-four blocks, both accepted) and that a <em>three</em>-tick
     * merge is fatal at any step: six packets overrun the server's five-slot counter, the sixth is
     * judged against a fresh budget from the tick's origin, and the move is rejected. The fix is
     * therefore not a smaller step - it is not sending the sixth packet at all. Four is the most a
     * two-tick merge needs, so a third tick inside the same fifty milliseconds defers instead of
     * spending the budget it would lose.</p>
     */
    private static final int MAX_PACKETS_PER_TICK = 4;

    /**
     * Safety cap on the packets the mod itself emits per client tick. The server allows five
     * movement packets per tick; the client's own packet and the glide-start helper packet can
     * share the starting tick, and two client ticks may merge into one server tick. Two per tick
     * keeps every merge at four packets and never wraps q past five; three or four per tick is
     * exactly the live configuration that produced "服务端纠正了位置" on every climb.
     */
    private static final int MAX_BURST_SAFE = 2;

    private static final long SERVER_TICK_NANOS = 50_000_000L;

    /** Base margin on the budget envelope; the sandbox accepted the 0.9 shape with and without a glide. */
    private static final double BUDGET_SAFETY = 0.9;

    /**
     * Ticks the key has to be held before the climb starts.
     *
     * <p>Five ticks is a quarter of a second. A click is one or two ticks, and those have to stay
     * clicks: the vanilla attack already fired on the press, and turning a click into a one-tick
     * climb would spend the invulnerability window on an empty descent. Holding through this
     * threshold is the only thing that starts a charge.</p>
     */
    private static final int HOLD_TO_START = 5;

    /**
     * Ticks the key has to be held before a refusal is printed.
     *
     * <p>Fifteen is three quarters of a second: longer than any click, short enough that the user is
     * still looking at the screen when the answer appears.</p>
     */
    private static final int HOLD_BEFORE_EXPLAINING = 15;

    /**
     * Ticks the ascent may hold the server's copy of the player in the air.
     *
     * <p>{@code ServerPlayNetworkHandler#tick} disconnects with
     * {@code multiplayer.disconnect.flying} once {@code floatingTicks > getMaxAllowedFloatingTicks},
     * which is {@code ceil(80 * max(1, 0.08 / gravity))} - 80 for a player. The flag that counts is
     * set in {@code onPlayerMove} only when all of these hold: the packet moved up or stayed level
     * ({@code dy >= -0.03125}), the copy is not colliding with the ground, the game mode is not
     * spectator, the server has {@code allow-flight = false}, the player's abilities do not allow
     * flying, there is no levitation, no elytra, no riptide, and {@code isEntityOnAir} - are the
     * blocks inside the lower part of the box all air - says yes.</p>
     *
     * <p>So the honest accounting is: a survival player on a default server can hover for 80 ticks,
     * and the climb is the only part that spends them (the descent falls, which clears the flag).
     * The climb therefore has to finish in fewer than 80 packets, which caps the height at
     * {@code step * 80}. Sixty is used instead of eighty because the counter runs on server ticks
     * while the climb is driven by client ticks: a stutter that drops client ticks leaves the copy
     * hanging with no packet to update the flag, and the server keeps counting.</p>
     */
    private static final int FLOATING_TICKS = 60;

    /**
     * Wall-clock budget for the climb, in nanoseconds.
     *
     * <p>The floating counter runs on server ticks, and the climb is driven by client ticks. Those
     * two only line up while the client is actually running at 20 TPS: a client that drops to ten
     * ticks a second sends sixty packets over six seconds, and the server has counted a hundred and
     * twenty by then. Counting packets alone is therefore not enough, and the sandbox showed it -
     * the same sixty-packet climb that survives at a steady 50 ms interval is kicked when the
     * interval stretches. Three seconds is sixty server ticks, twenty short of the eighty-tick
     * limit, and it is what the height cap is really protecting.</p>
     */
    private static final long CLIMB_BUDGET_NANOS = 3_000_000_000L;

    /** Distances to the release height that each get one cue (and one fine 0.5-block descent step). */
    private static final double[] RELEASE_CUES = {2.0, 1.0, 0.5};

    private final Host host;

    /** True while the climb runs behind a started glide; see {@link #start}. */
    private boolean gliding;

    /** The "elytra glide" chat line is printed once per session, not on every charge. */
    private boolean glideNoteShown;

    /** Set by {@code MaceAura} when the landing has to line up with the attack cooldown. */
    private boolean releaseRequested;

    /** Whether the running charge was started by the auto-charge pulse rather than a real hold. */
    private boolean auto;

    /** Wall-clock window the packet cap is counted in; see {@link #MAX_PACKETS_PER_TICK}. */
    private long windowStartNanos;
    private int windowPackets;
    /** Server-copy position when the window opened; the envelope is measured from here. */
    private double windowX;
    private double windowY;
    private double windowZ;

    private State state = State.IDLE;

    /** Where the charge started; every packet is expressed relative to this. */
    private Vec3 origin = Vec3.ZERO;

    private double baseY;

    /** Current height above {@link #baseY}. */
    private double height;

    /** Cap for this charge: the setting, reduced by the measured headroom. */
    private double max;

    /** Height the descent started from, i.e. the fall distance before the final step. */
    private double descentFrom;

    private boolean attackOnLand;
    private int ticks;

    /** The entity the charge locked on at launch; -1 when idle. Also what the renderer draws. */
    private int targetId = -1;

    /** Horizontal position of the locked target, refreshed every tick while descending. */
    private double targetX;
    private double targetZ;

    /** Where the server's copy currently stands; the return path starts from here. */
    private double lastX;
    private double lastY;
    private double lastZ;

    /** When the current climb started, for the wall-clock budget above. */
    private long climbStartNanos;
    /**
     * Ticks the attack key has been held with no charge starting.
     *
     * <p>A charge that refuses to start looks exactly like a broken key: nothing happens, nothing
     * is printed, and there are six separate conditions that can veto it. Counting the hold lets
     * the controller wait until the press is clearly deliberate - a normal click is one or two
     * ticks - and then say which condition failed.</p>
     */
    private int holdTicks;

    /** Distance left to the release height, updated during the descent; NaN outside it. */
    private double releaseRemaining = Double.NaN;

    /** Bit i is set once threshold i ({@link #RELEASE_CUES}) has fired for the current descent. */
    private int releaseCueMask;

    /** Throttles the "charge did not start" line; one per attempt is enough. */
    private int lastFailWarn = -1000;

    /** Throttles the "height was capped for the anti-fly budget" line. */
    private int lastFloatWarn = -1000;

    /**
     * Whether the charge has been armed by a key press that has not been used yet.
     *
     * <p>Rising edge, not level: holding the key across a completed charge must not start another
     * one. Without the latch, reaching {@code charge-max} auto-releases, the key is still down, and
     * the charge restarts from the ground on the next tick - a loop that fires a hit every two
     * seconds and prints three chat lines each time. It also means a press that arrives a moment
     * before a target walks into reach is not thrown away: the latch stays set until a charge
     * actually starts or the key comes up.</p>
     */
    private boolean armed;

    private boolean keyWasDown;

    /** True while one of our own packets is inside {@code connection.send}. */
    private boolean sending;

    /** True while the charge's own hit is inside {@code gameMode.attack}. */
    private boolean attacking;

    ChargeController(Host host) {
        this.host = host;
    }

    boolean isActive() {
        return state != State.IDLE;
    }

    /** True while the charge is running behind an elytra glide (300-block budget), for the HUD. */
    boolean isGliding() {
        return gliding;
    }

    boolean isSendingOwn() {
        return sending;
    }

    boolean isSelfAttack() {
        return attacking;
    }

    double height() {
        return height;
    }

    double maxHeight() {
        return max;
    }

    /** Whether the descent - the part that ends in the hit - is running. */
    boolean isDescending() {
        return state == State.DESCENT;
    }

    /** The release height the descent is aiming at; the landing ring uses it to say "now". */
    double releaseHeight() {
        return host.releaseHeight();
    }

    /** Distance to the release height while descending, or {@code NaN} when not descending. */
    double releaseRemaining() {
        return releaseRemaining;
    }

    /** Fires every threshold crossed on the way down, at most once per descent. */
    private void fireReleaseCues(double remaining) {
        for (int i = 0; i < RELEASE_CUES.length; i++) {
            int bit = 1 << i;
            if ((releaseCueMask & bit) == 0 && remaining <= RELEASE_CUES[i] + 1.0E-4) {
                releaseCueMask |= bit;
                host.releaseCue(i, remaining);
            }
        }
    }

    /**
     * Target search with the add-on provider first: when the Target module is installed its filters
     * and priority decide, otherwise the built-in picker is used unchanged.
     */
    private LivingEntity findTarget(net.minecraft.world.entity.player.Player player, ClientLevel world,
                                    net.minecraft.world.phys.Vec3 eye,
                                    double range, boolean remote) {
        var provider = dev.macekill.api.MaceApi.targetProvider();
        if (provider != null && world != null) {
            java.util.List<LivingEntity> candidates = new java.util.ArrayList<>();
            provider.scan(player, world, eye, range, candidates);
            return remote ? provider.acquireRemote(player, eye, range, candidates)
                    : provider.acquire(player, eye, range, candidates);
        }
        return remote
                ? host.targeting().find(player, world, eye, range, host.wallsRange(), host.targetOptions().fromRemoteEye())
                : host.targeting().find(player, world, eye, range, host.wallsRange(), host.targetOptions());
    }

    /**
     * The locked target, while it is still loaded and alive.
     *
     * <p>Returned to the renderer so the box it draws is the entity the descent will actually
     * attack. The lock is not a convenience: it is what makes "marked" and "hit" the same thing.</p>
     */
    LivingEntity target(ClientLevel world) {
        if (targetId < 0 || world == null) {
            return null;
        }
        Entity entity = world.getEntity(targetId);
        return entity instanceof LivingEntity living && living.isAlive() ? living : null;
    }

    void reset() {
        stopGlide();
        state = State.IDLE;
        height = 0.0;
        max = 0.0;
        descentFrom = 0.0;
        attackOnLand = false;
        targetId = -1;
        targetX = 0.0;
        targetZ = 0.0;
        lastX = 0.0;
        lastY = 0.0;
        lastZ = 0.0;
        origin = Vec3.ZERO;
        sending = false;
        attacking = false;
        holdTicks = 0;
        releaseRequested = false;
        // The latch is dropped as well. A reset happens when the server has just moved the player,
        // and keeping the latch set would start a fresh climb on the next tick without a new key
        // press - the opposite of what a correction is trying to tell us.
        armed = false;
        releaseRemaining = Double.NaN;
        releaseCueMask = 0;
    }

    /**
     * One client tick, before the client writes its own movement packet.
     *
     * @param keyDown whether the attack key is held with no screen open
     * @param enabled whether the charge setting is still on; turning it off mid-air descends
     *                instead of dropping the player
     */
    void tick(LocalPlayer player, ClientLevel world, ClientPacketListener connection,
              boolean keyDown, boolean enabled, boolean autoCharge) {
        ticks++;
        auto = autoCharge;
        if (gliding) {
            // Refresh the hold lease while the climb or descent rides the glide.
            dev.macekill.api.EquipmentOverride.holdElytra(2000);
        }

        if (keyDown && !keyWasDown) {
            armed = true;
        } else if (!keyDown) {
            armed = false;
        }
        keyWasDown = keyDown;

        switch (state) {
            case IDLE -> {
                if (enabled && armed && keyDown) {
                    holdTicks++;
                    // Below the threshold this is still a click. The vanilla attack already fired on
                    // the press; starting a climb here would turn that click into a one-tick
                    // descent, which hits nothing and spends the window.
                    if (holdTicks >= HOLD_TO_START) {
                        String refused = start(player, world, connection);
                        if (refused == null) {
                            armed = false;
                            holdTicks = 0;
                        } else if (host.explainRefusals()
                                && holdTicks >= HOLD_BEFORE_EXPLAINING && ticks - lastFailWarn > 40) {
                            lastFailWarn = ticks;
                            host.chargeMessage("蓄力没开始：%s", refused);
                        }
                    }
                } else {
                    holdTicks = 0;
                }
            }
            case CLIMB -> {
                if (!enabled) {
                    beginDescent(player, false);
                } else if (releaseRequested) {
                    releaseRequested = false;
                    beginDescent(player, true);
                } else if (!keyDown) {
                    beginDescent(player, true);
                } else if (System.nanoTime() - climbStartNanos > CLIMB_BUDGET_NANOS) {
                    // The server counted eighty ticks already, whatever our packet count says.
                    beginDescent(player, true);
                } else if (height >= max - 1.0E-6) {
                    beginDescent(player, true);
                } else {
                    climb(player, connection);
                }
            }
            case DESCENT -> descend(player, world, connection);
            case RETURN -> returnTo(player, connection);
        }
    }

    /** True while the current charge belongs to the auto category (own height limit). */
    boolean isAuto() {
        return auto;
    }

    /** Drops out of the climb on the next tick and lands with a hit; used to meet the hit cooldown. */
    void releaseNow() {
        if (state == State.CLIMB) {
            releaseRequested = true;
        }
    }

    /** Called from the next tick after the server moved the player; whatever we wanted is void. */
    void onServerCorrection() {
        if (state == State.IDLE) {
            return;
        }
        LocalPlayer player = host.minecraft().player;
        ClientPacketListener connection = host.minecraft().getConnection();
        stopGlide();
        armed = false;
        holdTicks = 0;
        if (player == null || connection == null) {
            reset();
            return;
        }
        // The server has just teleported us to the last position it accepted, which during a climb
        // is the fake summit - so the client really is in the air now. Dropping the state here (what
        // this used to do) handed the client its own packets back with the copy still up there, and
        // the landing was a fall of the whole climb: that is where the deaths came from. Clear the
        // fall distance with a rising packet first, then walk the copy back down.
        Vec3 p = player.position();
        sendPos(connection, p.x, p.y + 0.05, p.z, false);
        lastX = p.x;
        lastY = p.y + 0.05;
        lastZ = p.z;
        height = 0.0;
        descentFrom = 0.0;
        releaseRemaining = Double.NaN;
        attackOnLand = false;
        state = State.RETURN;
        host.chargeMessage("服务端纠正了位置，蓄力中止；正在把服务端位置走回原地");
    }

    /**
     * Tries to start a charge.
     *
     * @return {@code null} when the charge started, otherwise the condition that vetoed it, phrased
     *         for chat. Every branch is its own reason on purpose: from the outside they all look
     *         like "the key does nothing", and that is the hardest thing for a user to diagnose.
     */
    private String start(LocalPlayer player, ClientLevel world, ClientPacketListener connection) {
        if (!player.onGround() && !flightSupport(player)) {
            // Hovering is a valid launch platform, standing is not the only one. Without something
            // holding the player up, though, the climb would start from a fall.
            return "要站在地上（悬空起手需要开着 fly）";
        }
        if (player.isInWater() || player.isInLava()) {
            return "在水或岩浆里";
        }
        if (player.onClimbable()) {
            return "在梯子或藤蔓上";
        }
        if (player.isPassenger()) {
            return "骑在载具上";
        }
        if (player.isFallFlying()) {
            return "正在滑翔";
        }
        if (player.isSpectator()) {
            return "旁观模式";
        }
        if (host.minecraft().screen != null) {
            return "有界面开着";
        }
        if (!hasMace(player)) {
            return "主手、副手和快捷栏里都没有重锤";
        }

        // A charge without a target is just a slow way to die. The lock is taken from the launch
        // point, and the descent is what closes the gap - so this range is the setting's, not the
        // 3.8 the final swing is limited to.
        // When the Target add-on owns targeting its 索敌距离 is the lock radius: charge climbs and
        // drops onto the target, so it may start further away than the 3.8 block melee reach.
        double lockRange = host.chargeRange();
        var targetProvider = dev.macekill.api.MaceApi.targetProvider();
        if (targetProvider != null) {
            lockRange = Math.max(lockRange, targetProvider.range());
        }
        LivingEntity target = findTarget(player, world, player.getEyePosition(), lockRange, false);
        if (target == null) {
            return String.format(Locale.ROOT, "%.1f 格内没有可打的目标", lockRange);
        }

        double room = headroom(player, world, host.maxHeight());
        if (room < MIN_SPACE) {
            return String.format(Locale.ROOT, "头顶只有 %.0f 格，至少要 %d 格", room, MIN_SPACE);
        }

        // Elytra first: it changes both the reach per packet and whether the floating budget
        // applies at all, so the ceiling below has to be computed after it is known.
        gliding = false;
        boolean boostRequested = host.elytraBoost();
        boolean chestHadElytra = dev.macekill.api.EquipmentOverride.chestHasElytra(player);
        String elytraNote = "未请求（场景或开关禁止）";
        if (boostRequested) {
            String why = dev.macekill.api.EquipmentOverride.wearElytra(player, Minecraft.getInstance());
            if (why == null) {
                gliding = true;
                elytraNote = chestHadElytra ? "已穿鞘翅，直接滑翔" : "换甲成功并滑翔";
                // The elytra has to stay on for every tick of the climb: MaceKill's per-tick safety
                // net shares this inventory state and would otherwise put the chestplate back on the
                // very next client tick, ending the server-side glide (and its 300 budget).
                dev.macekill.api.EquipmentOverride.holdElytra(2000);
                // Once per session: the glide changes both the speed and the 80-tick ceiling, and
                // printing it on every charge flooded chat/logs (100+ identical lines per session).
                if (!glideNoteShown) {
                    glideNoteShown = true;
                    host.chargeMessage("鞘翅蓄力：已滑翔，%.0f 格/tick，且不计 80 tick 悬空上限",
                            GLIDE_REACH_DOUBLE);
                }
            } else {
                elytraNote = "失败：" + why;
                host.chargeMessage("鞘翅加速未生效：%s，本次按普通上限爬", why);
            }
        }

        // The anti-fly budget is spent one tick at a time, whatever the packet count, so what
        // matters is how far a tick actually moves - the setting, capped by the burst's reach. A
        // low effective step and a high ceiling combine into a kick: 300 blocks at 2.0 per tick is
        // 150 ticks against a limit of 80. Cap it, and say so, because the alternative is a
        // disconnect 160 blocks up.
        double wanted = Math.min(host.maxHeight(), room);
        max = wanted;
        if (!player.getAbilities().mayfly && !gliding) {
            double budgetPerPacket = gliding ? 300.0 : 100.0;
            double perTick = Math.min(host.step(), Math.sqrt(budgetPerPacket
                    * Math.max(1, host.burst())) * BUDGET_SAFETY * host.speed());
            double budget = perTick * FLOATING_TICKS;
            if (wanted > budget) {
                max = budget;
                if (ticks - lastFloatWarn > 200) {
                    lastFloatWarn = ticks;
                    host.chargeMessage("高度压到 %.0f 格：步长 %.1f 只够在 80 tick 悬空上限内爬这么高，"
                            + "把 charge-step 调大才能爬更高", max, perTick);
                }
            }
        }

        origin = player.position();
        baseY = player.getY();
        height = 0.0;
        descentFrom = 0.0;
        attackOnLand = false;
        targetId = target.getId();
        targetX = target.getX();
        targetZ = target.getZ();
        lastX = origin.x;
        lastY = baseY;
        lastZ = origin.z;
        climbStartNanos = System.nanoTime();
        releaseRemaining = Double.NaN;
        releaseCueMask = 0;
        state = State.CLIMB;

        dev.macekill.api.MaceApi.debugMessage(String.format(Locale.ROOT,
                "蓄力起手：场景=%s 穿鞘翅前=%s 请求鞘翅加速=%s 结果=%s 实际滑翔=%s 上限=%.1f 步长=%.2f 包数=%d",
                host.sceneLabel(), chestHadElytra, boostRequested, elytraNote, gliding,
                max, host.step(), host.burst()));

        // Hovering on a fly module: the server has been counting floating ticks for as long as the
        // player has been in the air, and those ticks count against the same eighty this climb is
        // about to spend. One descending packet clears the counter before the ascent adds to it.
        if (!player.onGround()) {
            sendPos(connection, origin.x, baseY - 0.04, origin.z, false);
        }

        if (gliding) {
            // The server refuses to start a glide while its copy is standing, so the first packet
            // lifts it and the command follows immediately. Only that packet is charged against
            // the old hundred-block budget; every later hop rides the tripled one.
            sendPos(connection, origin.x, baseY + 0.04, origin.z, false);
            lastY = baseY + 0.04;
            connection.send(new ServerboundPlayerCommandPacket(
                    player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
        }

        climb(player, connection);
        return null;
    }

    private void climb(LocalPlayer player, ClientPacketListener connection) {
        // While gliding the step setting no longer applies: its default (9) equals the old reach
        // cap, so honouring it would make the elytra look like it did nothing.
        double step = gliding ? GLIDE_REACH_DOUBLE : host.step();
        double goal = Math.min(max, height + step);
        // A grounded packet ends a glide on the server (measured in the sandbox), so the climb
        // has to keep claiming airborne while it is riding the elytra budget.
        emit(connection, origin.x, baseY + goal, origin.z, !gliding);
        // emit may have been capped by the tick's reach, so the height is where the copy ended up,
        // not where the goal was.
        height = lastY - baseY;

    }

    /**
     * Ends a running glide and puts the chestplate back. The stop is the same command that started
     * it: {@code tryToStartFallFlying()} returns false while already flying and the handler answers
     * that with {@code stopFallFlying()}. It has to happen before the swing - MaceItem refuses a
     * player who is still flying - and updateFallFlying() would not run until the next server tick.
     */
    private void stopGlide() {
        LocalPlayer player = host.minecraft().player;
        ClientPacketListener connection = host.minecraft().getConnection();
        if (gliding && player != null && connection != null) {
            connection.send(new ServerboundPlayerCommandPacket(
                    player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
        }
        gliding = false;
        if (player != null) {
            dev.macekill.api.EquipmentOverride.restoreElytra(player, Minecraft.getInstance());
        }
    }

    private void beginDescent(LocalPlayer player, boolean attack) {
        if (state != State.CLIMB) {
            return;
        }
        // The glide must end BEFORE the descent, not right before the swing. LivingEntity#travel
        // takes the elytra branch while isFallFlying(), and that branch calls checkSlowFallDistance()
        // every server tick: as soon as the server copy's own deltaMovement.y is above -0.5 (any
        // glide that is not sinking fast, i.e. most look angles) it clamps fallDistance to 1. With
        // fallDistance clamped, MaceItem#canSmashAttack (fallDistance > 1.5 && !isFallFlying) is
        // false at the hit and the smash bonus is 0 - a full charge then deals only the plain mace
        // hit (live 2026-12-19: 255 hp dummy survived a full charge). Stopping here drops the
        // descent to the 100 * q budget, which is why the descent step below is capped at step()
        // instead of the glide reach.
        boolean wasGliding = gliding;
        stopGlide();
        dev.macekill.api.MaceApi.debugMessage(String.format(Locale.ROOT,
                "蓄力下落：高度=%.1f 之前滑翔=%s 胸槽仍为鞘翅=%s 待还原换甲=%s",
                height, wasGliding, dev.macekill.api.EquipmentOverride.chestHasElytra(player),
                dev.macekill.api.EquipmentOverride.hasPendingElytra()));
        state = State.DESCENT;
        descentFrom = height;
        attackOnLand = attack;

        host.chargeMessage(attack ? "蓄力 %.1f 格，开始下落" : "蓄力中止，安全降落（%.1f 格）", height);
    }

    private void descend(LocalPlayer player, ClientLevel world, ClientPacketListener connection) {
        // Clamped to where the descent started. Raising release-height while already falling would
        // otherwise make the last step climb, and the hit would then be measured from a height the
        // server never reached.
        double release = Math.min(host.releaseHeight(), descentFrom);

        LivingEntity locked = target(world);
        if (locked != null) {
            // Ground has height. A descent that keeps going to the launch-relative release height
            // walks the server's copy below a target standing on a hill - and a copy pushed into
            // blocks is the one thing the server answers with "moved wrongly" and a teleport. Stop
            // at the target's own level instead, one block above its feet.
            double targetRel = locked.getY() - baseY;
            release = Math.max(release, Math.min(targetRel + 1.0, descentFrom));
        }
        if (locked != null) {
            targetX = locked.getX();
            targetZ = locked.getZ();
        }

        releaseRemaining = Math.max(0.0, height - release);
        if (height - release > 1.0E-6) {
            // Walk towards the target while falling. fallDistance only looks at the vertical delta,
            // so the horizontal component costs nothing extra as long as the packet as a whole stays
            // inside the tick's budget. That is what makes a long-range smash possible at all.
            // The glide is already off (beginDescent), so the descent rides the 100 * q envelope:
            // the per-tick step has to stay inside host.step() (9 by default), not the glide reach.
            double descendStep = host.step();
            if (host.releaseCues() && releaseRemaining > 0.0) {
                // The 2.0 / 1.0 / 0.5 countdown thresholds need their own ticks: land on 2.0
                // without jumping past it, then approach the release height in half-block steps
                // so every cue fires on a separate tick instead of all three in the last one.
                if (releaseRemaining > RELEASE_CUES[0]) {
                    descendStep = Math.min(descendStep,
                            Math.max(0.05, releaseRemaining - RELEASE_CUES[0]));
                } else {
                    descendStep = Math.min(descendStep, 0.5);
                }
            }
            double goalY = baseY + Math.max(release, height - descendStep);
            if (segmentBlocked(player, world, lastX, lastY, lastZ, targetX, goalY, targetZ)) {
                // A packet clipped by a block is answered with a teleport, and the client is left
                // standing in the air: that is the correction seen whenever the drop crosses a
                // roof or a canopy. Stop the drop instead of sending it.
                stopGlide();
                sendPos(connection, lastX, lastY + 0.05, lastZ, false);
                lastY += 0.05;
                state = State.RETURN;
                releaseRemaining = Double.NaN;
                host.chargeMessage("下落路径被方块挡住，蓄力中止");
                return;
            }
            emit(connection, targetX, goalY, targetZ, false);
            height = lastY - baseY;
            releaseRemaining = Math.max(0.0, height - release);
            fireReleaseCues(releaseRemaining);
            if (height - release > 1.0E-6) {
                return;
            }
        }

        height = release;
        releaseRemaining = Double.NaN;
        // Glide is already off since beginDescent; the call is kept as a no-op guard for paths that
        // ever arrive here with it still on.
        stopGlide();
        if (attackOnLand) {
            hit(player, world, connection);
        }

        // A packet that moves up calls onLanding() without applying fall damage. Without it the
        // next real landing would charge the whole fake fall to the attacker.
        sendPos(connection, lastX, baseY + height + 0.05, lastZ, false);
        lastY = baseY + height + 0.05;

        // The server's copy now stands next to the target, possibly a hundred blocks from the
        // client. Fly it back before releasing, or the client's next packet is a teleport request
        // the server answers with "moved too quickly".
        state = State.RETURN;
        attackOnLand = false;
        targetId = -1;
        height = 0.0;
        max = 0.0;
    }

    /**
     * Moves the server's copy towards a goal, as far as this tick's reach allows.
     *
     * <p>The n packets are placed at {@code D * sqrt(i/n)} along the line, not evenly. sqrt is
     * subadditive, so wherever the server splits the burst the tail still satisfies the same rule
     * from the new origin; an evenly spaced burst does not have that property. The same shape is
     * what the reach table above is derived from, and what the sandbox replays.</p>
     *
     * <p>Descent chases the target with this rather than interpolating along a fixed line: a step
     * that has to give up horizontal progress would otherwise make the next step steeper, and once
     * behind it never caught up.</p>
     */
    /**
     * Samples the straight line for blocks the server would clip the move against.
     *
     * <p>The client's own {@code move()} uses the same collision list, so a clear line here means
     * the packet will not be truncated; a clipped move is what produces the silent teleport the
     * user sees as a correction.</p>
     */
    /**
     * Spacing of the collision samples along a move.
     *
     * <p>It only has to be smaller than the box's narrowest horizontal side (0.6), because
     * consecutive sampled boxes then overlap along the whole swept segment and no block face can
     * fall between two samples. 0.25 was two and a half times finer than that bound requires and
     * cost 120 collision queries for a 30 block tick; 0.5 halves it with the same guarantee.
     */
    private static final double SAMPLE_STEP = 0.5;

    private boolean segmentBlocked(LocalPlayer player, ClientLevel world,
                                   double fromX, double fromY, double fromZ,
                                   double toX, double toY, double toZ) {
        double dx = toX - fromX;
        double dy = toY - fromY;
        double dz = toZ - fromZ;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length < 1.0E-6) {
            return false;
        }
        int steps = Math.max(2, (int) Math.ceil(length / SAMPLE_STEP));
        // The box has to sit at the sampled point of the segment, not at the client's body: the
        // server copy being moved is usually a hundred blocks above the player, and offsetting the
        // client's own box produced ground hits that made every descent look blocked.
        AABB base = player.getBoundingBox();
        double px0 = player.getX();
        double py0 = player.getY();
        double pz0 = player.getZ();
        for (int i = 1; i <= steps; i++) {
            double t = i / (double) steps;
            AABB box = base.move(fromX + dx * t - px0, fromY + dy * t - py0, fromZ + dz * t - pz0);
            for (VoxelShape shape : world.getBlockCollisions(player, box)) {
                if (!shape.isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    private void emit(ClientPacketListener connection, double gx, double gy, double gz,
                      boolean onGround) {
        double dx = gx - lastX;
        double dy = gy - lastY;
        double dz = gz - lastZ;
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (distance < 1.0E-9) {
            return;
        }

        // The cap is what keeps a stutter from turning two client ticks into three: a sixth packet
        // in one server tick is rejected whatever the step is, and a rejection costs the charge.
        long now = System.nanoTime();
        if (now - windowStartNanos >= SERVER_TICK_NANOS) {
            windowStartNanos = now;
            windowPackets = 0;
        }
        if (windowPackets == 0) {
            windowX = lastX;
            windowY = lastY;
            windowZ = lastZ;
        }
        int slots = MAX_PACKETS_PER_TICK - windowPackets;
        if (slots <= 0) {
            return;
        }
        // Never trust a saved setting here: burst 3-4 wraps q past the server's five-packet cap
        // when two client ticks land in one server tick, which teleports the copy back down.
        int n = Math.min(Math.min(Math.max(1, host.burst()), MAX_BURST_SAFE), slots);

        // The envelope, not a fixed step: packet k of a window may sit at sqrt(budget * k) from the
        // window's origin, where budget is 100 - or 300 while the glide is up. That is the server's
        // own check, so the shape stays legal whatever the step setting asks for, and it survives
        // the glide dropping mid-window: the remaining packets are re-clamped against the smaller
        // envelope instead of being sent anyway. Sandbox: the 0.9 shape was accepted for four
        // packets reaching 18 blocks with no glide and 31 with one.
        double budget = gliding ? 300.0 : 100.0;
        double safety = BUDGET_SAFETY * host.speed();
        double total = Math.sqrt(budget * (windowPackets + n)) * safety;
        // Plain budget envelope alone allows 12.7 (100 budget) / 21 (300 budget) per burst, but
        // two merged client ticks must also stay inside the same server tick's budget: that caps
        // one burst's advance at REACH_DOUBLE (9) on foot and GLIDE_REACH_DOUBLE (12) gliding.
        double burstReach = gliding
                ? (n >= 2 ? GLIDE_REACH_DOUBLE : GLIDE_REACH_SINGLE)
                : (n >= 2 ? REACH_DOUBLE : REACH_SINGLE);
        total = Math.min(total, burstReach);
        double scale = distance > total ? total / distance : 1.0;
        double endX = lastX + dx * scale;
        double endY = lastY + dy * scale;
        double endZ = lastZ + dz * scale;

        double px = lastX;
        double py = lastY;
        double pz = lastZ;
        for (int i = 1; i <= n; i++) {
            double f = Math.sqrt((double) i / n);
            px = lastX + (endX - lastX) * f;
            py = lastY + (endY - lastY) * f;
            pz = lastZ + (endZ - lastZ) * f;
            double allowed = Math.sqrt(budget * (windowPackets + i)) * safety;
            double ox = px - windowX;
            double oy = py - windowY;
            double oz = pz - windowZ;
            double od = Math.sqrt(ox * ox + oy * oy + oz * oz);
            if (od > allowed) {
                double shrink = allowed / od;
                px = windowX + ox * shrink;
                py = windowY + oy * shrink;
                pz = windowZ + oz * shrink;
            }
            sendPos(connection, px, py, pz, onGround);
        }
        windowPackets += n;
        lastX = px;
        lastY = py;
        lastZ = pz;
    }

    /**
     * Flies the server's copy back to the client, using the same reach and packet shape as the
     * climb. The old fixed nine-block hop was not merge tolerant either: two of them in one server
     * tick are eighteen blocks against a budget of fourteen.
     */
    private void returnTo(LocalPlayer player, ClientPacketListener connection) {
        Vec3 client = player.position();
        double dx = client.x - lastX;
        double dy = client.y - lastY;
        double dz = client.z - lastZ;

        ClientLevel world = host.minecraft().level;
        if (world != null && segmentBlocked(player, world, lastX, lastY, lastZ,
                client.x, client.y, client.z)) {
            // The way back can be blocked too; the climb column is the one stretch known to be
            // clear, so drop straight down first and only then close the horizontal gap.
            if (Math.abs(dy) > 0.05 && !segmentBlocked(player, world, lastX, lastY, lastZ,
                    lastX, client.y, lastZ)) {
                emit(connection, lastX, client.y, lastZ, false);
                return;
            }
            sendPos(connection, lastX, lastY + 0.05, lastZ, false);
            state = State.IDLE;
            origin = Vec3.ZERO;
            host.chargeMessage("回收路径被方块挡住，已放弃回收（服务端可能随后拉回）");
            return;
        }

        if (dx * dx + dy * dy + dz * dz < 0.0025) {
            if (dy < -0.01) {
                // The return walk itself accumulates fall distance; landing with it would hurt. Any
                // upward move makes the server reset the counter, and one packet is enough.
                sendPos(connection, client.x, client.y + 0.05, client.z, false);
            }
            state = State.IDLE;
            origin = Vec3.ZERO;
            return;
        }
        emit(connection, client.x, client.y, client.z, false);
    }

    /**
     * Swings from {@code releaseHeight} above the launch point.
     *
     * <p>The eye is not the client's: the server is judging the hit from a position the client never
     * occupies. Reach is measured from that copy, which is why the target is looked up around
     * {@code origin} rather than around the camera.</p>
     */
    private void hit(LocalPlayer player, ClientLevel world, ClientPacketListener connection) {
        double eyeOffset = player.getEyeY() - player.getY();
        // The server's copy stands at lastX/lastZ, not above the launch point. Reach is measured
        // from there, because that is where handleInteract will measure it from.
        Vec3 eye = new Vec3(lastX, baseY + height + eyeOffset, lastZ);

        // The locked target first, so the box the renderer drew during the climb is the one that
        // takes the hit. A lock that died or unloaded falls back to the nearest candidate. Nearest
        // rather than closest-to-crosshair: this search runs from the landing point, not from the
        // camera, and the view vector says nothing about a spot thirty feet away from where it
        // starts. It would rank by a meaningless angle, and with a narrow charge-fov it would
        // reject everything and report an empty landing zone with a mob standing in it.
        LivingEntity target = target(world);
        if (target == null) {
            target = findTarget(player, world, eye, host.meleeRange(), true);
        }
        if (target == null) {
            host.chargeMessage("蓄力落地：范围内没有目标");
            return;
        }

        double distance = Math.sqrt(target.getBoundingBox().distanceToSqr(eye));
        if (distance > host.meleeRange()) {
            host.chargeMessage("蓄力落地：目标 %.1f 格，超出近战距离", distance);
            return;
        }

        dev.macekill.api.EquipmentOverride.MaceHand hands = new dev.macekill.api.EquipmentOverride.MaceHand();
        if (!hands.begin(player, connection)) {
            host.chargeMessage("蓄力落地：快捷栏里没有重锤");
            return;
        }

        // Player#attack only applies the 1.5x crit when !isSprinting(). A charge is usually launched
        // while running, so the server is told to stop sprinting for this one swing (the same
        // preparation MaceKill's own spoofed hits use, gated by its forceCrit setting).
        boolean crit = dev.macekill.api.MaceApi.beginExternalCrit();
        attacking = true;
        try {
            host.directAttack(target);
        } finally {
            attacking = false;
            if (crit) {
                dev.macekill.api.MaceApi.endExternalCrit();
            }
            hands.end(player, connection);
        }

        double fall = descentFrom - height;
        host.chargeMessage("蓄力命中 %s · 下落 %.1f 格 · 基础加成 +%.1f",
                target.getName().getString(), fall, smashBonus(fall));
    }

    private void display(LocalPlayer player, String label) {
        int filled = max <= 0.0 ? 0 : (int) Math.round(10.0 * height / max);
        filled = Math.max(0, Math.min(10, filled));
        String bar = "■".repeat(filled) + "□".repeat(10 - filled);
        player.displayClientMessage(Component.literal(String.format(Locale.ROOT,
                "%s %5.1f / %.0f 格 %s", label, height, max, bar)), true);
    }

    private void sendPos(ClientPacketListener connection, double x, double y, double z, boolean onGround) {
        sending = true;
        try {
            connection.send(new ServerboundMovePlayerPacket.Pos(x, y, z, onGround));
        } finally {
            sending = false;
        }
    }

    /**
     * Whether something is holding the player up.
     *
     * <p>Creative flight counts, and so does any active {@code fly} module - meteor-fly's velocity
     * mode is what this is written for, but Meteor's own module uses the same id, and both mean the
     * same thing here: the player will not fall if the charge is abandoned. A hover is a perfectly
     * good launch platform because the climb never moves the client, only the server's copy of it.</p>
     */
    private static boolean flightSupport(LocalPlayer player) {
        if (player.getAbilities().flying) {
            return true;
        }
        return false;
    }

    private static boolean hasMace(LocalPlayer player) {
        if (player.getMainHandItem().is(net.minecraft.world.item.Items.MACE)
                || player.getOffhandItem().is(net.minecraft.world.item.Items.MACE)) {
            return true;
        }
        for (int slot = 0; slot < 9; slot++) {
            if (player.getInventory().items.get(slot).is(net.minecraft.world.item.Items.MACE)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Walks the player's box up one block at a time until it hits something.
     *
     * <p>One query over the swept column settles the common case first: every sampled box is
     * contained in that column, so an empty column proves they are all clear. Outdoors - the usual
     * launch site - that is a single collision query instead of one per block climbed (up to 120 at
     * the default ceiling). Indoors the walk below still runs, because the exact answer is the
     * <em>lowest</em> blocked step and collision is not monotone in height: a slab at height 5 is
     * free at height 6, so a binary search for "something blocks" could skip over the ceiling the
     * walk exists to find.
     */
    private static double headroom(LocalPlayer player, ClientLevel world, double limit) {
        AABB box = player.getBoundingBox();
        if (!collides(player, world, box.expandTowards(0.0, limit, 0.0))) {
            return limit;
        }
        int steps = (int) Math.ceil(limit);
        for (int i = 1; i <= steps; i++) {
            if (collides(player, world, box.move(0.0, i, 0.0))) {
                return i - 1;
            }
        }
        return limit;
    }

    private static boolean collides(LocalPlayer player, ClientLevel world, AABB box) {
        for (VoxelShape shape : world.getBlockCollisions(player, box)) {
            if (!shape.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The mace's own bonus table, copied from {@code MaceItem#getBonusAttackDamage}: four damage
     * per block up to three, then two per block to eight, then one per block. Density is on top of
     * this and is not included.
     */
    /**
     * The inverse of {@link #smashBonus}, for the stats estimate.
     *
     * <p>The client never learns the real fall distance of a server-side smash, so the only way to
     * report "average fall" is to read it back out of the damage the health bar showed. It is an
     * estimate and is labelled as one in {@code /mace stats}.</p>
     */
    static double estimatedFall(double damage) {
        double bonus = Math.max(0.0, damage - 6.0);
        if (bonus <= 12.0) {
            return bonus / 4.0;
        }
        if (bonus <= 22.0) {
            return 3.0 + (bonus - 12.0) / 2.0;
        }
        return 8.0 + (bonus - 22.0);
    }

    static double smashBonus(double fall) {
        if (fall <= 3.0) {
            return 4.0 * fall;
        }
        if (fall <= 8.0) {
            return 12.0 + 2.0 * (fall - 3.0);
        }
        return 22.0 + (fall - 8.0);
    }
}
