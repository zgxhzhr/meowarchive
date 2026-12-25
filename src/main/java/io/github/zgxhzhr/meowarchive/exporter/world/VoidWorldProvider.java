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

    /**
     * 拍照用虚空维度：所有光照等级都按最亮处理。
     * 1.7.10 实体渲染是按世界的光照亮度表给模型调色的（getBrightness），
     * 不是按天空光；hasNoSky 的默认表在光照 0 时几乎全黑，
     * 所以这里直接把整张表覆写成全亮，等价于后期版本的天空光 15。
     */
    @Override
    protected void generateLightBrightnessTable() {
        for (int i = 0; i <= 15; i++) {
            lightBrightnessTable[i] = 1.0F;
        }
    }

    @Override
    public Vec3 getFogColor(float celestialAngle, float partialTicks) {
        return Vec3.createVectorHelper(0.0D, 0.0D, 0.0D);
    }

    @Override
    public Vec3 getSkyColor(Entity cameraEntity, float partialTicks) {
        return Vec3.createVectorHelper(0.0D, 0.0D, 0.0D);
    }
}
