package io.github.zgxhzhr.meowarchive.exporter.world;

import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biomes;
import net.minecraft.world.biome.provider.SingleBiomeProvider;
import net.minecraft.world.biome.provider.SingleBiomeProviderSettings;
import net.minecraft.world.dimension.Dimension;
import net.minecraft.world.dimension.DimensionType;
import net.minecraft.world.gen.ChunkGenerator;
import net.minecraft.world.gen.FlatChunkGenerator;
import net.minecraft.world.gen.FlatGenerationSettings;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.ModDimension;
import net.minecraftforge.event.world.RegisterDimensionsEvent;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.function.BiFunction;

/**
 * 虚空拍照维度（1.15.2 没有数据包维度，只能走 Forge 的 ModDimension）。
 * 无天空、无地形：空层平坦生成器 + 单一虚空群系，并且 hasSkyLight=false。
 */
public final class VoidDimension {
    public static final ResourceLocation ID =
            new ResourceLocation("meowarchive", "meow_world");

    private static volatile DimensionType type;

    private VoidDimension() {
    }

    public static ModDimension create() {
        return ModDimension.withFactory(
                (BiFunction<World, DimensionType, ? extends Dimension>) VoidDimensionImpl::new);
    }

    static void bind(DimensionType dimensionType) {
        type = dimensionType;
    }

    /** 服务端启动（以及客户端同步）时把维度接入 DimensionManager。 */
    public static void onRegisterDimensions(RegisterDimensionsEvent event) {
        ModDimension dimension = ForgeRegistries.MOD_DIMENSIONS.getValue(ID);
        if (dimension != null) {
            bind(DimensionManager.registerOrGetDimension(ID, dimension, null, false));
        }
    }

    public static DimensionType type() {
        return type;
    }

    /** 服务端的虚空维度；未注册或服务端未就绪时返回 null。 */
    public static World level(net.minecraft.server.MinecraftServer server) {
        DimensionType t = type;
        if (t == null || server == null) {
            return null;
        }
        return DimensionManager.getWorld(server, t, true, true);
    }

    public static boolean isVoidLevel(World level) {
        if (level == null) {
            return false;
        }
        // 客户端维度类型由注册表同步，按 id 查一遍最稳，避免和静态实例不是同一个对象
        DimensionType registered = DimensionType.getByName(ID);
        return registered != null && level.getDimension().getType() == registered;
    }

    private static final class VoidDimensionImpl extends Dimension {
        VoidDimensionImpl(World world, DimensionType dimensionType) {
            super(world, dimensionType, 0.0F);
        }

        @Override
        public ChunkGenerator<?> createRandomLevelGenerator() {
            SingleBiomeProviderSettings providerSettings =
                    new SingleBiomeProviderSettings(getWorld().getLevelData());
            providerSettings.setBiome(Biomes.THE_VOID);
            SingleBiomeProvider provider = new SingleBiomeProvider(providerSettings);

            FlatGenerationSettings settings = new FlatGenerationSettings();
            settings.setBiome(Biomes.THE_VOID);
            settings.getLayersInfo().clear();
            settings.updateLayers();
            return new FlatChunkGenerator(getWorld(), provider, settings);
        }

        @Override
        public BlockPos getSpawnPosInChunk(ChunkPos chunkPos, boolean p_206963_2_) {
            return new BlockPos(chunkPos.x * 16 + 8, 64, chunkPos.z * 16 + 8);
        }

        @Override
        public BlockPos getValidSpawnPosition(int x, int z, boolean p_206964_3_) {
            return new BlockPos(x, 64, z);
        }

        @Override
        public float getTimeOfDay(long dayTime, float partialTicks) {
            return 0.5F;
        }

        @Override
        public boolean isNaturalDimension() {
            return false;
        }

        @Override
        public Vec3d getFogColor(float celestialAngle, float partialTicks) {
            return new Vec3d(0.0D, 0.0D, 0.0D);
        }

        @Override
        public boolean mayRespawn() {
            return false;
        }

        @Override
        public boolean isFoggyAt(int x, int z) {
            return false;
        }
    }
}
