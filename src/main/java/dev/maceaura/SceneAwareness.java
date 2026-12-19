package dev.maceaura;

import java.util.EnumSet;

/**
 * Detects the current scene (open field / indoors / water / elytra / vehicle / downhill / high
 * latency) once per client tick and turns it into a {@link SceneProfile.Profile}.
 *
 * <p>Pure Java on purpose: every input comes through {@link SceneSensor} and the thresholds are
 * plain arguments, so the whole detection matrix is exercised headlessly by
 * {@code Mace/scene-check} (the only Minecraft-facing code is the thin
 * {@link MinecraftSceneSensor} adapter).</p>
 *
 * <p>Terrain tags are mutually exclusive and picked by priority (vehicle &gt; water &gt; elytra
 * &gt; indoor &gt; downhill &gt; open); {@code HIGH_PING} is orthogonal and stacks on any of
 * them. Detection is recomputed every tick so leaving a bad spot restores the full settings on
 * the very next tick; the only carried state is the smoothed latency.</p>
 */
final class SceneAwareness {

    /** Only the first {@code headroomThreshold + 1} blocks above the player matter for the indoor test. */
    static final int INDOOR_PROBE_CAP = 17;

    /** Horizontal speed below which the player is not "moving downhill", in blocks per tick. */
    static final double DOWNHILL_MIN_SPEED = 0.06;

    /** How far ahead the downhill probe looks, in ticks of current horizontal velocity. */
    static final double DOWNHILL_LOOKAHEAD_TICKS = 4.0;
    static final double DOWNHILL_LOOKAHEAD_MIN = 0.8;
    static final double DOWNHILL_LOOKAHEAD_MAX = 2.5;

    private int smoothedPing = -1;
    private SceneProfile.Profile current = SceneProfile.baseline();

    SceneProfile.Profile current() {
        return current;
    }

    void reset() {
        smoothedPing = -1;
        current = SceneProfile.baseline();
    }

    /**
     * Samples the scene for this tick.
     *
     * @param rawPing         latest round-trip latency in milliseconds, or negative when unknown
     * @param enabled         false keeps the open-field baseline
     * @param pingThreshold   smoothed ping above which {@code HIGH_PING} is added
     * @param headroomThreshold ceiling clearance treated as indoor when the sky is visible
     * @param ownElytraSwap   true while a charge of ours has swapped an elytra into the chest slot
     *                        and has not restored it yet ({@code EquipmentOverride.hasPendingElytra()}):
     *                        that self-inflicted swap must not downgrade the charge that owns it.
     *                        An elytra the player is wearing on their own (nothing pending) is never
     *                        hidden and is reported as {@code ELYTRA} for the whole charge.
     */
    SceneProfile.Profile sample(SceneSensor sensor, int rawPing, boolean enabled, int pingThreshold,
                                int headroomThreshold, boolean ownElytraSwap) {
        if (!enabled) {
            current = SceneProfile.baseline();
            return current;
        }
        int ping = smoothPing(rawPing);
        EnumSet<SceneProfile.Scene> tags = EnumSet.noneOf(SceneProfile.Scene.class);

        if (sensor.isPassenger()) {
            tags.add(SceneProfile.Scene.VEHICLE);
        } else if (sensor.isInLiquid()) {
            tags.add(SceneProfile.Scene.WATER);
        } else if (sensor.isFallFlying() || (!ownElytraSwap && sensor.wearsElytra())) {
            tags.add(SceneProfile.Scene.ELYTRA);
        } else if (isIndoor(sensor, headroomThreshold)) {
            tags.add(SceneProfile.Scene.INDOOR);
        } else if (sensor.onGround() && isDownhill(sensor)) {
            tags.add(SceneProfile.Scene.DOWNHILL);
        } else {
            tags.add(SceneProfile.Scene.OPEN);
        }

        if (ping >= 0 && ping > pingThreshold) {
            tags.add(SceneProfile.Scene.HIGH_PING);
        }
        current = SceneProfile.of(tags);
        return current;
    }

    /** Half-life-one-step average: a spike registers the same tick and clears within a few ticks. */
    private int smoothPing(int rawPing) {
        if (rawPing < 0) {
            return smoothedPing;
        }
        if (smoothedPing < 0) {
            smoothedPing = rawPing;
        } else {
            smoothedPing = (smoothedPing + rawPing) / 2;
        }
        return smoothedPing;
    }

    /**
     * Indoor = the sky column above the player is blocked, or there is not enough free space
     * above the head to climb a full charge anyway. The ceiling scan is capped at the configured
     * threshold + 1, so a clear outdoor column answers without walking any blocks.
     */
    static boolean isIndoor(SceneSensor sensor, int headroomThreshold) {
        if (!sensor.canSeeSky()) {
            return true;
        }
        int limit = Math.max(2, Math.min(INDOOR_PROBE_CAP, headroomThreshold + 1));
        return sensor.freeBlocksAbove(limit) <= headroomThreshold;
    }

    /**
     * Downhill = standing on ground and walking towards a column that has no floor at the current
     * foot level but does have one within a couple of blocks below it. Flat ground (floor continues
     * at the same level) and a wall ahead (blocked at foot level, which the collision tests see as
     * the same-level slab) both answer false.
     */
    static boolean isDownhill(SceneSensor sensor) {
        double dx = sensor.motionX();
        double dz = sensor.motionZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        if (horizontal < DOWNHILL_MIN_SPEED) {
            return false;
        }
        double look = Math.max(DOWNHILL_LOOKAHEAD_MIN,
                Math.min(DOWNHILL_LOOKAHEAD_MAX, horizontal * DOWNHILL_LOOKAHEAD_TICKS));
        double aheadX = sensor.x() + dx / horizontal * look;
        double aheadZ = sensor.z() + dz / horizontal * look;
        double feetY = sensor.y();
        if (sensor.solidAt(aheadX, aheadZ, feetY - 0.55, feetY - 0.02)) {
            return false;
        }
        return sensor.solidAt(aheadX, aheadZ, feetY - 2.5, feetY - 0.55);
    }
}
