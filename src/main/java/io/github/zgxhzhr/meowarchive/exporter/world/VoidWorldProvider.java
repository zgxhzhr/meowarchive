package io.github.zgxhzhr.meowarchive.exporter.world;

import net.minecraft.entity.Entity;
import net.minecraft.util.Vec3;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManagerHell;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;

/**
 * 无天空、无地形、无云、无天气、无刷怪的虚空维度。
 * 实体在空区块里由固定机位拍摄，背景是清屏后的透明黑。
 */
public final class VoidWorldProvider extends WorldProvider {

    public VoidWorldProvider() {
        hasNoSky = true;
    }

    @Override
    protected void registerWorldChunkManager() {
        // 固定单一生物群系，避免任何噪声/群系生成
        worldChunkMgr = new WorldChunkManagerHell(BiomeGenBase.plains, 0.0F);
    }

    @Override
    public IChunkProvider createChunkGenerator() {
        return new VoidChunkProvider(worldObj);
    }

    @Override
    public String getDimensionName() {
        return "Meow Void";
    }

    @Override
    public String getInternalNameSuffix() {
        return "meow_void";
    }

    @Override
    public boolean canRespawnHere() {
        return false;
    }

    @Override
    public boolean isSurfaceWorld() {
        return false;
    }

    /** 无云：renderClouds 里依赖 isSurfaceWorld，这里再兜底。 */
    @Override
    public float getCloudHeight() {
        return -1.0F;
    }

    @Override
    public boolean canDoRainSnowIce(Chunk chunk) {
        return false;
    }

    @Override
    public boolean canDoLightning(Chunk chunk) {
        return false;
    }

    @Override
    public void updateWeather() {
    }

    @Override
    public void calculateInitialWeather() {
    }

    @Override
    public void setAllowedSpawnTypes(boolean allowHostile, boolean allowPeaceful) {
        // 虚空维度不允许自然刷怪
    }

    @Override
    public Vec3 getFogColor(float celestialAngle, float partialTicks) {
        return new Vec3(0.0D, 0.0D, 0.0D);
    }

    @Override
    public Vec3 getSkyColor(Entity cameraEntity, float partialTicks) {
        return new Vec3(0.0D, 0.0D, 0.0D);
    }
}
