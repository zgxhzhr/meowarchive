package io.github.zgxhzhr.meowarchive.exporter.world;

import net.minecraft.entity.Entity;
import net.minecraft.world.Teleporter;
import net.minecraft.world.WorldServer;

/**
 * 什么都不做的传送器：默认 Teleporter 会在目标维度里搜 128 格找传送门，
 * 在空维度里会生成大量空区块并补造黑曜石传送门。位置由调用方随后用
 * setPlayerLocation 精确设置。
 */
public final class VoidTeleporter extends Teleporter {

    public VoidTeleporter(WorldServer world) {
        super(world);
    }

    @Override
    public void placeInPortal(Entity entity, double x, double y, double z, float rotationYaw) {
        entity.motionX = 0.0D;
        entity.motionY = 0.0D;
        entity.motionZ = 0.0D;
    }

    @Override
    public boolean placeInExistingPortal(Entity entity, double x, double y, double z, float rotationYaw) {
        return true;
    }

    @Override
    public boolean makePortal(Entity entity) {
        return true;
    }
}
