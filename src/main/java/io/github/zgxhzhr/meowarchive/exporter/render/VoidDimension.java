package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraft.init.Biomes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.DimensionType;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import net.minecraft.world.biome.BiomeProviderSingle;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkGeneratorFlat;
import net.minecraft.world.gen.IChunkGenerator;
import net.minecraftforge.common.DimensionManager;

/**
 * 拍照用虚空维度：无天空、无地形、无云。
 *
 * <p>1.12.2 没有数据包维度，走 Forge 的 DimensionManager + 自定义 WorldProvider：
 * 先注册 DimensionType（绑定 WorldProviderVoid），再把空闲维度 id 登记到 DimensionManager。
 * 区块生成器使用全空气的超平坦预设，WorldProvider 关闭天空光与天气。
 */
public final class VoidDimension {
    public static final String NAME = "meow_world";
    /** 全空气超平坦预设，避免虚空维度里出现任何地形。 */
    private static final String EMPTY_FLAT = "3;minecraft:air";

    private static DimensionType type;
    private static int id = -1;

    private VoidDimension() {
    }

    public static synchronized void register() {
        if (type != null) {
            return;
        }
        id = DimensionManager.getNextFreeDimId();
        type = DimensionType.register(NAME, NAME, id, WorldProviderVoid.class, false);
        DimensionManager.registerDimension(id, type);
    }

    public static boolean isReady() {
        return type != null;
    }

    public static int id() {
        return id;
    }

    /** 取得（必要时创建）虚空维度世界；必须在服务端线程调用。 */
    public static WorldServer world(MinecraftServer server) {
        if (server == null || id < 0) {
            return null;
        }
        WorldServer world = server.getWorld(id);
        if (world == null) {
            DimensionManager.initDimension(id);
            world = server.getWorld(id);
        }
        return world;
    }

    /** 自定义世界提供器：固定无天空光、无天气、无地形。 */
    public static final class WorldProviderVoid extends WorldProvider {
        @Override
        protected void init() {
            this.hasSkyLight = false;
            this.biomeProvider = new BiomeProviderSingle(Biomes.VOID);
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
        public IChunkGenerator createChunkGenerator() {
            return new ChunkGeneratorFlat(this.world, this.world.getSeed(), false, EMPTY_FLAT);
        }

        @Override
        public DimensionType getDimensionType() {
            return type;
        }

        @Override
        public boolean isSurfaceWorld() {
            return false;
        }

        @Override
        public boolean canRespawnHere() {
            return false;
        }

        @Override
        public boolean hasSkyLight() {
            return false;
        }

        @Override
        public boolean canDoLightning(Chunk chunk) {
            return false;
        }

        @Override
        public boolean canDoRainSnowIce(Chunk chunk) {
            return false;
        }
    }
}
