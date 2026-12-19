package dev.maceaura;

import dev.macekill.api.EquipmentOverride;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Minecraft-backed {@link SceneSensor}: the only place where scene detection touches the client
 * world. Owned by {@link MaceAura} and rebound every tick (no per-tick allocation).
 */
final class MinecraftSceneSensor implements SceneSensor {

    /** Half width of the probe column; matches the player's 0.6-wide box so one column is enough. */
    private static final double PROBE_HALF_WIDTH = 0.3;

    private LocalPlayer player;
    private ClientLevel level;

    MinecraftSceneSensor bind(LocalPlayer player, ClientLevel level) {
        this.player = player;
        this.level = level;
        return this;
    }

    @Override
    public boolean isPassenger() {
        return player.isPassenger();
    }

    @Override
    public boolean isInLiquid() {
        return player.isInWater() || player.isInLava() || player.isUnderWater();
    }

    @Override
    public boolean isFallFlying() {
        return player.isFallFlying();
    }

    @Override
    public boolean wearsElytra() {
        return EquipmentOverride.chestHasElytra(player);
    }

    @Override
    public boolean canSeeSky() {
        return level.canSeeSky(player.blockPosition());
    }

    @Override
    public boolean onGround() {
        return player.onGround();
    }

    @Override
    public double x() {
        return player.getX();
    }

    @Override
    public double y() {
        return player.getY();
    }

    @Override
    public double z() {
        return player.getZ();
    }

    @Override
    public double motionX() {
        return player.getDeltaMovement().x;
    }

    @Override
    public double motionZ() {
        return player.getDeltaMovement().z;
    }

    @Override
    public int freeBlocksAbove(int limit) {
        AABB box = player.getBoundingBox();
        // One swept query clears the common outdoor case; only an overhang within reach makes us
        // walk the individual block steps.
        if (!collides(box.expandTowards(0.0, limit, 0.0))) {
            return limit;
        }
        for (int i = 1; i <= limit; i++) {
            if (collides(box.move(0.0, i, 0.0))) {
                return i - 1;
            }
        }
        return limit;
    }

    @Override
    public boolean solidAt(double x, double z, double minY, double maxY) {
        return collides(new AABB(x - PROBE_HALF_WIDTH, minY, z - PROBE_HALF_WIDTH,
                x + PROBE_HALF_WIDTH, maxY, z + PROBE_HALF_WIDTH));
    }

    private boolean collides(AABB box) {
        for (VoxelShape shape : level.getBlockCollisions(player, box)) {
            if (!shape.isEmpty()) {
                return true;
            }
        }
        return false;
    }
}
