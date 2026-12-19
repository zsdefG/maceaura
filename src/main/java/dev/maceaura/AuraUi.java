package dev.maceaura;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Everything the combat logic wants to show, and nothing about how it is shown.
 *
 * <p>Implementations must be safe to call from the client thread at any time, must never throw,
 * and must treat every call as best effort - a dropped frame is not a combat error.</p>
 */
interface AuraUi {

    /** State palette shared by the status row, charge bar, landing ring and rhythm track. */
    int COLOR_READY = 0xFF6CE08A;
    int COLOR_CHARGING = 0xFFFFD166;
    int COLOR_DANGER = 0xFFFF5C5C;
    int COLOR_NEUTRAL = 0xFFB9C2D0;

    /** A UI that draws nothing; the default until an implementation is installed. */
    AuraUi NOOP = new AuraUi() {
        @Override
        public void hit(LivingEntity target, float amount, boolean crit) {
        }

        @Override
        public void miss(LivingEntity target) {
        }

        @Override
        public void landing(Vec3 center, double nearRadius, double farRadius, boolean imminent,
                            LivingEntity target) {
        }

        @Override
        public void landingOff() {
        }

        @Override
        public void rhythm(LivingEntity target) {
        }

        @Override
        public void cooldown(int ticksLeft, int totalTicks) {
        }

        @Override
        public void shieldBreak(@Nullable LivingEntity target, long millis) {
        }

        @Override
        public void charge(boolean active, double height, double max, boolean descending,
                           double releaseRemaining) {
        }

        @Override
        public void releaseCue(int index, double remaining) {
        }

        @Override
        public void clear() {
        }
    };

    /**
     * A hit landed: show the damage over {@code target}; {@code crit} appends the critical tag and
     * switches the marker to the crit colour.
     */
    void hit(LivingEntity target, float amount, boolean crit);

    /** The confirmation window ended with no health change: show a miss marker over the target. */
    void miss(LivingEntity target);

    /** Frame geometry for the charge's predicted landing; fed every frame while the charge runs. */
    void landing(Vec3 center, double nearRadius, double farRadius, boolean imminent, LivingEntity target);

    /** The charge ended: drop the ring immediately. */
    void landingOff();

    /** The target the rhythm track reads the invulnerability window from, or {@code null}. */
    void rhythm(LivingEntity target);

    /** Attack cooldown lane: remaining/total client ticks until the next swing is allowed. */
    void cooldown(int ticksLeft, int totalTicks);

    /**
     * Epoch milliseconds of MaceKill's last shield break; when {@code target} is non-null this call
     * is the event edge and the UI also pins a "破盾" overhead marker on that target.
     */
    void shieldBreak(@Nullable LivingEntity target, long millis);

    /**
     * Charge feedback. {@code releaseRemaining} is the distance left to the release height while
     * descending ({@link Double#NaN} otherwise) and drives the release countdown.
     */
    void charge(boolean active, double height, double max, boolean descending,
                double releaseRemaining);

    /** A countdown threshold just fired: index 0 = 2.0, 1 = 1.0, 2 = 0.5 blocks left. */
    void releaseCue(int index, double remaining);

    /** Drop every transient piece of state (module switched off, world change). */
    void clear();
}
