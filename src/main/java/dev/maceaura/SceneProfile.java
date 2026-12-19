package dev.maceaura;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.StringJoiner;

/**
 * Scene tags and the conservative parameter envelope they impose.
 *
 * <p>Pure Java on purpose: no Minecraft types, so the composition rules can be compiled and
 * checked on their own. {@link SceneAwareness} does the detection and hands a tag set here;
 * {@link MaceAura} reads the resulting {@link Profile} instead of the raw settings when it
 * computes charge ceilings, step/packet caps and whether the attack paths may fire.</p>
 *
 * <p>Why "conservative": the base settings are tuned for the open-field case where a charge can
 * climb freely and the server accepts the movement burst. Under a roof, in water, on an elytra,
 * in a vehicle, on a slope or on a high-latency link the same numbers either do nothing
 * (fall distance is clamped while gliding / in water) or cost a server position correction.
 * Each tag only ever lowers a ceiling or turns a risky path off; tags combine by taking the
 * strictest value, so stacking them never relaxes a constraint.</p>
 */
final class SceneProfile {

    /** What the player is currently standing in / doing. {@code OPEN} is the no-constraint baseline. */
    enum Scene {
        OPEN("开阔"),
        INDOOR("室内"),
        WATER("水域"),
        ELYTRA("鞘翅"),
        VEHICLE("载具"),
        DOWNHILL("下坡"),
        HIGH_PING("高延迟");

        private final String label;

        Scene(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    /**
     * Effective limits for one tick.
     *
     * @param active            tags that produced this profile (always contains at least one)
     * @param heightScale       multiplier applied to the charge height ceiling (0.0-1.0)
     * @param stepCap           upper bound for blocks moved per tick
     * @param burstCap          upper bound for movement packets per tick (1-2)
     * @param speedScale        multiplier on the budget-safety speed setting
     * @param allowCharge       may the charge state machine run at all
     * @param allowAutoCharge   may auto-charge (the synthetic key pulse) start a climb
     * @param allowMelee        may the melee swing path fire
     * @param allowElytra       may a charge swap the chestplate for an elytra
     */
    record Profile(Set<Scene> active, double heightScale, int stepCap, int burstCap, double speedScale,
                   boolean allowCharge, boolean allowAutoCharge, boolean allowMelee,
                   boolean allowElytra) {

        Profile {
            Set<Scene> copy = EnumSet.noneOf(Scene.class);
            if (active != null) {
                copy.addAll(active);
            }
            if (copy.isEmpty()) {
                copy.add(Scene.OPEN);
            }
            active = Collections.unmodifiableSet(copy);
        }

        /** Human-readable tags, e.g. {@code 室内+高延迟}. OPEN is dropped when another terrain tag is present. */
        String label() {
            Set<Scene> shown = EnumSet.copyOf(active);
            if (shown.size() > 1) {
                shown.remove(Scene.OPEN);
            }
            StringJoiner joiner = new StringJoiner("+");
            for (Scene scene : shown) {
                joiner.add(scene.label());
            }
            return joiner.toString();
        }

        /** What differs from the open-field baseline, for the debug log line. */
        String describe() {
            if (active.size() == 1 && active.contains(Scene.OPEN)) {
                return "基准参数（无额外限制）";
            }
            StringJoiner joiner = new StringJoiner(" · ");
            if (heightScale < 0.999) {
                joiner.add(String.format(java.util.Locale.ROOT, "蓄力上限×%.1f", heightScale));
            }
            if (stepCap < 12) {
                joiner.add("步长≤" + stepCap);
            }
            if (burstCap < 2) {
                joiner.add("每tick包数≤" + burstCap);
            }
            if (speedScale < 0.999) {
                joiner.add(String.format(java.util.Locale.ROOT, "预算倍率×%.2f", speedScale));
            }
            if (!allowCharge) {
                joiner.add("禁用蓄力");
            }
            if (!allowAutoCharge) {
                joiner.add("禁用自动蓄力");
            }
            if (!allowMelee) {
                joiner.add("禁用近战");
            }
            if (!allowElytra) {
                joiner.add("关闭鞘翅加速");
            }
            return joiner.length() == 0 ? "基准参数（无额外限制）" : joiner.toString();
        }
    }

    private SceneProfile() {
    }

    static Profile baseline() {
        return of(EnumSet.of(Scene.OPEN));
    }

    /**
     * Folds a tag set into the strictest limits each tag asks for.
     *
     * <p>Table (each row is cumulative with {@code min}/{@code &&}):</p>
     * <ul>
     *   <li>INDOOR — ceiling ×0.5, step ≤6 (the climb is clamped by headroom anyway, and a 9-block
     *       hop has the least room to absorb a merged tick); elytra boost stays allowed because the
     *       climb column is verified clear by headroom and the glide is what the user asked for;</li>
     *   <li>WATER — no auto-charge, no elytra swap: in water a smash cannot build fall distance
     *       and an elytra cannot start a glide;</li>
     *   <li>ELYTRA — ceiling ×0.7, step ≤8, no auto-charge: a smash while fall-flying is rejected
     *       server-side. Elytra boost stays ON here: the player is already wearing (or gliding
     *       with) an elytra, and {@code wearElytra} is a no-op that returns success, which is what
     *       lets the charge enter its glide path;</li>
     *   <li>VEHICLE — every automatic attack path off; the seat drives the server copy, and any
     *       client-side movement burst fights it;</li>
     *   <li>DOWNHILL — ceiling ×0.6, step ≤7: the descent is shorter to the already-lower ground;</li>
     *   <li>HIGH_PING — ceiling ×0.6, step ≤6, one packet per tick, speed ×0.9: merged client ticks
     *       are far more likely at high latency, and a single packet at 6.5 blocks is the only
     *       shape that survives a three-tick merge (see ChargeController's REACH_SINGLE /
     *       REACH_DOUBLE notes).</li>
     * </ul>
     */
    static Profile of(Set<Scene> tags) {
        double height = 1.0;
        int step = 12;
        int burst = 2;
        double speed = 1.0;
        boolean charge = true;
        boolean autoCharge = true;
        boolean melee = true;
        boolean elytra = true;
        if (tags != null) {
            for (Scene scene : tags) {
                if (scene == null) {
                    continue;
                }
                switch (scene) {
                    case OPEN -> {
                    }
                    case INDOOR -> {
                        height = Math.min(height, 0.5);
                        step = Math.min(step, 6);
                    }
                    case WATER -> {
                        autoCharge = false;
                        elytra = false;
                    }
                    case ELYTRA -> {
                        height = Math.min(height, 0.7);
                        step = Math.min(step, 8);
                        autoCharge = false;
                    }
                    case VEHICLE -> {
                        height = Math.min(height, 0.0);
                        charge = false;
                        autoCharge = false;
                        melee = false;
                        elytra = false;
                    }
                    case DOWNHILL -> {
                        height = Math.min(height, 0.6);
                        step = Math.min(step, 7);
                    }
                    case HIGH_PING -> {
                        height = Math.min(height, 0.6);
                        step = Math.min(step, 6);
                        burst = Math.min(burst, 1);
                        speed = Math.min(speed, 0.9);
                    }
                }
            }
        }
        Set<Scene> active = EnumSet.noneOf(Scene.class);
        if (tags != null) {
            for (Scene scene : tags) {
                if (scene != null) {
                    active.add(scene);
                }
            }
        }
        return new Profile(active, height, step, burst, speed, charge, autoCharge, melee, elytra);
    }
}
