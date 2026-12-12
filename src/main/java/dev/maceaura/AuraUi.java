package dev.maceaura;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Everything the combat logic wants to show, and nothing about how it is shown.
 *
 * <p>This is the seam that lets MaceAura walk away from Meteor: the logic layer only ever calls
 * these five methods, so the renderer behind them can be Meteor's HUD today (see
 * {@code MeteorAuraUi}) and MaceKill's NightX UI tomorrow, without touching a single branch of the
 * targeting, charge or strike code.</p>
 *
 * <p>Implementations must be safe to call from the client thread at any time, must never throw, and
 * must treat every call as best effort - a dropped frame is not a combat error.</p>
 */
interface AuraUi {

    /** A UI that draws nothing; the default until an implementation is installed. */
    AuraUi NOOP = new AuraUi() {
        @Override
        public void hit(LivingEntity target, float amount, boolean crit) {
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
        public void shieldBreak(long millis) {
        }

        @Override
        public void charge(boolean active, double height, double max, boolean descending) {
        }

        @Override
        public void clear() {
        }
    };

    /** A hit landed: show {@code amount} over {@code target}; {@code crit} marks a smash. */
    void hit(LivingEntity target, float amount, boolean crit);

    /** Frame geometry for the charge's predicted landing; fed every frame while the charge runs. */
    void landing(Vec3 center, double nearRadius, double farRadius, boolean imminent, LivingEntity target);

    /** The charge ended: drop the ring immediately. */
    void landingOff();

    /** The target the rhythm element counts down for, or {@code null} to hide it. */
    void rhythm(LivingEntity target);

    /** Epoch milliseconds of MaceKill's last shield break, or {@code -1} to hide the hint. */
    void shieldBreak(long millis);

    /** Charge feedback: {@code active} is the state, {@code height}/{@code max} drive the bar. */
    void charge(boolean active, double height, double max, boolean descending);

    /** Drop every transient piece of state (module switched off, world change). */
    void clear();
}
