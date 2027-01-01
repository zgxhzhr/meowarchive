package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.BiomeColors;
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
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.storage.LevelData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 1.15.2 的六项回归（按本版 API 改写为真实断言）：
 * 原版下界要塞按自身群系与源区块展开、错误群系排除；内存噪声/地表（1.15.2 地表阶段需要真实
 * ServerLevel 载体，离线无世界时不得伪造，见下方断言）；洞壁与跨行边界；完整性提示；按位置
 * 染色与 q/qAlpha 布局、水色回退、超限/异常回退；裁剪后 tintOrigin 与坐标。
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
        FixedBiomeSourceSettings settings = new FixedBiomeSourceSettings(null);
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
    void tintViewSamplesByAbsolutePositionAndTerrainNeedsRealLevel() {
        Biome plains = biome("plains");
        LevelAccessor level = level(1234L);
        ChunkGenerator<?> generator = new OverworldLevelSource(level, fixed(plains),
                new OverworldGeneratorSettings());
        StructureGeneration context = new StructureGeneration(null, generator, ID, 1234L, true, level, plains);
        // 1.15.2 的地表阶段需要真实 ServerLevel 构造 WorldGenRegion；离线代理环境没有世界，
        // 不得伪造地形，应由调用方回退到平台布局。
        assertNull(StructureTerrain.generate(context, new BoundingBox(0, 40, 0, 15, 90, 15)));

        // tintBiomes + tintOrigin：按传入坐标/群系取色；流体与越界空气。
        StructureData snapshot = new StructureData(ID, 1, 1, 1);
        snapshot.tintBiomes = context.biomes();
        snapshot.tintOrigin = new BlockPos(-6, 70, 321);
        snapshot.states.add(Blocks.WATER.defaultBlockState());
        snapshot.cells[0] = 0;
        StructureTintView view = new StructureTintView(snapshot);
        assertEquals(123, view.getBlockTint(snapshot.tintOrigin,
                (biome, x, z) -> biome == plains && x == -6 && z == 321 ? 123 : 0));
        assertFalse(view.getFluidState(snapshot.tintOrigin).isEmpty());
        assertTrue(view.getBlockState(snapshot.tintOrigin.above()).isAir());
        assertTrue(view.getBlockState(new BlockPos(-7, 70, 321)).isAir());
        assertNull(view.getBlockEntity(snapshot.tintOrigin));
        assertEquals(0, view.getBrightness(LightLayer.BLOCK, snapshot.tintOrigin));
        assertEquals(0, view.getRawBrightness(snapshot.tintOrigin, 0));
        assertFalse(view.canSeeSky(snapshot.tintOrigin));
        assertNull(view.getLightEngine());
        // 真实染色提供器链：BlockColors 注册的草色提供器经视图 getBlockTint 按坐标/群系取草色。
        BlockColors colors = new BlockColors();
        colors.register((state, view0, pos, slot) -> view0.getBlockTint(pos, BiomeColors.GRASS_COLOR_RESOLVER),
                Blocks.GRASS_BLOCK);
        assertEquals(plains.getGrassColor(snapshot.tintOrigin.getX(), snapshot.tintOrigin.getZ()),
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
    void surfaceOnlyChangesKeepCavitiesAndHillsButIgnoreSoilReplacements() {
        StructureData data = new StructureData(ID, 5, 3, 5);
        StructureTerrain terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 4, 2, 4));
        net.minecraft.world.level.block.state.BlockState stone = Blocks.STONE.defaultBlockState();
        data.states.add(stone);
        int hole = data.index(2, 0, 2);
        for (int i = 0; i < 25; i++) {
            net.minecraft.world.level.block.state.BlockState state =
                    i == hole ? Blocks.AIR.defaultBlockState() : stone;
            terrain.record(i, state, state);
            terrain.recordSurface(i, true);
            if (i != hole) {
                data.cells[i] = 0;
            }
        }
        int hill = data.index(2, 2, 2);
        terrain.record(hill, stone, stone);
        terrain.recordSurface(hill, false);
        data.cells[hill] = 0;
        data.nonAirCount = 25;
        terrain.excludeBackground();
        terrain.retainStructure(data);
        assertEquals(5, data.nonAirCount);
        assertEquals(0, data.cells[hill]);
        assertEquals(0, data.cells[hole + 1]);
        assertEquals(-1, data.cells[0]);
    }

    @Test
    void spanningSurfaceIsExcludedButPlacementAndStartSpecificChangesSurvive() {
        StructureData data = new StructureData(ID, 7, 3, 5);
        StructureTerrain terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 6, 2, 4));
        net.minecraft.world.level.block.state.BlockState fill = Blocks.STONE.defaultBlockState();
        data.states.add(fill);
        data.states.add(Blocks.OAK_PLANKS.defaultBlockState());
        for (int x = 0; x < 7; x++) {
            int i = data.index(x, 1, 2);
            terrain.record(i, fill, fill);
            terrain.recordSurface(i, false);
            data.cells[i] = 0;
            int j = data.index(x, 1, 4);
            terrain.record(j, Blocks.AIR.defaultBlockState(), fill);
            terrain.recordSurface(j, false);
            data.cells[j] = 0;
        }
        terrain.excludeBackground();
        data.cells[data.index(3, 1, 2)] = 1;
        data.cells[data.index(5, 1, 2)] = -1;
        data.nonAirCount = 13;
        terrain.retainStructure(data);
        assertEquals(8, data.nonAirCount);
        assertEquals(1, data.cells[data.index(3, 1, 2)]);
        assertEquals(-1, data.cells[data.index(4, 1, 2)]);
        assertEquals(0, data.cells[data.index(4, 1, 4)]);
    }

    @Test
    void foundationDropsDetachedStoneButKeepsExplicitSameStateAndIndependentPieces() {
        StructureData data = new StructureData(ID, 5, 6, 3);
        StructureTerrain terrain = new StructureTerrain(new BoundingBox(-18, -4, 9, -14, 1, 11));
        net.minecraft.world.level.block.state.BlockState stone = Blocks.STONE.defaultBlockState();
        data.states.add(stone);
        for (int y : new int[]{0, 3}) {
            for (int x = 0; x < 5; x++) {
                int i = data.index(x, y, 1);
                terrain.record(i, Blocks.AIR.defaultBlockState(), stone);
                data.cells[i] = 0;
            }
        }
        int top = data.index(2, 4, 1);
        terrain.record(top, stone, stone);
        data.cells[top] = 0;
        terrain.recordPlacement(new BlockPos(-16, 0, 10), stone);
        data.cells[data.index(0, 5, 0)] = 0;
        data.nonAirCount = 12;
        terrain.retainStructure(data);
        assertEquals(7, data.nonAirCount);
        assertEquals(0, data.cells[top]);
        assertEquals(-1, data.cells[data.index(2, 0, 1)]);
        assertEquals(0, data.cells[data.index(0, 5, 0)]);
    }

    @Test
    void generatedBarsUseFinalNeighboursAndPreserveWater() {
        StructureData data = new StructureData(ID, 3, 1, 3);
        net.minecraft.world.level.block.IronBarsBlock bars =
                (net.minecraft.world.level.block.IronBarsBlock) Blocks.IRON_BARS;
        net.minecraft.world.level.block.state.BlockState original = bars.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true)
                .setValue(net.minecraft.world.level.block.PipeBlock.NORTH, true);
        data.states.add(original);
        data.states.add(Blocks.STONE.defaultBlockState());
        data.cells[data.index(0, 0, 1)] = 0;
        data.cells[data.index(2, 0, 1)] = 1;
        net.minecraft.world.level.block.state.BlockState result = StructureCapture.connectBars(
                new StructureTintView(data), new BlockPos(1, 0, 1), original, bars);
        assertTrue(result.getValue(net.minecraft.world.level.block.PipeBlock.WEST));
        assertTrue(result.getValue(net.minecraft.world.level.block.PipeBlock.EAST));
        assertFalse(result.getValue(net.minecraft.world.level.block.PipeBlock.NORTH));
        assertFalse(result.getValue(net.minecraft.world.level.block.PipeBlock.SOUTH));
        assertTrue(result.getValue(
                net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED));
    }

    @Test
    void placementFindsChunkAcceptedByStructureRules() {
        StructureFeature<?> fortress = Registry.STRUCTURE_FEATURE.get(new ResourceLocation("minecraft", "fortress"));
        assertNotNull(fortress, "缺少原版下界要塞注册项");
        Biome nether = biome("nether");
        LevelAccessor level = level(9876L);
        ChunkGenerator<?> noise = new OverworldLevelSource(level, fixed(nether), new OverworldGeneratorSettings());
        StructureGeneration.Environment environment = new StructureGeneration.Environment(level, null,
                new ResourceLocation("minecraft", "the_nether"), 9876L);
        StructureGeneration result = StructureGeneration.findPlacement(environment, fortress, noise,
                new ChunkPos(-17, 22));
        assertNotNull(result, "应按放置规则找到真实起点");
        assertTrue(fortress.isFeatureChunk(new net.minecraft.world.level.biome.BiomeManager(
                        noise.getBiomeSource(), 9876L,
                        net.minecraft.world.level.biome.FuzzyOffsetConstantColumnBiomeZoomer.INSTANCE),
                noise, new net.minecraft.world.level.levelgen.WorldgenRandom(),
                result.start().getChunkX(), result.start().getChunkZ(), result.biome()), "起点必须满足本版放置规则");
        assertSame(nether, result.biome());
        assertTrue(result.start().getPieces().size() > 1);
    }

    @Test
    void customGeneratorCreateStructuresRuleIsUsed() {
        final StructureFeature<?> fortress = Registry.STRUCTURE_FEATURE.get(
                new ResourceLocation("minecraft", "fortress"));
        assertNotNull(fortress, "缺少原版下界要塞注册项");
        Biome nether = biome("nether");
        final LevelAccessor level = level(9876L);
        ChunkGenerator<?> base = new OverworldLevelSource(level, fixed(nether), new OverworldGeneratorSettings());
        final ChunkPos target = new ChunkPos(5, -7);
        StructureGeneration reference = StructureGeneration.findIn(
                new StructureGeneration.Environment(level, null,
                        new ResourceLocation("test", "custom"), 9876L),
                fortress, base, target);
        assertNotNull(reference);
        final StructureStart start = reference.start();
        ChunkGenerator<?> custom = new OverworldLevelSource(level, fixed(nether),
                new OverworldGeneratorSettings()) {
            @Override
            public void createStructures(net.minecraft.world.level.biome.BiomeManager biomeManager,
                                         net.minecraft.world.level.chunk.ChunkAccess chunk,
                                         ChunkGenerator<?> generator,
                                         net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager manager) {
                if (chunk.getPos().equals(target)) {
                    chunk.setStartForFeature(fortress.getFeatureName(), start);
                }
            }
        };
        StructureGeneration result = StructureGeneration.findPlacement(
                new StructureGeneration.Environment(level, null,
                        new ResourceLocation("test", "custom"), 9876L),
                fortress, custom, new ChunkPos(0, 0));
        assertNotNull(result, "自定义生成器的 createStructures 起点应被采用");
        assertEquals(target.x, result.start().getChunkX());
        assertEquals(target.z, result.start().getChunkZ());
        assertSame(custom, result.generator());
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
            java.util.List<net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?>> features = nether.getFeaturesForStep(step);
            for (int i = 0; i < features.size(); i++) {
                net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?> configured = features.get(i);
                boolean match = configured != null && configured.feature == fortress;
                if (!match && configured != null && configured.config
                        instanceof net.minecraft.world.level.levelgen.feature.configurations.DecoratedFeatureConfiguration) {
                    net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?> inner =
                            ((net.minecraft.world.level.levelgen.feature.configurations.DecoratedFeatureConfiguration)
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

    @Test void longStructuresNeedAnActualBreakToTriggerAnotherSearch() {
        BoundingBox left = new BoundingBox(0, 0, 0, 277, 240, 279);
        BoundingBox right = new BoundingBox(1111, -14, 80, 1254, 70, 150);
        BoundingBox bridge = new BoundingBox(278, 80, 90, 1110, 84, 100);
        assertEquals(833, StructureGeneration.gap(java.util.Arrays.asList(right, left)));
        assertEquals(0, StructureGeneration.gap(java.util.Arrays.asList(right, bridge, left)));
        assertEquals(220, StructureGeneration.gap(java.util.Arrays.asList(left,
                new BoundingBox(0, 0, -230, 7, 5, -221))));
    }
}
