package dev.maceaura;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * The combat loop: one target picker, three attack paths.
 *
 * <p>MaceAura 1.9.6 logic with Meteor removed. Unchanged: the swing interval and its miss penalty,
 * the re-swing window that rescues a swallowed hit, the timing-alignment lead that puts a hit one
 * tick after the target's window opens, and the double-strike follow-up (off by default). New: ticks
 * and packets arrive from MaceKill's {@code EventBus} v2 instead of Meteor's annotated handlers, and
 * rendering goes through {@link AuraUi}.</p>
 */
final class MaceAura implements ChargeController.Host {

    private static final int MAX_RETRIES = 4;
    private static final int RETRY_WINDOW_TICKS = 4;
    private static final int DOUBLE_STRIKE_COOLDOWN = 60;
    private static final int DOUBLE_STRIKE_DELAY = 2;
    private static final int ALIGN_SUSPEND = 200;
    private static final double SERVER_INTERACTION_RANGE = 4.0;
    private static final double REACH_LAG_MARGIN = 0.15;
    private static final double LANDING_NEAR = 0.6;
    private static final double LANDING_FAR = 0.9;

    private final AuraSettings settings;
    private final NightXUi ui;
    private final ChargeController charge = new ChargeController(this);
    private final Targeting meleePicker = new Targeting();
    private final Targeting tpPicker = new Targeting();

    private final MaceStats stats = new MaceStats();
    private final List<LivingEntity> candidates = new ArrayList<>();

    /** Round-robin cursor for {@code multi-target} and the last silent rotation sent to the server. */
    private int multiCursor;

    /** Height chosen by the MaxDPS model for the next auto charge. */
    private int smartHeight = 17;

    /** Whether charging beats the plain MaceKill spoof smash in the MaxDPS model. */
    private boolean chargeWorthIt = true;

    /** Last attacked entity, used to size the next charge from its health. */
    private int focusId = -1;
    private float serverYaw;
    private float serverPitch;
    private final Minecraft mc = Minecraft.getInstance();

    private int ticks;
    private int lastAttackTick = -1000;
    private int intervalPenalty;
    private int consecutiveMisses;
    private int chainSwings;
    private int retriesSent;
    private int swingsSent;
    private int hitsConfirmed;
    private int movePackets;
    private boolean retryPending;
    private LivingEntity retryTarget;
    private int retryDeadline;
    private int pendingTargetId = -1;
    private float pendingHealth;
    private int pendingAttackTick = Integer.MIN_VALUE;
    private String lastTpNote = "";
    private LivingEntity doubleStrikeTarget;
    private int doubleStrikeAtTick = -1;
    private int doubleStrikeRetries;
    private int lastDoubleStrikeTick = -1000;
    private boolean alignmentEarly;
    private int alignedWhiffs;
    private int alignmentSuspendedUntil = -1;

    MaceAura(AuraSettings settings, NightXUi ui) {

        this.settings = settings;
        this.ui = ui;
    }

    MaceStats stats() {
        return stats;
    }

    ChargeController chargeController() {
        return charge;
    }

    void tick() {
        while (MaceAuraClient.TOGGLE_KEY.consumeClick()) {
            settings.enabled = !settings.enabled;
            if (settings.chargeMessages) {
                mc.player.displayClientMessage(
                        net.minecraft.network.chat.Component.literal("MaceAura " + (settings.enabled ? "已开启" : "已关闭")), true);
            }
        }
        if (!settings.enabled) {
            charge.reset();
            return;
        }
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || mc.gameMode == null || mc.getConnection() == null) {
            charge.reset();
            return;
        }
        ticks++;
        movePackets = 0;

