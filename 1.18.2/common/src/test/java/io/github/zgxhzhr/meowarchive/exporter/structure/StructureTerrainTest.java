package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.ProbabilityFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuriedTreasurePieces;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StructureTerrainTest {
    private static final ResourceLocation ID = new ResourceLocation("test", "cave");

    @BeforeAll
    static void bootstrap() {
        TestRegistries.vanilla();
    }

    @SuppressWarnings("unchecked")
    private static ConfiguredStructureFeature<NoneFeatureConfiguration, StructureFeature<NoneFeatureConfiguration>>
    fortress(Holder<Biome> wastes) {
        // 离线注册表没有经过服务端数据包绑定，显式用 direct 允许群系。
        return new ConfiguredStructureFeature<>(StructureFeature.FORTRESS, NoneFeatureConfiguration.INSTANCE,
                HolderSet.direct(wastes), false, Map.of());
    }

    @Test
    void vanillaFortressUsesItsOwnBiomeAndSourceChunk() {
        RegistryAccess access = TestRegistries.vanilla();
        var settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .getHolder(NoiseGeneratorSettings.NETHER).orElseThrow();
        var biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        var wastes = biomes.getHolder(Biomes.NETHER_WASTES).orElseThrow();
        var source = new FixedBiomeSource(wastes);
        var structureSets = access.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY);
        var noises = access.registryOrThrow(Registry.NOISE_REGISTRY);
        var noise = new NoiseBasedChunkGenerator(structureSets, noises, source, 9876L, settings);
        var fortress = fortress(wastes);
        // 要塞使用代码生成件，无需模板管理器或真实存档。
        var environment = new StructureGeneration.Environment(access, null, Level.NETHER.location(), 9876L, null,
                LevelHeightAccessor.create(0, 256));
        var center = new ChunkPos(-17, 22);
        var result = StructureGeneration.findIn(environment, fortress, noise, center);
        assertNotNull(result);
        assertSame(noise, result.generator());
        assertEquals(9876L, result.seed());
        assertFalse(result.fixedBiome());
        assertEquals(center, result.start().getChunkPos());
        assertTrue(result.start().getPieces().size() > 1);
        var unrelated = new NoiseBasedChunkGenerator(structureSets, noises,
                new FixedBiomeSource(biomes.getHolder(Biomes.PLAINS).orElseThrow()), 9876L, settings);
        assertNull(StructureGeneration.findIn(environment, fortress, unrelated, center));
    }

    @Test
    void placementRulesAndCustomGeneratorsCanLocateStarts() {
        RegistryAccess access = TestRegistries.vanilla();
        var settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .getHolder(NoiseGeneratorSettings.NETHER).orElseThrow();
        var biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        var noises = access.registryOrThrow(Registry.NOISE_REGISTRY);
        var wastes = biomes.getHolder(Biomes.NETHER_WASTES).orElseThrow();
        var plains = biomes.getHolder(Biomes.PLAINS).orElseThrow();
        var source = new FixedBiomeSource(wastes);
        var fortress = fortress(wastes);
        var environment = new StructureGeneration.Environment(access, null, Level.NETHER.location(), 9876L, null,
                LevelHeightAccessor.create(0, 256));
        var center = new ChunkPos(-17, 22);
        var noise = new NoiseBasedChunkGenerator(access.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY), noises,
                source, 9876L, settings);
        var result = StructureGeneration.findIn(environment, fortress, noise, center);
        assertNotNull(result);
        var plainsFortress = new ConfiguredStructureFeature<>(StructureFeature.FORTRESS,
                NoneFeatureConfiguration.INSTANCE, HolderSet.direct(plains), false, Map.of());
        // 结构集放置规则命中的远处起点应使用独立预算被定位，不被近处盲探耗尽。
        var sets = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.levelgen.structure.StructureSet>(
                Registry.STRUCTURE_SET_REGISTRY, com.mojang.serialization.Lifecycle.stable(), null);
        var placement = new net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement(
                7, 2, net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType.LINEAR, 99);
        sets.register(net.minecraft.resources.ResourceKey.create(Registry.STRUCTURE_SET_REGISTRY,
                        new ResourceLocation("test", "fortress")),
                new net.minecraft.world.level.levelgen.structure.StructureSet(Holder.direct(plainsFortress), placement),
                com.mojang.serialization.Lifecycle.stable());
        sets.freeze();
        var far = placement.getPotentialFeatureChunk(9876L, 35, 35);
        var rare = new net.minecraft.world.level.levelgen.DebugLevelSource(sets, biomes) {
            @Override
            public void createStructures(RegistryAccess registries, net.minecraft.world.level.StructureFeatureManager manager,
                                         net.minecraft.world.level.chunk.ChunkAccess chunk,
                                         net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager templates,
                                         long seed) {
                if (far.equals(chunk.getPos())) {
                    chunk.setStartForFeature(plainsFortress, new StructureStart(plainsFortress, far, 0,
                            new PiecesContainer(result.start().getPieces())));
                }
            }
        };
        var locatedFar = StructureGeneration.findPlacement(environment, plainsFortress, rare, center);
        assertNotNull(locatedFar);
        assertEquals(far, locatedFar.start().getChunkPos());
        // 自定义生成器可完全接管起点判定，不依赖放置规则。
        var target = new ChunkPos(center.x + 3, center.z - 1);
        var custom = new net.minecraft.world.level.levelgen.DebugLevelSource(
                access.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY), biomes) {
            @Override
            public void createStructures(RegistryAccess registries, net.minecraft.world.level.StructureFeatureManager manager,
                                         net.minecraft.world.level.chunk.ChunkAccess chunk,
                                         net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager templates,
                                         long seed) {
                if (target.equals(chunk.getPos())) {
                    chunk.setStartForFeature(plainsFortress, new StructureStart(plainsFortress, target, 0,
                            new PiecesContainer(result.start().getPieces())));
                }
            }
        };
        assertTrue(StructureTerrain.usesRegion(custom));
        var customResult = StructureGeneration.findPlacement(environment, plainsFortress, custom, center);
        assertNotNull(customResult);
        assertEquals(target, customResult.start().getChunkPos());
    }

    @Test
    void surfaceAndNoiseCanRunWithoutWorldOrStoredChunks() {
        RegistryAccess access = TestRegistries.vanilla();
        var settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .getHolder(NoiseGeneratorSettings.OVERWORLD).orElseThrow();
        var biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        var biome = biomes.getHolder(Biomes.PLAINS).orElseThrow();
        var structureSets = access.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY);
        var noises = access.registryOrThrow(Registry.NOISE_REGISTRY);
        var generator = new NoiseBasedChunkGenerator(structureSets, noises, new FixedBiomeSource(biome), 1234L,
                settings);
        LevelHeightAccessor height = LevelHeightAccessor.create(-64, 384);
        // 噪声阶段本身只操作内存 ProtoChunk，不需要世界或存档区块。
        ProtoChunk chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, height, biomes, null);
        chunk.fillBiomesFromNoise(generator.getBiomeSource(), generator.climateSampler());
        chunk.setStatus(ChunkStatus.BIOMES);
        generator.fillFromNoise(Runnable::run, Blender.empty(), StructureTerrain.manager(access, null), chunk).join();
        assertFalse(chunk.getBlockState(new BlockPos(0, 0, 0)).isAir());
        assertTrue(chunk.getBlockState(new BlockPos(0, 250, 0)).isAir());
        // 1.18.2 的 buildSurface 必须通过 WorldGenRegion 借用已加载的 ServerLevel 作为群系/种子载体；
        // 离线测试没有世界时 StructureTerrain.generate 返回 null，由调用方回退平台布局。
        ConfiguredStructureFeature<?, ?> feature = new ConfiguredStructureFeature<>(StructureFeature.BURIED_TREASURE,
                new ProbabilityFeatureConfiguration(0.01F), HolderSet.direct(biome), false, Map.of());
        var start = new StructureStart(feature, new ChunkPos(0, 0), 0,
                new PiecesContainer(List.of(new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(5, 50, 5)))));
        var context = new StructureGeneration(start, generator, feature, ID, 1234L, true, null, height);
        // 1.18.2 的管理器有 registryAccess() 入口，必须返回本次生成注册表而不解引用空世界。
        var empty = StructureTerrain.manager(access, null);
        var placed = StructureTerrain.manager(access, start);
        assertSame(access, empty.registryAccess());
        assertTrue(empty.startsForFeature(SectionPos.of(start.getChunkPos(), 0), s -> true).isEmpty());
        assertEquals(List.of(start), placed.startsForFeature(SectionPos.of(start.getChunkPos(), 0),
                s -> s == start.getFeature()));
        assertNull(StructureTerrain.generate(access, context, new BoundingBox(0, 40, 0, 15, 90, 15)));
        // 快照视图按传入坐标/群系取色，不需要世界。
        var snapshot = new StructureData(ID, 1, 1, 1);
        snapshot.tintBiomes = context.biomes();
        snapshot.tintOrigin = new BlockPos(-6, 70, 321);
        snapshot.states.add(Blocks.WATER.defaultBlockState());
        snapshot.cells[0] = 0;
        var view = new StructureTintView(snapshot);
        assertEquals(123, view.getBlockTint(snapshot.tintOrigin, (b, x, z) ->
                b == biome.value() && x == -6 && z == 321 ? 123 : 0));
        assertFalse(view.getFluidState(snapshot.tintOrigin).isEmpty());
        assertTrue(view.getBlockState(snapshot.tintOrigin.above()).isAir());
    }

    @Test
    void surfaceOnlyChangesKeepCavitiesAndHillsButIgnoreSoilReplacements() {
        var data = new StructureData(ID, 5, 3, 5);
        var terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 4, 2, 4));
        var stone = Blocks.STONE.defaultBlockState();
        data.states.add(stone);
        int hole = data.index(2, 0, 2);
        for (int i = 0; i < 25; i++) {
            var state = i == hole ? Blocks.CAVE_AIR.defaultBlockState() : stone;
            terrain.record(i, state, state);
            terrain.recordSurface(i, true);
            if (i != hole) data.cells[i] = 0;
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
        var data = new StructureData(ID, 7, 3, 5);
        var terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 6, 2, 4));
        var fill = Blocks.STONE.defaultBlockState();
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
        var data = new StructureData(ID, 3, 1, 3);
        var bars = (net.minecraft.world.level.block.IronBarsBlock) Blocks.IRON_BARS;
        var original = bars.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true)
                .setValue(net.minecraft.world.level.block.PipeBlock.NORTH, true);
        data.states.add(original);
        data.states.add(Blocks.STONE.defaultBlockState());
        data.cells[data.index(0, 0, 1)] = 0;
        data.cells[data.index(2, 0, 1)] = 1;
        var result = StructureCapture.connectBars(new StructureTintView(data), new BlockPos(1, 0, 1), original, bars);
        assertTrue(result.getValue(net.minecraft.world.level.block.PipeBlock.WEST));
        assertTrue(result.getValue(net.minecraft.world.level.block.PipeBlock.EAST));
        assertFalse(result.getValue(net.minecraft.world.level.block.PipeBlock.NORTH));
        assertFalse(result.getValue(net.minecraft.world.level.block.PipeBlock.SOUTH));
        assertTrue(result.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED));
    }

    @Test
    void keepsCarvedSurfaceAndPlacedBlocksWithoutBackgroundOrWrapping() {
        var terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 4, 4, 4));
        var data = new StructureData(ID, 5, 5, 5);
        var stone = Blocks.STONE.defaultBlockState();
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
        var states = new JsonArray();
        var base = new JsonObject();
        base.addProperty("id", "test:block");
        var q = new JsonArray();
        for (int i = 0; i < 23; i++) q.add(0);
        base.add("q", q);
        base.add("qAlpha", q.deepCopy());
        states.add(base);
        var colors = new BlockColors();
        colors.register((state, level, pos, slot) -> {
            if (slot == 3) return -1;
            assertEquals(2, slot);
            return pos.getY() == 0 ? 0xff0000 : 0x00ff00;
        }, Blocks.STONE);
        var tint = new StructureTints(Blocks.STONE.defaultBlockState(), 0, states, colors::getColor);
        tint.add(2, false, 20, 0.5f, 0xffffff);
        tint.add(2, true, 20, 1f, 0xffffff);
        tint.add(3, true, 43, 1f, 0x3f76e4);
        var alpha = base.getAsJsonArray("qAlpha");
        for (int i = 0; i < 23; i++) alpha.add(0);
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
    void tintCapsExpansionAndFallsBackOnProviderFailure() {
        var states = new JsonArray();
        var base = new JsonObject();
        base.addProperty("id", "test:block");
        var q = new JsonArray();
        for (int i = 0; i < 23; i++) q.add(0);
        base.add("q", q);
        base.add("qAlpha", q.deepCopy());
        states.add(base);
        // 每个原状态最多 512 组颜色：第 513 组回退到原状态索引。
        var capped = new StructureTints(Blocks.STONE.defaultBlockState(), 0, states,
                (state, level, pos, slot) -> pos.getY());
        capped.add(0, false, 20, 1f, 0xffffff);
        for (int y = 0; y < 512; y++) {
            assertEquals(y, capped.at(null, new BlockPos(0, y, 0)));
        }
        // 第 513 组颜色超出每原状态 512 组上限，保留原状态索引与已有颜色。
        assertEquals(0, capped.at(null, new BlockPos(0, 512, 0)));
        assertEquals(512, states.size());
        assertEquals(1, capped.at(null, new BlockPos(0, 1, 0)));

        var failStates = new JsonArray();
        var failBase = new JsonObject();
        failBase.addProperty("id", "test:block");
        var fq = new JsonArray();
        for (int i = 0; i < 23; i++) fq.add(0);
        failBase.add("q", fq);
        failBase.add("qAlpha", fq.deepCopy());
        failStates.add(failBase);
        var failing = new StructureTints(Blocks.STONE.defaultBlockState(), 0, failStates,
                (state, level, pos, slot) -> {
                    if (pos.getY() == 1) throw new IllegalStateException("provider failure");
                    return pos.getY() == 2 ? 0xff0000 : 0x00ff00;
                });
        failing.add(0, false, 20, 1f, 0xffffff);
        assertEquals(0, failing.at(null, new BlockPos(0, 2, 0)));
        assertEquals(1, failing.at(null, new BlockPos(0, 3, 0)));
        assertEquals(0, failing.at(null, new BlockPos(0, 1, 0)));
        assertEquals(0, failing.at(null, new BlockPos(0, 3, 0)));
        assertEquals(2, failStates.size());
    }

    @Test
    void cropKeepsAbsoluteTintPosition() {
        var snapshot = new StructureData(ID, 9, 6, 7);
        snapshot.tintOrigin = new BlockPos(100, -40, -90);
        snapshot.states.add(Blocks.STONE.defaultBlockState());
        snapshot.cells[snapshot.index(3, 5, 2)] = 0;
        snapshot.nonAirCount = 1;
        var compact = StructureVolume.compact(snapshot);
        assertEquals(new BlockPos(103, -35, -88), compact.tintOrigin);
        assertTrue(new StructureTintView(compact).getBlockState(compact.tintOrigin).is(Blocks.STONE));
        var captureCompact = StructureCapture.compact(snapshot);
        assertEquals(new BlockPos(103, -35, -88), captureCompact.tintOrigin);
        assertTrue(new StructureTintView(captureCompact).getBlockState(captureCompact.tintOrigin).is(Blocks.STONE));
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
