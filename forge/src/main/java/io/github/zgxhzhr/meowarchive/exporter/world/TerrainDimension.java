package io.github.zgxhzhr.meowarchive.exporter.world;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.biome.provider.OverworldBiomeProvider;
import net.minecraft.world.biome.provider.OverworldBiomeProviderSettings;
import net.minecraft.world.dimension.Dimension;
import net.minecraft.world.dimension.DimensionType;
import net.minecraft.world.gen.ChunkGenerator;
import net.minecraft.world.gen.OverworldChunkGenerator;
import net.minecraft.world.gen.OverworldGenSettings;
import net.minecraft.world.server.ServerWorld;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.ModDimension;
import net.minecraftforge.event.world.RegisterDimensionsEvent;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.function.BiFunction;

/**
 * 群系地形采样维度：固定用默认主世界生成器，不受存档本身（超平坦、单一群系等）影响。
 *
 * <p>群系导出需要按群系真实生成一块地形切片，如果直接扫玩家存档的主世界，
 * 超平坦世界只有一种群系，其它群系全都找不到样本；这里单独开一个维度，
 * 沿用存档种子与默认主世界群系源、生成器，用来扫描群系位置和生成切片。
 */
public final class TerrainDimension {
    public static final ResourceLocation ID =
            new ResourceLocation("meowarchive", "meow_terrain");

    private static volatile DimensionType type;

    private TerrainDimension() {
    }

    public static ModDimension create() {
        return ModDimension.withFactory(
                (BiFunction<World, DimensionType, ? extends Dimension>) TerrainDimensionImpl::new);
    }

    static void bind(DimensionType dimensionType) {
        type = dimensionType;
    }

    public static DimensionType type() {
        return type;
    }

    /** 服务端的地形采样维度；未注册或服务端未就绪时返回 null。 */
    public static ServerWorld level(MinecraftServer server) {
        DimensionType t = type;
        if (t == null || server == null) {
            return null;
        }
        World world = DimensionManager.getWorld(server, t, true, true);
        return world instanceof ServerWorld ? (ServerWorld) world : null;
    }

    /** 服务端启动（以及客户端同步）时把维度接入 DimensionManager。 */
    public static void onRegisterDimensions(RegisterDimensionsEvent event) {
        ModDimension dimension = ForgeRegistries.MOD_DIMENSIONS.getValue(ID);
        if (dimension != null) {
            bind(DimensionManager.registerOrGetDimension(ID, dimension, null, true));
        }
    }

    private static final class TerrainDimensionImpl extends Dimension {
        TerrainDimensionImpl(World world, DimensionType dimensionType) {
            super(world, dimensionType);
        }

        @Override
        public boolean isFoggyAt(int x, int z) {
            return false;
        }

        @Override
        public BlockPos getSpawnPosInChunk(ChunkPos chunkPos, boolean checkValid) {
            return new BlockPos(chunkPos.x * 16 + 8, 64, chunkPos.z * 16 + 8);
        }

        @Override
        public BlockPos getValidSpawnPosition(int x, int z, boolean checkValid) {
            return new BlockPos(x, 64, z);
        }

        @Override
        public float getTimeOfDay(long dayTime, float partialTicks) {
            return 0.5F;
        }

        @Override
        public boolean isNaturalDimension() {
            return true;
        }

        @Override
        public Vec3d getFogColor(float celestialAngle, float partialTicks) {
            return new Vec3d(0.75D, 0.85D, 1.0D);
        }

        @Override
        public boolean mayRespawn() {
            return false;
        }

        @Override
        public ChunkGenerator<?> createRandomLevelGenerator() {
            // 固定按默认主世界生成，忽略存档里超平坦/单一群系之类的设置；
            // 存档类型只影响平原判定，不影响默认群系分层。
            WorldInfo info = getWorld().getLevelData();
            OverworldGenSettings settings = new OverworldGenSettings();
            OverworldBiomeProviderSettings providerSettings = new OverworldBiomeProviderSettings();
            providerSettings.setLevelData(info);
            providerSettings.setGeneratorSettings(settings);
            OverworldBiomeProvider provider = new OverworldBiomeProvider(providerSettings);
            return new OverworldChunkGenerator(getWorld(), provider, settings);
        }
    }
}
