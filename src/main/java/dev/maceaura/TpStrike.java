package dev.maceaura;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * The teleport strike, ported from the standalone TPAura and re-budgeted for the mace.
 *
 * <p>The server applies a movement packet before the attack that follows it, so for one tick the
 * server's copy of the player can stand somewhere the client never went. {@code handleInteract}
 * measures reach against that copy, which is why a hit from nine blocks away lands. The client's own
 * position is untouched; only the server's bookkeeping is moved, and it is moved back before the
 * next tick so that entity AI, collisions and the next movement packet all agree with reality.</p>
 *
 * <p><b>Budget.</b> {@code handleMovePlayer} allows {@code 100 * q} squared blocks from the position
 * the server tick started at, where {@code q} counts movement packets in that tick and wraps back to
 * one past five. The client has already spent one packet on its own position by the time the aura
 * runs at {@code TickEvent.Post}, so four are left. Every sequence below fits in four, and every
 * single hop stays under 9.5 blocks: a server tick can split the batch between any two packets, and
 * the packet that opens the new tick is measured from scratch with {@code q = 1}.</p>
 *
 * <p>That origin does <em>not</em> move inside a tick. {@code firstGoodX/Y/Z} is written by
 * {@code resetPosition()} once per tick and is not refreshed when a move is accepted, so all packets
 * of a batch are measured against the same point. The allowance grows by 100 per packet, which makes
 * the <em>second</em> packet the binding one: it has 200 squared blocks, or 14.14 blocks of reach.
 * A split strike puts its landing spot on exactly that packet, so 14 is the real ceiling for the
 * setting's range - and a smash puts its climb there, so a target far above the player forces the
 * smash to be dropped rather than have the whole strike rejected.</p>
 *
 * <table>
 *   <caption>sequences</caption>
 *   <tr><th>case</th><th>packets</th><th>second packet</th></tr>
 *   <tr><td>short, smash</td><td>out, up, down, back</td><td>{@code h² + (dy + height)² ≤ 200}</td></tr>
 *   <tr><td>short, plain</td><td>out, back</td><td>distance ≤ 9.5</td></tr>
 *   <tr><td>far, plain</td><td>mid, out, mid, back</td><td>distance ≤ 14</td></tr>
 * </table>
 *
 * <p>The smash variant descends from the summit onto the target's feet in one packet. That descent
 * is what pays: {@code handleFall} adds the packet's downward delta to the attacker's
 * {@code fallDistance}, so the hit lands with a real smash bonus even though the client never
 * moved. The return packet is sent from 0.05 above the launch point; its upward delta makes the
 * server call {@code onLanding()} and clears that fall distance before the player ever touches the
 * ground. Without it the next landing would deal the full fall damage to the attacker.</p>
 *
 * <p>Headroom is checked at the <em>target</em>, not at the player: the climb happens above the
 * target's head. Path and landing checks reuse the TPAura sweep - the server runs
 * {@code player.move()} on every packet and clips it against blocks, and a clipped move is answered
 * with a teleport that undoes the whole strike.</p>
 */
final class TpStrike {

    /**
     * How the strike treats the target's head.
     *
     * <p>The three shapes exist because "bypass the head" can mean three different things, and the
     * packet cost differs: a vertical lift is one hop and cannot miss a block on the way, a landing
     * on top of the head is a normal split strike, and a path restriction costs nothing but
     * refusals.</p>
     */
    enum Mode {
        /** Vertical only: lift the copy over the head from the player's own column. */
        OVER_HEAD,
        /** Horizontal teleport whose landing spot is the top of the head, not the feet. */
        HEAD_LANDING,
        /** Feet landing as before, but the path may not cut through the target's body. */
        PATH_AROUND_HEAD
    }

    record Config(boolean smash,
                  double smashHeight,
                  double smashRange,
                  double maxRange,
                  boolean pathCheck,
                  boolean sameLevel,
                  boolean preview,
                  Mode mode) {
    }

