package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.WorldServer;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.provider.BiomeProvider;
import net.minecraft.world.biome.provider.BiomeProviderType;
import net.minecraft.world.biome.provider.SingleBiomeProviderSettings;
import net.minecraft.world.dimension.Dimension;
import net.minecraft.world.dimension.DimensionType;
import net.minecraft.world.gen.ChunkGeneratorType;
import net.minecraft.world.gen.FlatGenSettings;
import net.minecraft.world.gen.IChunkGenerator;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.ModDimension;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.function.Function;

/**
 * 拍照用虚空维度：无天空、无地形、无云。
 *
 * <p>1.13.2 没有数据包维度，走 Forge 的 ModDimension + DimensionManager：
 * 先注册 ModDimension（MOD 总线 RegistryEvent.Register），再在 common setup 里
 * 用 DimensionManager.registerDimension 生成 DimensionType 并常驻加载。
 * Dimension 使用全空气超平坦生成器，关闭天空光与天气。
 */
public final class VoidDimension {
    public static final ResourceLocation NAME = new ResourceLocation("meowarchive", "meow_world");
    public static final ModDimension MOD_DIMENSION = new ModDimensionVoid();
    /** 全空气超平坦预设，避免虚空维度里出现任何地形。 */
    private static final String EMPTY_FLAT = "3;minecraft:air";

    private static DimensionType type;

    static {
        MOD_DIMENSION.setRegistryName(NAME);
    }

    private VoidDimension() {
    }

    public static synchronized void register() {
        if (type != null) {
            return;
        }
        type = DimensionManager.registerDimension(NAME, MOD_DIMENSION, null);
        DimensionManager.keepLoaded(type, true);
    }

    public static boolean isReady() {
        return type != null;
    }

    public static DimensionType type() {
        return type;
    }

    /** 取得（必要时创建）虚空维度世界；必须在服务端线程调用。 */
    public static WorldServer world(MinecraftServer server) {
        if (server == null || type == null) {
            return null;
        }
        return DimensionManager.getWorld(server, type, true, true);
    }

    /** 自定义维度：全空气、无天空光、无天气。 */
    public static final class DimensionVoid extends Dimension {
        private final DimensionType type;

        public DimensionVoid(DimensionType type) {
            this.type = type;
        }

        @Override
        protected void init() {
            this.hasSkyLight = false;
            this.doesWaterVaporize = false;
            this.nether = false;
            setSkyRenderer(null);
            setCloudRenderer(null);
            setWeatherRenderer(null);
        }

        /**
         * 等价于数据包维度的 ambient_light=1.0：没有天空光/方块光源时，
         * 实体亮度仍为满值，否则渲染出来会是一片黑。
         */
        @Override
        protected void generateLightBrightnessTable() {
            for (int i = 0; i < this.lightBrightnessTable.length; i++) {
                this.lightBrightnessTable[i] = 1.0F;
            }
        }

        @Override
        public IChunkGenerator<?> createChunkGenerator() {
            FlatGenSettings settings = FlatGenSettings.createFlatGeneratorFromString(EMPTY_FLAT);
            SingleBiomeProviderSettings biomeSettings = BiomeProviderType.FIXED.createSettings();
            Biome biome = ForgeRegistries.BIOMES.getValue(new ResourceLocation("minecraft", "plains"));
            if (biome != null) {
                biomeSettings.setBiome(biome);
            }
            BiomeProvider provider = BiomeProviderType.FIXED.create(biomeSettings);
            return ChunkGeneratorType.FLAT.create(world, provider, settings);
        }

        @Override
        public BlockPos findSpawn(ChunkPos chunkPos, boolean checkValid) {
            return new BlockPos(chunkPos.getXStart(), 129, chunkPos.getZStart());
        }

        @Override
        public BlockPos findSpawn(int x, int z, boolean checkValid) {
            return new BlockPos(x, 129, z);
        }

        @Override
        public float calculateCelestialAngle(long worldTime, float partialTicks) {
            return 0.0F;
        }

        @Override
        public boolean isSurfaceWorld() {
            return false;
        }

        @Override
        public Vec3d getFogColor(float celestialAngle, float partialTicks) {
            return new Vec3d(0.0D, 0.0D, 0.0D);
        }

        @Override
        public boolean canRespawnHere() {
            return false;
        }

        @Override
        public boolean doesXZShowFog(int x, int z) {
            return false;
        }

        @Override
        public DimensionType getType() {
            return type;
        }
    }

    public static final class ModDimensionVoid extends ModDimension {
        @Override
        public Function<DimensionType, ? extends Dimension> getFactory() {
            return DimensionVoid::new;
        }
    }
}
