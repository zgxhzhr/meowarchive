package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.OverworldBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.StructureFeatureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.StructureFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class StructureTerrainTest {
    private static final ResourceLocation ID = new ResourceLocation("test", "cave");
    private static RegistryAccess access;

    @BeforeAll
    static void bootstrap() {
        TemplateSnapshotTest.bootstrap();
        access = RegistryAccess.builtin();
    }

    @SuppressWarnings("unchecked")
    private static ConfiguredStructureFeature<NoneFeatureConfiguration, StructureFeature<NoneFeatureConfiguration>>
    fortress() {
        return new ConfiguredStructureFeature<NoneFeatureConfiguration, StructureFeature<NoneFeatureConfiguration>>(
                StructureFeature.NETHER_BRIDGE, NoneFeatureConfiguration.INSTANCE);
    }

    @Test
    @SuppressWarnings("unchecked")
    void vanillaFortressUsesItsOwnBiomeAndSourceChunk() {
        NoiseGeneratorSettings settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .get(NoiseGeneratorSettings.NETHER);
        Registry<Biome> biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        Biome wastes = biomes.get(Biomes.NETHER_WASTES);
        FixedBiomeSource source = new FixedBiomeSource(wastes);
        final NoiseGeneratorSettings netherSettings = settings;
        NoiseBasedChunkGenerator noise = new NoiseBasedChunkGenerator(source, 9876L, () -> netherSettings);
        ConfiguredStructureFeature<NoneFeatureConfiguration, StructureFeature<NoneFeatureConfiguration>> fortress =
                fortress();
        // 离线注册表没有经过服务端群系绑定；这里只靠群系自身的生成设置判定可用群系。
        StructureGeneration.Environment environment = new StructureGeneration.Environment(access, null,
                Level.NETHER.location(), 9876L, null, () -> netherSettings, null);
        ChunkPos center = new ChunkPos(-17, 22);
        StructureGeneration result = StructureGeneration.findIn(environment, fortress, noise, center);
        assertNotNull(result);
        assertSame(noise, result.generator());
        assertEquals(9876L, result.seed());
        assertFalse(result.fixedBiome());
        StructureFeatureConfiguration config = noise.getSettings().getConfig(StructureFeature.NETHER_BRIDGE);
        assertNotNull(config);
        // 1.16.5 的 generate 只接受按间距算出的候选区块；验证实际展开的区块就是它自己的候选区块。
        ChunkPos actual = new ChunkPos(result.start().getChunkX(), result.start().getChunkZ());
        ChunkPos potential = StructureFeature.NETHER_BRIDGE.getPotentialFeatureChunk(config, 9876L,
                new WorldgenRandom(), actual.x, actual.z);
        assertEquals(potential, actual);
        assertTrue(result.start().getPieces().size() > 1);
        final NoiseGeneratorSettings plainsSettings = settings;
        NoiseBasedChunkGenerator unrelated = new NoiseBasedChunkGenerator(
                new FixedBiomeSource(biomes.get(Biomes.PLAINS)), 9876L, () -> plainsSettings);
        assertNull(StructureGeneration.findIn(environment, fortress, unrelated, center));
    }

    @Test
    void tintViewSamplesByAbsolutePositionWithoutWorld() {
        NoiseGeneratorSettings settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .get(NoiseGeneratorSettings.OVERWORLD);
        Biome biome = access.registryOrThrow(Registry.BIOME_REGISTRY).get(Biomes.PLAINS);
        OverworldBiomeSource source = new OverworldBiomeSource(1234L, false, false,
                access.registryOrThrow(Registry.BIOME_REGISTRY));
        final NoiseGeneratorSettings overworldSettings = settings;
        NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, 1234L,
                () -> overworldSettings);
        StructureGeneration context = new StructureGeneration(null, generator, fortress(), ID, 1234L, true,
                source, null, null);
        StructureData snapshot = new StructureData(ID, 1, 1, 1);
        snapshot.tintBiomes = context.biomes();
        snapshot.tintOrigin = new BlockPos(-6, 70, 321);
        snapshot.states.add(Blocks.WATER.defaultBlockState());
        snapshot.cells[0] = 0;
        StructureTintView view = new StructureTintView(snapshot);
        assertEquals(123, view.getBlockTint(snapshot.tintOrigin, (b, x, z) ->
                x == -6 && z == 321 ? 123 : 0));
        assertFalse(view.getFluidState(snapshot.tintOrigin).isEmpty());
        assertTrue(view.getBlockState(snapshot.tintOrigin.above()).isAir());
        // 1.16.5 的地表规则需要 WorldGenRegion 载体；没有原维度 ServerLevel 时不得伪造地形。
        assertNull(StructureTerrain.generate(access, context, new BoundingBox(0, 40, 0, 15, 90, 15)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void placementRulesAndCustomGeneratorsCanLocateStarts() {
        final NoiseGeneratorSettings settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .get(NoiseGeneratorSettings.NETHER);
        final Registry<Biome> biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        FixedBiomeSource source = new FixedBiomeSource(biomes.get(Biomes.NETHER_WASTES));
        final ConfiguredStructureFeature<NoneFeatureConfiguration, StructureFeature<NoneFeatureConfiguration>>
                fortress = fortress();
        StructureGeneration.Environment environment = new StructureGeneration.Environment(access, null,
                Level.NETHER.location(), 9876L, null, () -> settings, null);
        ChunkPos center = new ChunkPos(-17, 22);
        NoiseBasedChunkGenerator noise = new NoiseBasedChunkGenerator(source, 9876L, () -> settings);
        final StructureGeneration result = StructureGeneration.findIn(environment, fortress, noise, center);
        assertNotNull(result);
        final StructureFeatureConfiguration config = noise.getSettings().getConfig(StructureFeature.NETHER_BRIDGE);
        assertNotNull(config);
        final ChunkPos far = StructureFeature.NETHER_BRIDGE.getPotentialFeatureChunk(config, 9876L,
                new WorldgenRandom(), 100, 100);
        // 目标区块选为放置规则候选，避免离线群系表缺少结构绑定导致预筛跳过。
        final ChunkPos target = StructureFeature.NETHER_BRIDGE.getPotentialFeatureChunk(config, 9876L,
                new WorldgenRandom(), center.x, center.z);
        DebugLevelSource rare = new DebugLevelSource(biomes) {
            @Override
            public void createStructures(RegistryAccess registries, StructureFeatureManager manager,
                                         ChunkAccess chunk, StructureManager templates, long seed) {
                if (far.equals(chunk.getPos())) {
                    ((ProtoChunk) chunk).setStartForFeature(fortress.feature,
                            new StructureStart<NoneFeatureConfiguration>(fortress.feature, far.x, far.z,
                                    new BoundingBox(0, 0, 0, 0, 0, 0), 0, 9876L) {
                                @Override
                                public void generatePieces(RegistryAccess registries, ChunkGenerator generator,
                                                           StructureManager manager, int chunkX, int chunkZ,
                                                           Biome biome, NoneFeatureConfiguration configuration) {
                                }

                                {
                                    pieces.addAll(result.start().getPieces());
                                }
                            });
                }
            }
        };
        StructureGeneration locatedFar = StructureGeneration.findPlacement(environment, fortress, rare, center);
        assertNotNull(locatedFar);
        assertEquals(far, new ChunkPos(locatedFar.start().getChunkX(), locatedFar.start().getChunkZ()));
        // 自定义生成器可完全接管起点判定，不依赖放置规则。
        DebugLevelSource custom = new DebugLevelSource(biomes) {
            @Override
            public void createStructures(RegistryAccess registries, StructureFeatureManager manager,
                                         ChunkAccess chunk, StructureManager templates, long seed) {
                if (target.equals(chunk.getPos())) {
                    ((ProtoChunk) chunk).setStartForFeature(fortress.feature,
                            new StructureStart<NoneFeatureConfiguration>(fortress.feature, target.x, target.z,
                                    new BoundingBox(0, 0, 0, 0, 0, 0), 0, 9876L) {
                                @Override
                                public void generatePieces(RegistryAccess registries, ChunkGenerator generator,
                                                           StructureManager manager, int chunkX, int chunkZ,
                                                           Biome biome, NoneFeatureConfiguration configuration) {
                                }

                                {
                                    pieces.addAll(result.start().getPieces());
                                }
                            });
                }
            }
        };
        assertTrue(StructureTerrain.usesRegion(custom));
        StructureGeneration customResult = StructureGeneration.findPlacement(environment, fortress, custom, center);
        assertNotNull(customResult);
        assertEquals(target, new ChunkPos(customResult.start().getChunkX(), customResult.start().getChunkZ()));
    }

    @Test
    void surfaceOnlyChangesKeepCavitiesAndHillsButIgnoreSoilReplacements() {
        StructureData data = new StructureData(ID, 5, 3, 5);
        StructureTerrain terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 4, 2, 4));
        BlockState stone = Blocks.STONE.defaultBlockState();
        data.states.add(stone);
        int hole = data.index(2, 0, 2);
        for (int i = 0; i < 25; i++) {
            BlockState state = i == hole ? Blocks.CAVE_AIR.defaultBlockState() : stone;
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
        BlockState fill = Blocks.STONE.defaultBlockState();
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
    void generatedBarsUseFinalNeighboursAndPreserveWater() {
        net.minecraft.tags.StaticTags.resetAllToEmpty();
        StructureData data = new StructureData(ID, 3, 1, 3);
        net.minecraft.world.level.block.IronBarsBlock bars =
                (net.minecraft.world.level.block.IronBarsBlock) Blocks.IRON_BARS;
        BlockState original = bars.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true)
                .setValue(net.minecraft.world.level.block.PipeBlock.NORTH, true);
        data.states.add(original);
        data.states.add(Blocks.STONE.defaultBlockState());
        data.cells[data.index(0, 0, 1)] = 0;
        data.cells[data.index(2, 0, 1)] = 1;
        BlockState result = StructureCapture.connectBars(new StructureTintView(data), new BlockPos(1, 0, 1),
                original, bars);
        assertTrue(result.getValue(net.minecraft.world.level.block.PipeBlock.WEST));
        assertTrue(result.getValue(net.minecraft.world.level.block.PipeBlock.EAST));
        assertFalse(result.getValue(net.minecraft.world.level.block.PipeBlock.NORTH));
        assertFalse(result.getValue(net.minecraft.world.level.block.PipeBlock.SOUTH));
        assertTrue(result.getValue(
                net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED));
    }

    @Test
    void keepsCarvedSurfaceAndPlacedBlocksWithoutBackgroundOrWrapping() {
        StructureTerrain terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 4, 4, 4));
        StructureData data = new StructureData(ID, 5, 5, 5);
        BlockState stone = Blocks.STONE.defaultBlockState();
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
        assertEquals(-1, data.cells[hole - 1]);
        assertEquals(0, data.cells[hole + 1]);
        assertEquals(0, data.cells[1]);
        assertEquals(1, data.cells[0]);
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
        base.add("qAlpha", new com.google.gson.JsonParser().parse(q.toString()));
        states.add(base);
        BlockColors colors = new BlockColors();
        colors.register((state, level, pos, slot) -> {
            if (slot == 3) {
                return -1;
            }
            assertEquals(2, slot);
            return pos.getY() == 0 ? 0xff0000 : 0x00ff00;
        }, Blocks.STONE);
        StructureTints tint = new StructureTints(Blocks.STONE.defaultBlockState(), 0, states, colors::getColor);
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
        assertEquals(0.5f, q.get(20).getAsFloat());
        assertEquals(0x3f / 255f, alpha.get(43).getAsFloat(), 0.0001f);
        assertEquals(0xe4 / 255f, alpha.get(45).getAsFloat(), 0.0001f);
        assertEquals(1f, states.get(1).getAsJsonObject().getAsJsonArray("qAlpha").get(21).getAsFloat());
    }

    @Test
    void cropKeepsAbsoluteTintPosition() {
        StructureData snapshot = new StructureData(ID, 9, 6, 7);
        snapshot.tintOrigin = new BlockPos(100, -40, -90);
        snapshot.generation = new JsonObject();
        snapshot.generation.addProperty("dimension", "test:cave");
        Biome plains = access.registryOrThrow(Registry.BIOME_REGISTRY).get(Biomes.PLAINS);
        snapshot.tintBiomes = new net.minecraft.world.level.biome.BiomeManager(new FixedBiomeSource(plains), 0L,
                (zoomSeed, x, y, z, source) -> source.getNoiseBiome(x, y, z));
        snapshot.states.add(Blocks.STONE.defaultBlockState());
        snapshot.cells[snapshot.index(3, 5, 2)] = 0;
        snapshot.nonAirCount = 1;
        StructureData compact = StructureVolume.compact(snapshot);
        assertEquals(new BlockPos(103, -35, -88), compact.tintOrigin);
        assertSame(snapshot.tintBiomes, compact.tintBiomes);
        assertSame(snapshot.generation, compact.generation);
        assertEquals("test:cave", compact.generation.get("dimension").getAsString());
        assertTrue(new StructureTintView(compact).getBlockState(compact.tintOrigin).is(Blocks.STONE));
        StructureData captureCompact = StructureCapture.compact(snapshot);
        assertEquals(new BlockPos(103, -35, -88), captureCompact.tintOrigin);
        assertSame(snapshot.tintBiomes, captureCompact.tintBiomes);
        assertSame(snapshot.generation, captureCompact.generation);
        assertTrue(new StructureTintView(captureCompact).getBlockState(captureCompact.tintOrigin).is(Blocks.STONE));
    }

    @Test
    void tintFailureAndColorCapKeepExistingColors() {
        JsonArray states = new JsonArray();
        JsonObject base = new JsonObject();
        base.addProperty("id", "test:block");
        JsonArray q = new JsonArray();
        for (int i = 0; i < 23; i++) {
            q.add(0);
        }
        base.add("q", q);
        base.add("qAlpha", new com.google.gson.JsonParser().parse(q.toString()));
        states.add(base);
        // 提供器异常：保留已有颜色，不追加状态。
        BlockColors broken = new BlockColors();
        broken.register((state, level, pos, slot) -> {
            throw new IllegalStateException("provider failure");
        }, Blocks.STONE);
        StructureTints failing = new StructureTints(Blocks.STONE.defaultBlockState(), 0, states, broken::getColor);
        failing.add(2, false, 20, 1f, 0xffffff);
        assertEquals(0, failing.at(null, BlockPos.ZERO));
        assertEquals(1, states.size());
        // 每个原状态最多 512 组颜色；超过后沿用已有状态索引，不再复制模型。
        BlockColors many = new BlockColors();
        many.register((state, level, pos, slot) -> 0x100000 + pos.getX(), Blocks.STONE);
        JsonArray capped = new JsonArray();
        capped.add(new com.google.gson.JsonParser().parse(base.toString()));
        StructureTints limited = new StructureTints(Blocks.STONE.defaultBlockState(), 0, capped, many::getColor);
        limited.add(2, false, 20, 1f, 0xffffff);
        for (int x = 0; x < 520; x++) {
            limited.at(null, new BlockPos(x, 0, 0));
        }
        assertEquals(512, capped.size());
        assertEquals(0, limited.at(null, new BlockPos(520, 0, 0)));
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