    record Result(boolean attacked, String note) {
        static Result fail(String note) {
            return new Result(false, note);
        }
    }

    /** Largest hop that survives a server tick splitting the batch in two. */
    private static final double SAFE_HOP = 9.5;

    /**
     * Squared distance the second packet of a sequence may reach.
     *
     * <p>{@code firstGoodX/Y/Z} is written once per server tick by {@code resetPosition} and is
     * <em>not</em> refreshed when a move is accepted, so every packet in a batch is measured against
     * the position the tick started at - not against the previous packet. The allowance is
     * {@code 100 * q} squared blocks, {@code q} counting the packets received that tick, so the
     * second packet of a sequence has 200 to work with. Every packet after it gets another 100, and
     * by then the sequence is on its way back, so the second packet is the binding constraint.</p>
     */
    private static final double SECOND_HOP_SQ = 200.0;

    /** Two-hop reach implied by {@link #SECOND_HOP_SQ}, with a small margin for float drift. */
    private static final double MAX_SPLIT = 14.0;

    private TpStrike() {
    }

    /**
     * Runs one strike, or explains why it could not.
     *
     * @param usedPackets movement packets this client has already sent in the current tick; the
     *                    sequence is only allowed to fill the tick up to five
     * @param log         receives a line for previews and for failures worth reporting
     */
    static Result execute(Minecraft mc, LocalPlayer player, ClientLevel world,
                          ClientPacketListener connection, LivingEntity target,
                          Config config, int usedPackets, Consumer<String> log) {
        if (mc.gameMode == null || connection == null) {
            return Result.fail("no connection");
        }

        Vec3 origin = player.position();
        Vec3 spot = landingSpot(player, world, target, config.mode());
        if (spot == null) {
            return Result.fail("tp: no free spot around the target");
        }

        double dx = spot.x - origin.x;
        double dz = spot.z - origin.z;
        double dy = spot.y - origin.y;
        double horizontal = Math.hypot(dx, dz);
        double distance = Math.sqrt(horizontal * horizontal + dy * dy);

        if (distance > config.maxRange()) {
            return Result.fail(String.format(Locale.ROOT, "tp: %.1f blocks is out of range", distance));
        }
        if (config.mode() == Mode.OVER_HEAD && horizontal > 4.0) {
            // The vertical mode deliberately does not move the copy sideways, so the swing has to
            // come from wherever the player already stands: melee horizontal reach or no strike.
            return Result.fail(String.format(Locale.ROOT,
                    "tp: overhead mode does not move sideways (%.1f blocks away)", horizontal));
        }
        // Same-level is judged on the target's feet, not on the landing spot: the whole point of
        // the head-landing mode is that the spot sits two and a half blocks above the player, and
        // measuring that spot here refused every head strike as a "height difference".
        if (config.sameLevel() && Math.abs(target.getY() - origin.y) > 2.0) {
            return Result.fail("tp: height difference above two blocks");
        }
        if (config.pathCheck() && !pathClear(player, world, origin, spot, target, config.mode())) {
            return Result.fail("tp: path blocked");
        }

        int height = 0;
        if (config.smash() && horizontal <= config.smashRange()) {
            int room = headroomAt(player, world, spot, (int) Math.floor(config.smashHeight()));
            height = Math.min(room, (int) Math.floor(config.smashHeight()));
            if (height < 3) {
                height = 0;
            }
        }
        boolean smash = height >= 3;
        // The budget is measured in three dimensions, so the split has to be too. A target eight
        // blocks away and eight blocks up is 11.3 blocks of movement, not 8: keying this on the
        // horizontal distance alone let it through as one hop, and the server answers a hop over
        // ten blocks with "moved too quickly" and a teleport that undoes the strike.
        boolean split = distance > SAFE_HOP;

        // A split strike puts its landing spot on the second packet, and that is the furthest the
        // budget reaches: everything after it is on the way back.
        if (split && distance > MAX_SPLIT) {
            return Result.fail(String.format(Locale.ROOT,
                    "tp: %.1f blocks is past the two-hop budget (max %.1f)", distance, MAX_SPLIT));
        }

        // The climb adds its height on top of the landing spot and is also the second packet, so
        // horizontal² + (dy + height)² is what the server measures.
        if (smash) {
            double climbSq = horizontal * horizontal + (dy + height) * (dy + height);
            if (climbSq > SECOND_HOP_SQ) {
                smash = false;
                height = 0;
            }
        }

        // Only the non-smash return goes through the player's own position, so this is the one that
        // has to check the ceiling above the player.
        boolean canClear = !blocked(player, world, player.getBoundingBox().move(0.0, 0.05, 0.0));

        int needed = (split ? 2 : 1) + (smash ? 2 : 0) + (split ? 2 : 1);
        if (usedPackets + needed > 5 && smash) {
            // The climb costs two packets. When only the plain sequence fits, take the plain one:
            // a hit without the bonus beats a perfect sequence that is never sent.
            smash = false;
            height = 0;
            needed = (split ? 2 : 1) + (split ? 2 : 1);
        }
        if (usedPackets + needed > 5) {
            return Result.fail("tp: no packet budget (" + usedPackets + "+" + needed + ")");
        }

        // The lift is only there to clear fall distance. Smash returns above the landing spot
        // rather than above the start, for a reason that only shows up when the target is higher
        // than the player: onLanding is called for an upward delta, and a return to the start
        // would be a descent in that case, leaving the whole fake fall to be collected by the next
        // real landing. The gap the client's next packet has to close is then the strike distance
        // itself, which is inside the next tick's budget by construction.
        double returnX = smash ? spot.x : origin.x;
        double returnY = smash ? spot.y + 0.05 : (canClear ? origin.y + 0.05 : origin.y);
        double returnZ = smash ? spot.z : origin.z;

        String plan = String.format(Locale.ROOT, "tp: d=%.1f h=%d packets=%d%s",
                distance, height, needed, smash ? " smash" : "");

        if (config.preview()) {
            log.accept("preview " + plan);
            // Already printed. An empty note keeps the caller from printing the same line a second
            // time on its refusal path.
            return new Result(false, "");
        }

        HandSwitch hands = new HandSwitch();
        if (!hands.begin(player, connection)) {
            return Result.fail("tp: no mace in the hotbar");
        }

        try {
            if (!split) {
                sendPos(connection, spot.x, spot.y, spot.z);
                if (smash) {
                    sendPos(connection, spot.x, spot.y + height, spot.z);
                    sendPos(connection, spot.x, spot.y, spot.z);
                }
                attack(mc, player, target);
                sendPos(connection, returnX, returnY, returnZ);
            } else {
                // Halfway in all three axes, not just two. A midpoint that keeps the old height
                // leaves the whole vertical change in one hop, which is the hop that was already
                // too long.
                double midX = (origin.x + spot.x) * 0.5;
                double midY = (origin.y + spot.y) * 0.5;
                double midZ = (origin.z + spot.z) * 0.5;
                sendPos(connection, midX, midY, midZ);
                sendPos(connection, spot.x, spot.y, spot.z);
                attack(mc, player, target);
                sendPos(connection, midX, midY, midZ);
                sendPos(connection, returnX, returnY, returnZ);
            }
        } finally {
            hands.end(player, connection);
        }

        log.accept(plan);
        return new Result(true, plan);
    }

