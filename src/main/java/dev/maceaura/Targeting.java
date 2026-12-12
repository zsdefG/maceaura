package dev.maceaura;


import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The target picker, deliberately separate from everything that swings.
 *
 * <p>Three consumers share it: the melee smash, the teleport strike and the charge. They disagree
 * about reach, and they disagree about what "near" means (the charge measures from the launch point
 * rather than from the camera), so the eye position is a parameter instead of being read from the
 * player. That is the whole reason this is its own class: the old aura mixed target selection into
 * its tick handler, and merging a second attack mode into that would have produced two subtly
 * different filters.</p>
 *
 * <p>Reach is eye-to-hitbox, which is the metric the server uses in
 * {@code canInteractWithEntity}. Centre-to-centre is the intuitive one and the wrong one: a hoglin
 * two blocks away by centre can still be outside the box distance the server accepts, and a wide
 * mob whose centre is five blocks away can be inside it.</p>
 *
 * <p>{@link #acquire} adds stickiness on top of {@link #find}. Without it the best target can change
 * every tick as two mobs swap places, and a charge that locked on at launch would suddenly aim at
 * something else. A target is kept until it dies, leaves the reach, or {@code switchDelay} ticks
 * have passed - whichever comes first.</p>
 */
public final class Targeting {

    /** How candidates are ranked; the three the mod exposes in the NightX settings. */
    public enum SortPriority {
        LOWEST_HEALTH, CLOSEST, CROSSHAIR;

        /** Ranking used by the picker: health first, id as a stable tiebreak. */
        public int compare(LivingEntity first, LivingEntity second) {
            int health = Double.compare(first.getHealth(), second.getHealth());
            return health != 0 ? health : Integer.compare(first.getId(), second.getId());
        }
    }


    /**
     * The part of the configuration that describes <em>what</em> may be attacked. Reach is passed
     * separately because it changes per call: melee wants 3.8, a teleport strike wants 12.
     */
    public record Options(Set<EntityType<?>> types,
                          boolean ignoreFriends,
                          boolean ignoreTamed,
                          boolean ignoreNamed,
                          boolean ignoreInvisible,
                          double fov,
                          boolean requireSight,
                          SortPriority priority,
                          boolean aimFirst) {

        /**
         * The same filters with both camera-dependent parts removed.
         *
         * <p>The fov gate and the crosshair ranking are both measured with the player's view vector,
         * and that vector starts at the camera. It only means something for a search made from the
         * camera's own position. A search from anywhere else - the landing point of a charge, a
         * hundred blocks up and thirty away - would rank candidates by the angle between two
         * unrelated vectors, and a narrow fov would filter out the only target in reach.</p>
         */
        public Options fromRemoteEye() {
            return new Options(types, ignoreFriends, ignoreTamed, ignoreNamed, ignoreInvisible,
                    180.0, requireSight, priority, false);
        }
    }

    /** The current sticky target, or {@code null}. */
    private LivingEntity current;

    /** Ticks since {@link #current} was picked, used by {@code switchDelay}. */
    private int age;

    public LivingEntity current() {
        return current;
    }

    public int age() {
        return age;
    }

    public void clear() {
        current = null;
        age = 0;
    }

    /**
     * Returns the target to use this tick, keeping the previous one while it is still reasonable.
     *
     * @param eye        where the reach is measured from; the charge passes the launch point rather
     *                   than the camera, because the server will judge the hit from up there
     * @param range      eye-to-hitbox reach
     * @param wallsRange targets farther than this must also be in sight; pass {@code range} to
     *                   disable the ray entirely
     * @param sticky     whether a target survives a closer newcomer until {@code switchDelay}
     * @param switchDelay ticks a target is kept before the picker is allowed to change its mind
     */
    public LivingEntity acquire(Player player, Level world, Vec3 eye, double range, double wallsRange,
                                Options options, boolean sticky, int switchDelay) {
        return acquire(player, eye, range, wallsRange, options, sticky, switchDelay,
                scan(player, world, eye, range, options, new ArrayList<>()));
    }

    /**
     * The same sticky acquire over candidates another picker already swept for.
     *
     * <p>Two pickers running in the same tick have the same eligibility filters and overlapping
     * search boxes, so sweeping once and ranking twice produces the same answer for both. The sweep
     * is the expensive part; this half is a few multiplications per candidate.
     */
    public LivingEntity acquire(Player player, Vec3 eye, double range, double wallsRange,
                                Options options, boolean sticky, int switchDelay,
                                List<LivingEntity> candidates) {
        age++;

        if (current != null && !stillValid(player, current, eye, range, wallsRange, options)) {
            current = null;
        }
        if (current != null && sticky && age < switchDelay) {
            return current;
        }

        LivingEntity best = best(player, eye, range, wallsRange, options, candidates);
        if (best != current) {
            current = best;
            age = 0;
        }
        return current;
    }

    /**
     * Stateless search. Used by the charge at the moment of impact, where the "current" target from
     * the previous tick is meaningless because the player has been in the air for a second.
     */
    public LivingEntity find(Player player, Level world, Vec3 eye, double range, double wallsRange,
                             Options options) {
        return best(player, eye, range, wallsRange, options,
                scan(player, world, eye, range, options, new ArrayList<>()));
    }

    /**
     * Stateless search over candidates already collected by {@link #scan}.
     *
     * <p>The teleport strike and the melee swing both run in the same tick, with the same filters,
     * and the strike's reach always contains the melee one. Sweeping the world twice for that used
     * to walk the same chunk sections twice; the wider sweep is a superset, and each picker applies
     * its own reach, sight test and fov on top.
     */
    public LivingEntity find(Player player, Vec3 eye, double range, double wallsRange,
                             Options options, List<LivingEntity> candidates) {
        return best(player, eye, range, wallsRange, options, candidates);
    }

    /**
     * Collects, into {@code out}, every entity that passes the shared filters inside a reach.
     *
     * <p>Range, sight and fov are deliberately <em>not</em> applied here: they differ per picker
     * (melee 3.8, teleport 12), and re-testing them on an already filtered list costs a handful of
     * multiplications, while the world sweep costs a walk over every chunk section the box touches.
     * {@code out} is cleared first so a tick handler can keep one buffer instead of allocating an
     * {@code ArrayList} per picker per tick.
     *
     * <p>Only the shared part of {@code options} is used. Callers must pass option sets whose
     * eligibility fields agree; {@code MaceAura} builds all of them from the same settings, so that
     * holds by construction.
     */
    public static List<LivingEntity> scan(Player player, Level world, Vec3 eye, double widestRange,
                                          Options options, List<LivingEntity> out) {
        out.clear();
        if (player == null || world == null || widestRange <= 0.0) {
            return out;
        }
        AABB search = new AABB(eye, eye).inflate(widestRange + 1.0);
        for (Entity entity : world.getEntities(player, search,
                candidate -> candidate instanceof LivingEntity && eligible(candidate, player, options))) {
            out.add((LivingEntity) entity);
        }
        return out;
    }

    /**
     * The single winner among {@code candidates}, or {@code null}.
     *
     * <p>One pass instead of {@code sort() + get(0)}: the comparator only ever answers "which one
     * wins", a sort is O(n log n) plus an internal copy of the list, and {@code List.sort} throws
     * when a user-selectable priority comparator is not a consistent order across three elements
     * (comparing health against distance is exactly that). The strict comparison keeps the earlier
     * candidate on a tie, which is what the stable sort did.
     */
    private LivingEntity best(Player player, Vec3 eye, double range, double wallsRange,
                              Options options, List<LivingEntity> candidates) {
        if (player == null || range <= 0.0 || candidates.isEmpty()) {
            return null;
        }

        double reachSq = range * range;
        // The ray only costs anything when the two ranges differ. With walls-range equal to range -
        // the default - the sight branch never runs, which matches what the server does: it never
        // looks at line of sight for a melee hit.
        double hiddenSq = Math.min(wallsRange, range) * Math.min(wallsRange, range);
        boolean needsLook = options.fov() < 180.0 || options.aimFirst();
        Vec3 look = needsLook ? player.getViewVector(1.0F) : null;

        LivingEntity best = null;
        for (int i = 0; i < candidates.size(); i++) {
            LivingEntity living = candidates.get(i);
            double distanceSq = living.getBoundingBox().distanceToSqr(eye);
            if (distanceSq > reachSq) {
                continue;
            }
            if (distanceSq > hiddenSq && options.requireSight() && !player.hasLineOfSight(living)) {
                continue;
            }
            if (options.fov() < 180.0 && !insideFov(look, eye, living, options.fov())) {
                continue;
            }
            if (best == null || preferred(look, eye, options, living, best)) {
                best = living;
            }
        }
        return best;
    }

    /** Whether {@code candidate} outranks {@code incumbent} under the options' own ranking. */
    private static boolean preferred(Vec3 look, Vec3 eye, Options options, LivingEntity candidate,
                                     LivingEntity incumbent) {
        if (options.aimFirst()) {
            // "Closest to the crosshair", not closest in space: the score is the cosine between the
            // view vector and the direction to the target's box centre, so the highest value is the
            // entity the player is actually pointing at.
            return aimScore(look, eye, candidate) > aimScore(look, eye, incumbent);
        }
        return options.priority().compare(candidate, incumbent) < 0;
    }

    /** Cosine between the view vector and the direction to the entity's box centre, in [-1, 1]. */
    private static double aimScore(Vec3 look, Vec3 eye, LivingEntity entity) {
        Vec3 to = entity.getBoundingBox().getCenter().subtract(eye);
        double length = to.length();
        if (length < 1.0E-4) {
            return 1.0;
        }
        return look.dot(to.scale(1.0 / length));
    }

    private boolean stillValid(Player player, LivingEntity entity, Vec3 eye, double range,
                               double wallsRange, Options options) {
        if (!eligible(entity, player, options)) {
            return false;
        }
        double distanceSq = entity.getBoundingBox().distanceToSqr(eye);
        if (distanceSq > range * range) {
            return false;
        }
        if (distanceSq > wallsRange * wallsRange && options.requireSight() && !player.hasLineOfSight(entity)) {
            return false;
        }
        return options.fov() >= 180.0 || insideFov(player.getViewVector(1.0F), eye, entity, options.fov());
    }

    private static boolean eligible(Entity entity, Player viewer, Options options) {
        if (!(entity instanceof LivingEntity living)) {
            return false;
        }
        if (living == viewer || !living.isAlive() || living.isRemoved() || living.isSpectator()) {
            return false;
        }
        // An armour stand takes the hit and consumes the whole burst without ever losing health.
        if (living instanceof ArmorStand) {
            return false;
        }
        if (living instanceof Player player) {
            if (player.isCreative() || player.isSpectator()) {
                return false;
            }
            if (options.ignoreFriends() && false) {
                return false;
            }
        }
        if (options.ignoreTamed() && isTamed(living)) {
            return false;
        }
        if (options.ignoreNamed() && living.hasCustomName()) {
            return false;
        }
        if (options.ignoreInvisible() && living.isInvisible()) {
            return false;
        }
        Set<EntityType<?>> types = options.types();
        return types.isEmpty() || types.contains(living.getType());
    }

    private static boolean insideFov(Vec3 look, Vec3 eye, LivingEntity entity, double fov) {
        Vec3 to = entity.getBoundingBox().getCenter().subtract(eye);
        double length = to.length();
        if (length < 1.0E-4) {
            return true;
        }
        double dot = look.dot(to.scale(1.0 / length));
        dot = Math.max(-1.0, Math.min(1.0, dot));
        return Math.toDegrees(Math.acos(dot)) <= fov;
    }

    /**
     * Wolves, cats and parrots go through {@link TamableAnimal}; horses, donkeys and llamas keep the
     * flag in {@link AbstractHorse} and share no other interface.
     */
    private static boolean isTamed(LivingEntity living) {
        if (living instanceof TamableAnimal tamable) {
            return tamable.isTame();
        }
        return living instanceof AbstractHorse horse && horse.isTamed();
    }
}
