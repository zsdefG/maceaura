package dev.maceaura;

/**
 * Everything {@link SceneAwareness} needs to know about the player and world, behind a pure-Java
 * interface so scene detection can be exercised headlessly without a Minecraft client.
 *
 * <p>The real implementation is {@link MinecraftSceneSensor}; tests supply a scripted fake.</p>
 */
interface SceneSensor {

    boolean isPassenger();

    /** In water, lava or underwater (any liquid). */
    boolean isInLiquid();

    boolean isFallFlying();

    /** A flyable elytra sits in the chest slot (regardless of who put it there). */
    boolean wearsElytra();

    boolean canSeeSky();

    boolean onGround();

    double x();

    double y();

    double z();

    double motionX();

    double motionZ();

    /**
     * Number of free blocks directly above the player's own box before the first block collision,
     * capped at {@code limit} (returns {@code limit} when nothing collides within that reach).
     */
    int freeBlocksAbove(int limit);

    /**
     * True when any block collision intersects the probe column at world (x, z) between world
     * heights {@code minY} and {@code maxY}.
     */
    boolean solidAt(double x, double z, double minY, double maxY);
}