    /**
     * Attacks with MaceKill held off for this one packet.
     *
     * <p>MaceKill hooks the outgoing attack packet, so it would otherwise prepend its own climb -
     * four more movement packets, in the same tick, after the budget has already been spent. The
     * previous enabled state is restored rather than assumed, because the user may have turned
     * MaceKill off on purpose.</p>
     */
    private static void attack(Minecraft mc, LocalPlayer player, LivingEntity target) {
        mc.gameMode.attack(player, target);
        player.swing(InteractionHand.MAIN_HAND);
    }

    private static void sendPos(ClientPacketListener connection, double x, double y, double z) {
        connection.send(new ServerboundMovePlayerPacket.Pos(x, y, z, false));
    }

    /**
     * Finds a spot around the target where the player's own box fits.
     *
     * <p>The target's feet are tried first, then half a block up and one block up, then one block to
     * each side. Standing inside the target's hitbox is fine - {@code move()} only checks blocks -
     * but standing inside a slab or a stair is not: the server clips the move and answers with
     * {@code moved wrongly}.</p>
     */
    private static Vec3 landingSpot(LocalPlayer player, ClientLevel world, LivingEntity target,
                                    Mode mode) {
        Vec3 base = target.position();
        Vec3[] candidates;
        if (mode == Mode.OVER_HEAD) {
            // Same column as the player: the point is the top of the head, and a vertical hop
            // cannot be clipped by the blocks a horizontal one would cross.
            candidates = new Vec3[]{new Vec3(player.getX(),
                    base.y + target.getBbHeight() + 0.5, player.getZ())};
        } else if (mode == Mode.HEAD_LANDING) {
            Vec3 head = new Vec3(base.x, base.y + target.getBbHeight() + 0.5, base.z);
            candidates = new Vec3[]{
                    head,
                    head.add(0.8, 0.0, 0.0),
                    head.add(-0.8, 0.0, 0.0),
                    head.add(0.0, 0.0, 0.8),
                    head.add(0.0, 0.0, -0.8),
                    head.add(0.5, 0.5, 0.0)
            };
        } else {
            candidates = new Vec3[]{
                    base,
                    base.add(0.0, 0.5, 0.0),
                    base.add(0.0, 1.0, 0.0),
                    base.add(0.8, 0.0, 0.0),
                    base.add(-0.8, 0.0, 0.0),
                    base.add(0.0, 0.0, 0.8),
                    base.add(0.0, 0.0, -0.8)
            };
        }

        Vec3 from = player.position();
        AABB box = player.getBoundingBox();
        for (Vec3 candidate : candidates) {
            AABB moved = box.move(candidate.x - from.x, candidate.y - from.y, candidate.z - from.z);
            if (moved.minY < world.getMinBuildHeight() || moved.maxY > world.getMaxBuildHeight()) {
                continue;
            }
            if (!blocked(player, world, moved)) {
                return candidate;
            }
        }
        return null;
    }