        boolean guiOpen = mc.screen != null;
        // A charge only arms on a rising edge, so "auto" has to keep producing presses: six ticks
        // held (enough for HOLD_TO_START) and one tick released, otherwise only the first charge of
        // the session would ever start.
        // Decide the auto height before deciding whether to press at all. With a known target the
        // height is sized from its health: just enough fall to kill it (no overkill, shorter cycle),
        // and targets that one plain spoof smash already kills are left to the fast melee path.
        if (settings.smartCharge && settings.autoCharge && settings.mode == AuraSettings.Mode.MAX_DPS
                && !charge.isActive()) {
            LivingEntity focus = null;
            if (mc.level != null && focusId >= 0) {
                Entity tracked = mc.level.getEntity(focusId);
                if (tracked instanceof LivingEntity living) {
                    focus = living;
                }
            }
            if (focus != null && focus.isAlive()) {
                double hp = focus.getHealth() + focus.getAbsorptionAmount();
                double plain = baseDamage() + perBlock() * settings.macekillSpoofHeight;
                if (hp <= plain * 0.9) {
                    chargeWorthIt = false;
                } else {
                    chargeWorthIt = true;
                    smartHeight = heightForHealth(focus);
                }
            } else {
                smartHeight = bestChargeHeight();
            }
        }
        boolean keyDown = !guiOpen && (mc.options.keyAttack.isDown()
                || (settings.autoCharge && (settings.mode != AuraSettings.Mode.MAX_DPS || chargeWorthIt)
                && (charge.isActive() || ticks % 7 != 0)));
        charge.tick(player, level, mc.getConnection(), keyDown, settings.chargeEnabled && !guiOpen,
                settings.autoCharge && !mc.options.keyAttack.isDown());
        ui.charge(charge.isActive(), charge.height(), charge.maxHeight(), charge.isDescending());

        // Belt and braces: whatever path performed the hit (charge, direct strike, BY_HAND's own
        // click through MaceKill), once no charge is running the chestplate must come back. This
        // also clears the "上一轮换甲还没还原" latch that would otherwise block every later wear.
        if (!charge.isActive() && ElytraSupport.get().hasPending()) {
            ElytraSupport.get().restore(player);
        }

        // Note: the auto charge deliberately climbs to its full height. An earlier build released
        // as soon as the cooldown was about to expire, which cut the smash down to a two-block hop -
        // the height matters more than shaving a few ticks off the cadence.

        confirmPreviousSwing();
        handleDoubleStrike();
        ui.rhythm(rhythmTarget(level));
        ui.shieldBreak(dev.macekill.MaceKill.lastShieldBreakMillis());
        pushLanding(level);

        if (charge.isActive()) {
            return;
        }
        if (settings.mode == AuraSettings.Mode.BY_HAND) {
            retryPending = false;
            retryTarget = null;
            return;
        }
        if (settings.pauseOnUse && player.isUsingItem()) {
            return;
        }
        if (!settings.melee && !settings.tp) {
            return;
        }

        Vec3 eye = player.getEyePosition();
        boolean wantMelee = settings.melee;
        boolean wantTp = settings.tp;
        // A small cushion keeps a target that is walking out of reach in the candidate list for a
        // tick, which is what makes the picker stable while the player sprints and jumps.
        double widest = Math.max(wantMelee ? settings.range : 0.0, wantTp ? settings.tpRange : 0.0) + 1.5;
        var provider = dev.macekill.api.MaceApi.targetProvider();
        if (provider != null) {
            provider.scan(player, level, eye, widest, candidates);
        } else if (widest > 0.0) {
            Targeting.scan(player, level, eye, widest, targetOptions(), candidates);
        } else {
            candidates.clear();
        }
        LivingEntity meleeTarget = wantMelee
                ? pickMelee(player, eye)
                : null;
        meleeTarget = spreadTarget(meleeTarget, player);
        LivingEntity focusNow = null;
        if (meleeTarget == null && wantMelee) {
            // Sight/fov can drop a target for a single tick while the player is airborne; the server
            // does not check line of sight for a melee hit, so fall back to the nearest candidate
            // inside the interaction reach instead of dropping the swing.
            for (LivingEntity candidate : candidates) {
                if (candidate != null && candidate.isAlive()
                        && candidate.distanceTo(player) <= settings.range + 0.5) {
                    meleeTarget = candidate;
                    break;
                }
            }
        }
        LivingEntity tpTarget = wantTp
                ? pickTp(player, eye)
                : null;
        if (meleeTarget == null && tpTarget == null) {
            return;
        }

