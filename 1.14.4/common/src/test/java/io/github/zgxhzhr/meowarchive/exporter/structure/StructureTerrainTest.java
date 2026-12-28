package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSourceSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.OverworldGeneratorSettings;
import net.minecraft.world.level.levelgen.OverworldLevelSource;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureFeatureIO;
import net.minecraft.world.level.storage.LevelData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 1.14.4 的六项回归（按本版 API 改写为真实断言）：
 * 原版下界要塞按自身群系与源区块展开、错误群系排除；内存噪声/地表可无世界运行；
 * 洞壁与跨行边界；完整性提示；按位置染色与 q/qAlpha 布局、水色回退、超限/异常回退；
 * 裁剪后 tintOrigin 与坐标。
 */
class StructureTerrainTest {
    private static final ResourceLocation ID = new ResourceLocation("test", "cave");

    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
        StructureFeatureIO.bootstrap();
    }

    private static Biome biome(String path) {
        Biome biome = Registry.BIOME.get(new ResourceLocation("minecraft", path));
        assertNotNull(biome, "缺少原版群系 " + path);
        return biome;
    }

    private static BiomeSource fixed(Biome biome) {
        FixedBiomeSourceSettings settings = new FixedBiomeSourceSettings();
        settings.setBiome(biome);
        return new FixedBiomeSource(settings);
    }

    private static LevelAccessor level(long seed) {
        return (LevelAccessor) Proxy.newProxyInstance(LevelAccessor.class.getClassLoader(),
                new Class<?>[]{LevelAccessor.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getSeed":
                            return seed;
                        case "getSeaLevel":
                            return 63;
                        case "getLevelData":
                            return new LevelData() {
                            };
                        case "isClientSide":
                            return false;
                        case "toString":
                            return "test-level";
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    @Test
    void vanillaFortressUsesItsOwnBiomeAndSourceChunk() {
        StructureFeature<?> fortress = Registry.STRUCTURE_FEATURE.get(new ResourceLocation("minecraft", "fortress"));
        assertNotNull(fortress, "缺少原版下界要塞注册项");
        Biome nether = biome("nether");
        LevelAccessor level = level(9876L);
        ChunkGenerator<?> noise = new OverworldLevelSource(level, fixed(nether), new OverworldGeneratorSettings());
        StructureGeneration.Environment environment = new StructureGeneration.Environment(level, null,
                new ResourceLocation("minecraft", "the_nether"), 9876L);
        ChunkPos center = new ChunkPos(-17, 22);
        StructureGeneration result = StructureGeneration.findIn(environment, fortress, noise, center);
        assertNotNull(result);
        assertSame(noise, result.generator());
        assertEquals(9876L, result.seed());
        assertFalse(result.fixedBiome());
        assertSame(nether, result.biome());
        assertEquals(center.x, result.start().getChunkX());
        assertEquals(center.z, result.start().getChunkZ());
        assertTrue(result.start().getPieces().size() > 1, "下界要塞应展开出多个部件");
        // 错误群系（平原）不能通过结构群系校验。
        ChunkGenerator<?> unrelated = new OverworldLevelSource(level, fixed(biome("plains")),
                new OverworldGeneratorSettings());
        assertNull(StructureGeneration.findIn(environment, fortress, unrelated, center));
    }

    @Test
    void surfaceAndNoiseCanRunWithoutWorldOrStoredChunks() {
        Biome plains = biome("plains");
        LevelAccessor level = level(1234L);
        ChunkGenerator<?> generator = new OverworldLevelSource(level, fixed(plains),
                new OverworldGeneratorSettings());
        StructureGeneration context = new StructureGeneration(null, generator, ID, 1234L, true, level, plains);
        StructureTerrain terrain = StructureTerrain.generate(context, new BoundingBox(0, 40, 0, 15, 90, 15));
        assertNotNull(terrain, "内存噪声/地表应能在无世界、无存档区块下运行");
        assertTrue(terrain.groundCount() > 100);
        boolean surface = false;
        for (int y = 40; y <= 90; y++) {
            if (terrain.groundAt(8, y, 8) != null) {
                surface = true;
                break;
            }
        }
        assertTrue(surface, "平原列应重建出地表方块");
        assertFalse(terrain.changedAt(8, 60, 8), "无结构起点时基础与结构地形应一致");

        // tintBiomes + tintOrigin：按传入坐标/群系取色；流体与越界空气。
        StructureData snapshot = new StructureData(ID, 1, 1, 1);
        snapshot.tintBiomes = context.biomes();
        snapshot.tintOrigin = new BlockPos(-6, 70, 321);
        snapshot.states.add(Blocks.WATER.defaultBlockState());
        snapshot.cells[0] = 0;
        StructureTintView view = new StructureTintView(snapshot);
        assertSame(plains, view.getBiome(snapshot.tintOrigin));
        assertSame(plains, view.getBiome(new BlockPos(100, -50, 200)));
        assertFalse(view.getFluidState(snapshot.tintOrigin).isEmpty());
        assertTrue(view.getBlockState(snapshot.tintOrigin.above()).isAir());
        assertTrue(view.getBlockState(new BlockPos(-7, 70, 321)).isAir());
        assertNull(view.getBlockEntity(snapshot.tintOrigin));
        assertEquals(0, view.getLightColor(snapshot.tintOrigin, 0));
        assertEquals(0, view.getBrightness(LightLayer.BLOCK, snapshot.tintOrigin));
        assertFalse(view.canSeeSky(snapshot.tintOrigin));
        // 真实染色提供器链：BlockColors 注册的提供器经视图的 getBiome 按坐标取草色。
        BlockColors colors = new BlockColors();
        colors.register((state, levelView, pos, slot) -> levelView.getBiome(pos).getGrassColor(pos),
                Blocks.GRASS_BLOCK);
        assertEquals(plains.getGrassColor(snapshot.tintOrigin),
                colors.getColor(Blocks.GRASS_BLOCK.defaultBlockState(), view, snapshot.tintOrigin, 0));
    }

    @Test
    void keepsCarvedSurfaceAndPlacedBlocksWithoutBackgroundOrWrapping() {
        StructureTerrain terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 4, 4, 4));
        StructureData data = new StructureData(ID, 5, 5, 5);
        net.minecraft.world.level.block.state.BlockState stone = Blocks.STONE.defaultBlockState();
        data.states.add(stone);
        data.states.add(Blocks.CHEST.defaultBlockState());
        Arrays.fill(data.cells, 0);
        data.nonAirCount = 124;
        int hole = data.index(0, 2, 2);
        for (int i = 0; i < data.cells.length; i++) {
            terrain.record(i, stone, i == hole ? Blocks.AIR.defaultBlockState() : stone);
        }
        data.cells[hole] = -1;
        data.cells[0] = 1;
        terrain.record(1, Blocks.AIR.defaultBlockState(), stone);
        terrain.retainStructure(data);
        assertEquals(7, data.nonAirCount);
        assertEquals(-1, data.cells[hole - 1], "x 方向边界不能跨行保留上一行末尾");
        assertEquals(0, data.cells[hole + 1]);
        assertEquals(0, data.cells[1]);
        assertEquals(1, data.cells[0]);
    }

    @Test
    void featurePlacementUsesBiomeDecorationStepAndIndex() {
        StructureFeature<?> fortress = Registry.STRUCTURE_FEATURE.get(new ResourceLocation("minecraft", "fortress"));
        assertNotNull(fortress, "缺少原版下界要塞注册项");
        Biome nether = biome("nether");
        LevelAccessor level = level(9876L);
        ChunkGenerator<?> noise = new OverworldLevelSource(level, fixed(nether), new OverworldGeneratorSettings());
        StructureGeneration.Environment environment = new StructureGeneration.Environment(level, null,
                new ResourceLocation("minecraft", "the_nether"), 9876L);
        StructureGeneration result = StructureGeneration.findIn(environment, fortress, noise, new ChunkPos(-17, 22));
        assertNotNull(result);
        int expectedIndex = -1;
        int expectedStep = -1;
        outer:
        for (net.minecraft.world.level.levelgen.GenerationStep.Decoration step
                : net.minecraft.world.level.levelgen.GenerationStep.Decoration.values()) {
            java.util.List<net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?>> features = nether.getFeaturesForStep(step);
            for (int i = 0; i < features.size(); i++) {
                net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?> configured = features.get(i);
                boolean match = configured != null && configured.feature == fortress;
                if (!match && configured != null && configured.config
                        instanceof net.minecraft.world.level.levelgen.feature.DecoratedFeatureConfiguration) {
                    net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?> inner =
                            ((net.minecraft.world.level.levelgen.feature.DecoratedFeatureConfiguration)
                                    configured.config).feature;
                    match = inner != null && inner.feature == fortress;
                }
                if (match) {
                    expectedIndex = i;
                    expectedStep = step.ordinal();
                    break outer;
                }
            }
        }
        assertTrue(expectedIndex >= 0, "下界群系应把要塞注册为装饰特征");
        int[] placement = StructureCapture.featurePlacement(result, fortress);
        assertEquals(expectedIndex, placement[0]);
        assertEquals(expectedStep, placement[1]);
        assertNotEquals(net.minecraft.world.level.levelgen.GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal(),
                placement[1], "下界要塞按下界装饰步展开，放置随机种子不应硬编码成地表装饰步");
    }

    @Test
    void preserveRealSingleBlockButFlagLargeEmptyBounds() {
        assertTrue(StructureCapture.suspicious(new BoundingBox(0, 0, 0, 68, 17, 68), 1));
        assertFalse(StructureCapture.suspicious(new BoundingBox(0, 0, 0, 0, 0, 0), 1));
    }

    @Test
    void positionTintPreservesShadeAndReusesIdenticalColors() {
        JsonArray states = new JsonArray();
        JsonObject base = new JsonObject();
        base.addProperty("id", "test:block");
        JsonArray q = new JsonArray();
        for (int i = 0; i < 23; i++) {
            q.add(0);
        }
        base.add("q", q);
        JsonArray alphaBase = new JsonArray();
        for (int i = 0; i < 23; i++) {
            alphaBase.add(0);
        }
        base.add("qAlpha", alphaBase);
        states.add(base);
        BlockColors colors = new BlockColors();
        colors.register((state, view, pos, slot) -> {
            if (slot == 3) {
                return -1;
            }
            assertEquals(2, slot);
            return pos.getY() == 0 ? 0xff0000 : 0x00ff00;
        }, Blocks.STONE);
        StructureTints tint = new StructureTints(Blocks.STONE.defaultBlockState(), 0, states,
                (state, view, pos, slot) -> colors.getColor(state, view, pos, slot));
        tint.add(2, false, 20, 0.5f, 0xffffff);
        tint.add(2, true, 20, 1f, 0xffffff);
        tint.add(3, true, 43, 1f, 0x3f76e4);
        JsonArray alpha = base.getAsJsonArray("qAlpha");
        for (int i = 0; i < 23; i++) {
            alpha.add(0);
        }
        assertEquals(0, tint.at(null, BlockPos.ZERO));
        assertEquals(1, tint.at(null, BlockPos.ZERO.above()));
        assertEquals(1, tint.at(null, BlockPos.ZERO.above(2)));
        assertEquals(2, states.size());
        // 不透明 q：offset 20，保留面明暗系数 0.5。
        assertEquals(0.5f, q.get(20).getAsFloat());
        assertEquals(0f, q.get(21).getAsFloat());
        // 半透明 qAlpha：offset 43 的灰度水贴图白色回退到 0x3f76e4。
        assertEquals(0x3f / 255f, alpha.get(43).getAsFloat(), 0.0001f);
        assertEquals(0xe4 / 255f, alpha.get(45).getAsFloat(), 0.0001f);
        // 第二种颜色复用一份新状态并保留各槽位。
        assertEquals(1f, states.get(1).getAsJsonObject().getAsJsonArray("qAlpha").get(21).getAsFloat());
    }

    @Test
    void tintLimitAndProviderFailureFallBackToExistingColor() {
        JsonArray states = new JsonArray();
        JsonObject base = new JsonObject();
        base.addProperty("id", "test:random");
        JsonArray q = new JsonArray();
        for (int i = 0; i < 23; i++) {
            q.add(0);
        }
        base.add("q", q);
        states.add(base);
        StructureTints tint = new StructureTints(Blocks.STONE.defaultBlockState(), 0, states,
                (state, view, pos, slot) -> pos.getX() & 0xffffff);
        tint.add(0, false, 20, 1f, 0xffffff);
        for (int x = 0; x < 600; x++) {
            tint.at(null, new BlockPos(x, 0, 0));
        }
        // 每个原状态最多 512 组颜色，超出后沿用原状态。
        assertEquals(512, states.size());
        assertEquals(0, tint.at(null, new BlockPos(999, 0, 0)));

        JsonArray failingStates = new JsonArray();
        JsonObject failingBase = new JsonObject();
        failingBase.addProperty("id", "test:failing");
        failingBase.add("q", new JsonArray());
        failingStates.add(failingBase);
        StructureTints failing = new StructureTints(Blocks.STONE.defaultBlockState(), 0, failingStates,
                (state, view, pos, slot) -> {
                    throw new IllegalStateException("provider down");
                });
        failing.add(0, false, 20, 1f, 0xffffff);
        assertEquals(0, failing.at(null, BlockPos.ZERO));
        assertEquals(1, failingStates.size());
    }

    @Test
    void cropKeepsAbsoluteTintPosition() {
        StructureData snapshot = new StructureData(ID, 9, 6, 7);
        snapshot.tintOrigin = new BlockPos(100, -40, -90);
        snapshot.tintBiomes = fixed(biome("plains"));
        snapshot.generation = new JsonObject();
        snapshot.states.add(Blocks.STONE.defaultBlockState());
        snapshot.cells[snapshot.index(3, 5, 2)] = 0;
        snapshot.nonAirCount = 1;
        StructureData compact = StructureVolume.compact(snapshot);
        assertEquals(new BlockPos(103, -35, -88), compact.tintOrigin);
        assertSame(snapshot.tintBiomes, compact.tintBiomes);
        assertSame(snapshot.generation, compact.generation);
        assertEquals(Blocks.STONE, new StructureTintView(compact).getBlockState(compact.tintOrigin).getBlock());
    }
}