    /** Samples the whole walk for blocks; half-block strides cannot skip a 0.6 wide box. */
    private static boolean pathClear(LocalPlayer player, ClientLevel world, Vec3 from, Vec3 to,
                                     LivingEntity target, Mode mode) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length < 1.0E-4) {
            return true;
        }
        int steps = Math.max(2, (int) Math.ceil(length / 0.25));
        AABB base = player.getBoundingBox();
        for (int i = 1; i <= steps; i++) {
            double t = i / (double) steps;
            AABB moved = base.move(dx * t, dy * t, dz * t);
            if (blocked(player, world, moved)) {
                return false;
            }
            if (mode == Mode.PATH_AROUND_HEAD && moved.intersects(target.getBoundingBox())) {
                // Walking the copy through the target is what this mode exists to refuse.
                return false;
            }
        }
        return true;
    }

    /** @return the highest climb up to {@code limit} that is clear above the landing spot. */
    private static int headroomAt(LocalPlayer player, ClientLevel world, Vec3 spot, int limit) {
        Vec3 from = player.position();
        AABB box = player.getBoundingBox().move(spot.x - from.x, spot.y - from.y, spot.z - from.z);
        for (int height = 1; height <= limit; height++) {
            if (blocked(player, world, box.move(0.0, height, 0.0))) {
                return height - 1;
            }
        }
        return limit;
    }

    private static boolean blocked(LocalPlayer player, ClientLevel world, AABB box) {
        for (VoxelShape shape : world.getBlockCollisions(player, box)) {
            if (!shape.isEmpty()) {
                return true;
            }
        }
        return false;
    }
}