        // Silent rotation has to be refreshed: every vanilla movement packet the client sends while
        // running or jumping carries the real view angles and overwrites the server's copy, so a
        // single rotation sent at swing time is not enough when the player is moving. Re-send it
        // each tick while a target is held, before the attack decision.
        if (settings.rotate && settings.silentRotation && !charge.isActive()) {
            aimAt(meleeTarget != null ? meleeTarget : tpTarget);
        }

        focusNow = meleeTarget != null ? meleeTarget : tpTarget;
        focusId = focusNow == null ? -1 : focusNow.getId();

        if (retryPending) {
            LivingEntity again = retryTarget;
            retryTarget = null;
            if (wantMelee && again != null && again.isAlive() && strikeReady(again)) {
                retryPending = false;
                retriesSent++;
                meleeSwing(again);
                return;
            }
            if (again != null && ticks <= retryDeadline) {
                retryTarget = again;
                return;
            }
            retryPending = false;
            chainSwings = 0;
        }

        if (ticks - lastAttackTick < settings.hitInterval + intervalPenalty) {
            return;
        }
        // The host just got corrected by the server; swinging now would trigger another spoof and
        // another correction, which is what the player sees as rubber-banding.
        if (dev.macekill.api.MaceApi.spoofCoolingDown()) {
            return;
        }

        if (meleeTarget != null) {
            if (settings.mode == AuraSettings.Mode.CHARGED
                    && mc.player.getAttackStrengthScale(0.5F) < 1.0F) {
                return;
            }
            if (alignmentLead(meleeTarget) < 0) {
                return;
            }
            alignmentEarly = alignmentLead(meleeTarget) > 0;
            if (!strikeReady(meleeTarget)) {
                return;
            }
            // Hitting a target inside its hurt window only pays the reduced damage the server
            // allows; wait for the window instead of burning the swing.
            if (settings.skipInvulnerable && meleeTarget.hurtTime > 0
                    && meleeTarget.invulnerableTime > 10) {
                return;
            }
            chainSwings = 0;
            meleeSwing(meleeTarget);
            return;
        }
        tpStrike(tpTarget);
    }

    /**
     * Cancels the client's own movement packets while a charge is in the air, and counts everything
     * that actually reaches the socket.
     *
     * <p>t22/#2: the budget was counted from nowhere - {@code movePackets} only ever reset - so a
     * teleport strike could spend two packets in a tick without the second one knowing. Counting
     * here covers every path, including two strikes in the same tick, because the counter is reset
     * once per tick and incremented per packet that is not cancelled.</p>
     */
    boolean onSendPacket(Packet<?> packet) {
        if (!(packet instanceof ServerboundMovePlayerPacket)) {
            return false;
        }
        if (charge.isActive() && !charge.isSendingOwn()) {
            return true;
        }
        movePackets++;
        return false;
    }

    boolean onAttackAttempt() {
        return charge.isActive() && !charge.isSelfAttack();
    }

    /** Client-thread consumption of the netty-thread correction flag (t22/#1 and t22/#3). */
    void applyServerCorrection() {
        charge.onServerCorrection();
        if (settings.stats) {
            stats.correction();
        }
    }

    private void meleeSwing(LivingEntity target) {
        if (settings.rotate && mc.player != null) {
            aimAt(target);
        }
        mc.gameMode.attack(mc.player, target);
        mc.player.swing(InteractionHand.MAIN_HAND);
        record(target);
        // Safety net: if a charge was cancelled between wear and restore, put the chestplate back
        // before the next tick - the hit itself must never leave the elytra on.
        if (mc.player != null) {
            ElytraSupport.get().restore(mc.player);
        }
    }

    private void tpStrike(LivingEntity target) {
        if (settings.rotate && mc.player != null) {
            aimAt(target);
        }
        TpStrike.Result result = TpStrike.execute(mc, mc.player, mc.level, mc.getConnection(), target,
                new TpStrike.Config(settings.tpSmash, settings.tpSmashHeight, settings.tpSmashRange,
                        settings.tpRange, settings.tpPathCheck, settings.tpSameLevel,
                        settings.tpPreview, settings.tpMode),
                movePackets,
                message -> {
                    if (settings.tpReport || settings.tpPreview) {
                        say(message);
                    }
                });
        if (!result.attacked()) {
            if (settings.tpReport && !result.note().isEmpty() && !result.note().equals(lastTpNote)) {
                lastTpNote = result.note();
                say(result.note());
            }
            return;
        }
        lastTpNote = "";
        record(target);
        scheduleDoubleStrike(target);
    }

    private void aimAt(LivingEntity target) {
        Vec3 eye = mc.player.getEyePosition();
        double dx = target.getX() - eye.x;
        double dy = (target.getY() + target.getBbHeight() * 0.5) - eye.y;
        double dz = target.getZ() - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontal));
        if (settings.silentRotation && mc.getConnection() != null) {
            // Server-side only: the server stores this rotation for the attack, the local camera
            // keeps pointing wherever the player is looking.
            mc.getConnection().send(new ServerboundMovePlayerPacket.Rot(yaw, pitch, mc.player.onGround()));
            serverYaw = yaw;
            serverPitch = pitch;
        } else {
            mc.player.setYRot(yaw);
            mc.player.setXRot(pitch);
        }
    }

    /**
     * Meteor-style group targeting: when enabled, consecutive swings rotate through the scanned
     * candidates instead of hammering the same one, so a crowd is cleared evenly. Falls back to the
     * picker's choice when only one entity is in range.
     */
    private LivingEntity spreadTarget(LivingEntity fallback, LocalPlayer player) {
        if (!settings.multiTarget || candidates.size() < 2) {
            return fallback;
        }
        for (int attempt = 0; attempt < candidates.size(); attempt++) {
            multiCursor = (multiCursor + 1) % candidates.size();
            LivingEntity candidate = candidates.get(multiCursor);
            if (candidate != null && candidate.isAlive() && candidate != fallback
                    && candidate.distanceTo(player) <= settings.range) {
                return candidate;
            }
        }
        return fallback;
    }

    private void record(LivingEntity target) {
        lastAttackTick = ticks;
        swingsSent++;
        if (settings.stats) {
            stats.swing();
        }
        chainSwings++;
        pendingTargetId = target.getId();
        pendingHealth = target.getHealth();
        pendingAttackTick = ticks;
    }

    private void confirmPreviousSwing() {
        if (pendingTargetId < 0 || ticks - pendingAttackTick < confirmTicks()) {
            return;
        }
        Entity entity = mc.level == null ? null : mc.level.getEntity(pendingTargetId);
        float before = pendingHealth;
        pendingTargetId = -1;
        if (!(entity instanceof LivingEntity living) || !living.isAlive()
                || living.hurtTime > 0 || Math.abs(living.getHealth() - before) > 1.0E-4F) {
            if (entity instanceof LivingEntity hit) {
                float dealt = Math.max(0.0F, before - hit.getHealth());
                if (settings.stats) {
                    stats.hit(dealt, ChargeController.estimatedFall(dealt));
                }
                ui.hit(hit, dealt, dealt > 7.0F);
            }
            recordLanded();
            return;
        }
        if (settings.stats) {
            stats.miss();
        }
        noteAlignmentMiss();
        consecutiveMisses++;
        if (!settings.autoRetry || chainSwings > MAX_RETRIES) {
            missPenalty();
            return;
        }
        retryPending = true;
        retryTarget = living;
        retryDeadline = ticks + RETRY_WINDOW_TICKS;
    }

    private void recordLanded() {
        hitsConfirmed++;
        alignmentEarly = false;
        alignedWhiffs = 0;
        consecutiveMisses = 0;
        chainSwings = 0;
        retryPending = false;
        retryTarget = null;
    }

    private void missPenalty() {
        chainSwings = 0;
        consecutiveMisses = 0;
        if (intervalPenalty < 2) {
            intervalPenalty++;
        }
    }

    private int confirmTicks() {
        int ping = 0;
        if (mc.getConnection() != null && mc.player != null) {
            var info = mc.getConnection().getPlayerInfo(mc.player.getUUID());
            if (info != null) {
                ping = info.getLatency();
            }
        }
        int oneWay = Math.max(0, ping) / 100;
        return Math.max(2, Math.min(6, oneWay + 1));
    }

    private boolean strikeReady(LivingEntity target) {
        if (mc.player == null || target.hurtTime > 0) {
            return false;
        }
        Vec3 eye = mc.player.getEyePosition().subtract(mc.player.getDeltaMovement());
        double limit = Math.min(settings.range, SERVER_INTERACTION_RANGE - REACH_LAG_MARGIN);
        return target.getBoundingBox().distanceToSqr(eye) <= limit * limit;
    }

    private int alignmentLead(LivingEntity target) {
        int wait = target.invulnerableTime - 10;
        if (wait <= 0) {
            return 0;
        }
        if (!settings.alignTiming || ticks < alignmentSuspendedUntil) {
            return -1;
        }
        return wait <= confirmTicks() ? wait : -1;
    }

    private void noteAlignmentMiss() {
        if (!alignmentEarly) {
            return;
        }
        alignmentEarly = false;
        alignedWhiffs++;
        if (alignedWhiffs >= 2) {
            alignedWhiffs = 0;
            alignmentSuspendedUntil = ticks + ALIGN_SUSPEND;
            say("提前量连续两次落空，先按窗口开启再打（10 秒后重试估算）");
        }
    }

    private void scheduleDoubleStrike(LivingEntity target) {
        if (!settings.doubleStrike || target == null || !target.isAlive() || mc.player == null) {
            return;
        }
        if (ticks - lastDoubleStrikeTick < DOUBLE_STRIKE_COOLDOWN
                || target.distanceTo(mc.player) > settings.doubleStrikeRange) {
            return;
        }
        doubleStrikeTarget = target;
        doubleStrikeRetries = 0;
        doubleStrikeAtTick = ticks + DOUBLE_STRIKE_DELAY;
    }

    private void handleDoubleStrike() {
        if (doubleStrikeAtTick < 0) {
            return;
        }
        if (charge.isActive() || !settings.doubleStrike) {
            doubleStrikeAtTick = -1;
            doubleStrikeTarget = null;
            return;
        }
        if (ticks < doubleStrikeAtTick) {
            return;
        }
        LivingEntity target = doubleStrikeTarget;
        doubleStrikeAtTick = -1;
        if (target == null || !target.isAlive() || mc.player == null
                || target.distanceTo(mc.player) > settings.doubleStrikeRange + 0.5) {
            doubleStrikeTarget = null;
            return;
        }
        TpStrike.Result result = TpStrike.execute(mc, mc.player, mc.level, mc.getConnection(), target,
                new TpStrike.Config(false, settings.tpSmashHeight, settings.tpSmashRange,
                        Math.min(settings.doubleStrikeRange, 9.0), settings.tpPathCheck,
                        settings.tpSameLevel, false, settings.tpMode),
                movePackets, message -> {
                });
        if (result.attacked()) {
            record(target);
            doubleStrikeTarget = null;
            lastDoubleStrikeTick = ticks;
            return;
        }
        if (doubleStrikeRetries < 1) {
            doubleStrikeRetries++;
            doubleStrikeAtTick = ticks + 1;
            return;
        }
        doubleStrikeTarget = null;
    }

    private void pushLanding(ClientLevel level) {
        LivingEntity target = charge.target(level);
        if (target == null) {
            ui.landingOff();
            return;
        }
        boolean imminent = charge.isDescending() && charge.height() - charge.releaseHeight() <= 1.5;
        ui.landing(new Vec3(target.getX(), target.getY() + 0.03, target.getZ()),
                LANDING_NEAR, LANDING_FAR, imminent, target);
    }

    private LivingEntity pickMelee(LocalPlayer player, Vec3 eye) {
        var provider = dev.macekill.api.MaceApi.targetProvider();
        return provider != null
                ? provider.acquire(player, eye, settings.range, candidates)
                : meleePicker.acquire(player, eye, settings.range, settings.wallsRange,
                targetOptions(), settings.sticky, settings.switchDelay, candidates);
    }

    private LivingEntity pickTp(LocalPlayer player, Vec3 eye) {
        var provider = dev.macekill.api.MaceApi.targetProvider();
        return provider != null
                ? provider.acquireTp(player, eye, settings.tpRange, candidates)
                : tpPicker.acquire(player, eye, settings.tpRange, settings.wallsRange,
                targetOptions(), settings.tpSticky, settings.tpSwitchDelay, candidates);
    }

    LivingEntity rhythmTarget(ClientLevel level) {
        var provider = dev.macekill.api.MaceApi.targetProvider();
        LivingEntity melee = provider != null ? provider.current() : meleePicker.current();
        if (melee != null && melee.isAlive()) {
            return melee;
        }
        LivingEntity tpTarget = tpPicker.current();
        if (tpTarget != null && tpTarget.isAlive()) {
            return tpTarget;
        }
        return level == null ? null : charge.target(level);
    }

    AABB chargeBox(ClientLevel level) {
        LivingEntity target = charge.target(level);
        return target == null ? null : target.getBoundingBox().inflate(0.05);
    }

    private void say(String message) {
        if (mc.player != null) {
            mc.player.displayClientMessage(net.minecraft.network.chat.Component.literal(message), false);
        }
    }

    @Override
    public Minecraft minecraft() {
        return mc;
    }

    @Override
    public Targeting targeting() {
        return meleePicker;
    }

    @Override
    public Targeting.Options targetOptions() {
        return new Targeting.Options(java.util.Set.of(), false, settings.ignoreTamed,
                settings.ignoreNamed, settings.ignoreInvisible, settings.fov, settings.requireSight,
                switch (settings.priority) {
                    case CLOSEST -> Targeting.SortPriority.CLOSEST;
                    case CROSSHAIR -> Targeting.SortPriority.CROSSHAIR;
                    default -> Targeting.SortPriority.LOWEST_HEALTH;
                }, false);
    }

    @Override
    public double meleeRange() {
        return settings.range;
    }

    @Override
    public double chargeRange() {
        return Math.max(settings.range, 3.0);
    }

    @Override
    public double wallsRange() {
        return settings.wallsRange;
    }

    @Override
    public double step() {
        return settings.chargeStep;
    }

    @Override
    public int burst() {
        return settings.chargeBurst;
    }

    @Override
    public boolean elytraBoost() {
        return settings.chargeElytra;
    }

    /**
     * Damage-per-tick model used when {@code MaxDPS 自动选高度} is on: the smash bonus is linear in
     * the fall distance, while the cycle also pays the climb, the descent and (when the elytra is
     * not already on) the two inventory clicks. The height with the highest damage per tick wins.
     */
    private int bestChargeHeight() {
        int cap = (int) Math.min(settings.autoChargeMax, 120.0);
        boolean glide = settings.chargeElytra && mc.player != null
                && !ElytraSupport.get().chestHasElytra(mc.player);
        int overhead = settings.chargeElytra ? settings.elytraSwapTicks : 0;
        int bestHeight = cap;
        double bestScore = -1.0;
        for (int height = 4; height <= cap; height++) {
            int climb = (int) Math.ceil(height / (glide ? 22.0 : 9.0));
            int descent = fallTicks(height);
            int cycle = settings.hitInterval + climb + descent + overhead;
            double damage = settings.smashBase + settings.smashBonusPerBlock * height;
            double score = damage / Math.max(1, cycle);
            if (score > bestScore) {
                bestScore = score;
                bestHeight = height;
            }
        }
        // Plain attacks already ride MaceKill's fall spoof (the log shows server-confirmed h=24/29
        // for them), so if that beats the charge cycle there is no reason to spend a second in the
        // air: MAX_DPS then just swings.
        double plainDamage = settings.smashBase + settings.smashBonusPerBlock * settings.macekillSpoofHeight;
        double plainScore = plainDamage / Math.max(1, settings.hitInterval);
        chargeWorthIt = bestScore > plainScore;
        return bestHeight;
    }

    /**
     * Smallest fall that still kills {@code hp}: solves {@code base + perBlock * h >= hp} and clamps
     * to the auto range. A low-health mob therefore gets a short hop instead of a full 34-block
     * climb, which is where most of the wasted time was.
     */
    private int heightForHealth(LivingEntity target) {
        double hp = effectiveHealth(target);
        double perBlock = Math.max(0.5, perBlock());
        int low = Math.max(4, (int) Math.ceil(settings.chargeRelease));
        int high = (int) Math.min(settings.autoChargeMax, 120.0);
        // Brute force beats inverting the armour formula: the damage reduction itself depends on
        // the raw damage, so there is no single linear "per block" value for an armoured player.
        for (int height = low; height <= high; height++) {
            double raw = baseDamage() + perBlock * height;
            if (effectiveDamage(target, raw) >= hp) {
                return height;
            }
        }
        return high;
    }

    /**
     * Rough "damage the server will actually apply" for a target, used only to size the fall:
     * armour points (reduced by Breach), armour toughness, Protection enchantments and Resistance.
     * It deliberately ignores absorption timers and shields, and clamps rather than throwing.
     */
    private double effectiveDamage(LivingEntity target, double raw) {
        // A raised shield eats the whole mace hit; MaceKill's axe-before-mace path is what opens
        // it, so the model does not pretend a bigger fall would punch through.
        if (target.isBlocking()) {
            return 0.0;
        }
        double armor = target.getArmorValue() * (1.0 - 0.15 * breachLevel());
        double toughness = 0.0;
        try {
            toughness = target.getAttributeValue(
                    net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS);
        } catch (RuntimeException ignored) {
            toughness = 0.0;
        }
        double reduction = Math.min(20.0,
                Math.max(armor / 5.0, armor - raw / (2.0 + toughness / 4.0))) / 25.0;
        double damage = raw * (1.0 - reduction);
        damage *= 1.0 - Math.min(0.8, 0.04 * protectionLevel(target));
        if (target.hasEffect(net.minecraft.world.effect.MobEffects.DAMAGE_RESISTANCE)) {
            var resistance = target.getEffect(net.minecraft.world.effect.MobEffects.DAMAGE_RESISTANCE);
            damage *= Math.max(0.0, 1.0 - 0.2 * (resistance.getAmplifier() + 1));
        }
        return Math.max(0.0, damage);
    }

    /**
     * Health the target can actually spend before the swing lands: absorption only counts while
     * its effect outlives the attack cycle (a golden apple's Absorption IV otherwise expires
     * mid-flight), and Regeneration is folded in as healing over the same window.
     */
    private double effectiveHealth(LivingEntity target) {
        double hp = target.getHealth();
        var absorption = target.getEffect(net.minecraft.world.effect.MobEffects.ABSORPTION);
        if (absorption != null && absorption.getDuration() > 60) {
            hp += target.getAbsorptionAmount();
        }
        var regeneration = target.getEffect(net.minecraft.world.effect.MobEffects.REGENERATION);
        if (regeneration != null) {
            // Roughly one health per 2.5 s for level I, scaled by the amplifier, over the cycle.
            double perSecond = 0.4 * (regeneration.getAmplifier() + 1);
            hp += perSecond * (estimatedCycleTicks() / 20.0);
        }
        return hp;
    }

    /** Ticks a charge cycle takes from launch to hit, used by the regeneration estimate. */
    private int estimatedCycleTicks() {
        int climb = (int) Math.ceil(Math.min(settings.autoChargeMax, 34.0) / 22.0);
        int descent = 18;
        return settings.hitInterval + climb + descent + 4;
    }

    /** Total Protection levels on the target's four armour slots (approximate EPF). */
    private int protectionLevel(LivingEntity target) {
        if (mc.level == null) {
            return 0;
        }
        var registry = mc.level.registryAccess()
                .registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
        var protection = registry.getHolderOrThrow(
                net.minecraft.world.item.enchantment.Enchantments.PROTECTION);
        int total = 0;
        for (var stack : target.getArmorSlots()) {
            total += net.minecraft.world.item.enchantment.EnchantmentHelper
                    .getItemEnchantmentLevel(protection, stack);
        }
        return total;
    }

    /** Breach level on the held mace; each level removes 15% of the target's armour points. */
    private double breachLevel() {
        if (mc.player == null || mc.level == null) {
            return 0.0;
        }
        var stack = mc.player.getMainHandItem();
        if (stack.isEmpty()) {
            return 0.0;
        }
        var registry = mc.level.registryAccess()
                .registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
        var breach = registry.getHolderOrThrow(
                net.minecraft.world.item.enchantment.Enchantments.BREACH);
        return net.minecraft.world.item.enchantment.EnchantmentHelper
                .getItemEnchantmentLevel(breach, stack);
    }

    /**
     * Base hit damage as the game computes it: the attack-damage attribute already contains the
     * mace's own damage and the armour-side modifiers, and the flat enchantment bonus (Sharpness /
     * Smite) is added from the setting because the attribute does not include the conditional
     * enchantment bonus.
     */
    private double baseDamage() {
        double base = settings.smashBase;
        if (mc.player != null) {
            base = mc.player.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
        }
        return base + settings.enchantDamageBonus;
    }

    /** Smash damage per block: the vanilla four plus half a point per Density level on the held mace. */
    private double perBlock() {
        return settings.smashBonusPerBlock + 0.5 * densityLevel();
    }

    private double densityLevel() {
        if (mc.player == null || mc.level == null) {
            return 0.0;
        }
        var stack = mc.player.getMainHandItem();
        if (stack.isEmpty()) {
            return 0.0;
        }
        var registry = mc.level.registryAccess()
                .registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
        var density = registry.getHolderOrThrow(net.minecraft.world.item.enchantment.Enchantments.DENSITY);
        return net.minecraft.world.item.enchantment.EnchantmentHelper.getItemEnchantmentLevel(density, stack);
    }

    /** Ticks a body needs to fall {@code height} blocks with vanilla gravity, by simulation. */
    private static int fallTicks(int height) {
        double velocity = 0.0;
        double fallen = 0.0;
        int ticks = 0;
        while (fallen < height && ticks < 80) {
            velocity = (velocity - 0.08) * 0.98;
            fallen -= velocity;
            ticks++;
        }
        return ticks;
    }

    @Override
    public double maxHeight() {
        // Auto-charge and manual hold use different ceilings: the auto pulse is the one that has to
        // stay predictable, while a real hold keeps the user's own value.
        if (charge.isAuto()) {
            return settings.smartCharge ? smartHeight : settings.autoChargeMax;
        }
        return settings.chargeMax;
    }

    @Override
    public double releaseHeight() {
        return settings.chargeRelease;
    }

    @Override
    public boolean showHeight() {
        return settings.chargeShowHeight;
    }

    @Override
    public double speed() {
        return settings.chargeSpeed;
    }

    @Override
    public boolean explainRefusals() {
        return settings.mode == AuraSettings.Mode.BY_HAND;
    }

    @Override
    public void chargeMessage(String message, Object... args) {
        if (!settings.chargeMessages) {
            return;
        }
        say(args.length == 0 ? message : String.format(message, args));
    }

    @Override
    public void directAttack(LivingEntity target) {
        if (mc.gameMode != null && mc.player != null) {
            // The descent already built the real fall distance on the server's copy; keep MaceKill
            // from replacing it with its short spoof for this one hit.
            dev.macekill.api.MaceApi.markExternalAttack();
            mc.gameMode.attack(mc.player, target);
            mc.player.swing(InteractionHand.MAIN_HAND);
            record(target);
            // Same restore guarantee for the charge path and for BY_HAND, where the player's own
            // clicks go through the same controller.
            ElytraSupport.get().restore(mc.player);
        }
    }
}
