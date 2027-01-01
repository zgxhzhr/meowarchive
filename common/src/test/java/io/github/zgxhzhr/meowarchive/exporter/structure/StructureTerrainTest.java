package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class StructureTerrainTest {
    @Test void nearbyTerrainKeepsNoiseContextEvenWithoutTerrainAdaptation() {
        checkTerrainSearch(3);
    }

    @Test void biomeSearchCanFindAValidSiteBeyondTheNearRadius() {
        checkTerrainSearch(StructureCapture.MAX_SEARCH_RADIUS + 5);
    }

    private static void checkTerrainSearch(int radius) {
        var access = TestRegistries.vanilla();
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var biome = access.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.STONY_PEAKS);
        var source = new FixedBiomeSource(biome);
        var noise = new NoiseBasedChunkGenerator(source, settings);
        var random = RandomState.createForTesting(access.lookupOrThrow(Registries.NOISE), 73L, settings.value());
        var env = new StructureGeneration.Environment(access, null, Identifier.parse("test:terrain"), 73L,
                LevelHeightAccessor.create(-64, 384));
        var center = new ChunkPos(-15, 10);
        var target = new ChunkPos(center.x() + 1, center.z() - radius);
        var seen = new java.util.HashSet<ChunkPos>();
        var structure = new Structure(new Structure.StructureSettings(HolderSet.direct(biome), java.util.Map.of(), net.minecraft.world.level.levelgen.GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.NONE)) {
            @Override public net.minecraft.world.level.levelgen.structure.StructureType<?> type() {
                return net.minecraft.world.level.levelgen.structure.StructureType.BURIED_TREASURE;
            }
            @Override protected java.util.Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
                assertSame(noise, context.chunkGenerator());
                assertSame(source, context.biomeSource());
                assertSame(random, context.randomState());
                assertEquals(env.seed(), context.seed());
                assertTrue(seen.add(context.chunkPos()));
                if (seen.size() == 1) throw new IllegalArgumentException("bad candidate");
                if (!target.equals(context.chunkPos())) return java.util.Optional.empty();
                if (radius > StructureCapture.MAX_SEARCH_RADIUS) {
                    assertFalse(context.validBiome().test(access.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.DESERT)));
                }
                var pos = new BlockPos(target.getMinBlockX(), 95, target.getMinBlockZ());
                return java.util.Optional.of(new GenerationStub(pos,
                        builder -> builder.addPiece(new BuriedTreasurePieces.BuriedTreasurePiece(pos))));
            }
        };
        var result = StructureGeneration.findNearbyTerrain(env, Holder.direct(structure), noise, random, center);
        assertNotNull(result);
        assertFalse(seen.contains(center));
        assertEquals(TerrainAdjustment.NONE, structure.terrainAdaptation());
        assertEquals(target, result.start().getChunkPos());
        assertEquals("nearby", result.terrainSearch(center));
        assertSame(noise, result.generator());
        assertSame(random, result.random());
        assertEquals(env.dimension(), result.dimension());
        assertFalse(result.fixedBiome());
    }

    @Test void distantSearchKeepsSeedAndSkipsIncompatibleBiomes() {
        var access = TestRegistries.vanilla();
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var biomes = access.lookupOrThrow(Registries.BIOME);
        var peaks = biomes.getOrThrow(Biomes.STONY_PEAKS);
        var desert = biomes.getOrThrow(Biomes.DESERT);
        var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(peaks), settings);
        var env = new StructureGeneration.Environment(access, null, Identifier.parse("test:terrain"), 8L,
                LevelHeightAccessor.create(-64, 384));
        var random = RandomState.createForTesting(access.lookupOrThrow(Registries.NOISE), env.seed(), settings.value());
        var center = new ChunkPos(1024, 1024);
        var attempts = new java.util.ArrayList<ChunkPos>();
        var structure = new Structure(new Structure.StructureSettings(HolderSet.direct(peaks), java.util.Map.of(), net.minecraft.world.level.levelgen.GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.NONE)) {
            @Override public net.minecraft.world.level.levelgen.structure.StructureType<?> type() {
                return net.minecraft.world.level.levelgen.structure.StructureType.BURIED_TREASURE;
            }
            @Override protected java.util.Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
                assertSame(generator, context.chunkGenerator());
                assertSame(random, context.randomState());
                assertEquals(env.seed(), context.seed());
                assertFalse(context.validBiome().test(desert));
                var chunk = context.chunkPos();
                assertTrue(Math.max(Math.abs(chunk.x() - center.x()), Math.abs(chunk.z() - center.z())) > 64);
                attempts.add(chunk);
                if (attempts.size() % 2 != 0) return java.util.Optional.empty();
                var pos = new BlockPos(chunk.getMinBlockX(), 95, chunk.getMinBlockZ());
                return java.util.Optional.of(new GenerationStub(pos,
                        builder -> builder.addPiece(new BuriedTreasurePieces.BuriedTreasurePiece(pos))));
            }
        };
        Holder<Structure> holder = Holder.direct(structure);
        var wrong = new NoiseBasedChunkGenerator(new FixedBiomeSource(desert), settings);
        assertNull(StructureGeneration.findDistantTerrain(env, holder, wrong, random, center));
        assertTrue(attempts.isEmpty());
        var first = StructureGeneration.findDistantTerrain(env, holder, generator, random, center);
        var second = StructureGeneration.findDistantTerrain(env, holder, generator, random, center);
        assertNotNull(first);
        assertNotNull(second);
        assertEquals("distant", first.terrainSearch(center));
        assertEquals(first.start().getChunkPos(), second.start().getChunkPos());
        assertEquals(attempts.subList(0, 2), attempts.subList(2, 4));
        assertNotEquals(attempts.get(0), attempts.get(1));
    }


    private static final Identifier ID = Identifier.parse("test:cave");

    @BeforeAll static void bootstrap() { TemplateSnapshotTest.bootstrap(); }

    @Test void sparseBridgeCanGrowInDeclaredBiomeAbsentFromAuxiliarySource() {
        var access = TestRegistries.vanilla();
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var biomes = access.lookupOrThrow(Registries.BIOME);
        var cave = biomes.getOrThrow(Biomes.LUSH_CAVES);
        var plains = biomes.getOrThrow(Biomes.PLAINS);
        var noise = new NoiseBasedChunkGenerator(new FixedBiomeSource(plains), settings);
        var random = RandomState.createForTesting(access.lookupOrThrow(Registries.NOISE), 73L, settings.value());
        var env = new StructureGeneration.Environment(access, null, ID, 73L, LevelHeightAccessor.create(-64, 384));
        var chunk = new ChunkPos(-4, 3);
        var origin = new BlockPos(chunk.getMiddleBlockX(), -10, chunk.getMiddleBlockZ());
        var bridge = new Structure(new Structure.StructureSettings(HolderSet.direct(cave), java.util.Map.of(),
                net.minecraft.world.level.levelgen.GenerationStep.Decoration.UNDERGROUND_STRUCTURES, TerrainAdjustment.NONE)) {
            @Override public net.minecraft.world.level.levelgen.structure.StructureType<?> type() {
                return net.minecraft.world.level.levelgen.structure.StructureType.BURIED_TREASURE;
            }
            @Override protected java.util.Optional<GenerationStub> findGenerationPoint(GenerationContext ctx) {
                var resolver = ctx.biomeSource().createUncachedResolver(random);
                assertSame(ctx.biomeSource(), ctx.chunkGenerator().getBiomeSource());
                assertSame(random, ctx.randomState());
                assertEquals(env.seed(), ctx.seed());
                assertEquals(chunk, ctx.chunkPos());
                assertFalse(ctx.validBiome().test(plains));
                return java.util.Optional.of(new GenerationStub(origin, builder -> {
                    for (int i = 0; i < 6; i++) {
                        if (!resolver.getNoiseBiome(i * 4, -3, 0).is(Biomes.LUSH_CAVES)) break;
                        builder.addPiece(new BuriedTreasurePieces.BuriedTreasurePiece(origin.east(i * 6)));
                    }
                }));
            }
        };
        var start = new StructureStart(bridge, chunk, 0,
                new PiecesContainer(List.of(new BuriedTreasurePieces.BuriedTreasurePiece(origin))));
        var first = new StructureGeneration(start, noise, random, ID, env.seed(), false);
        var small = new StructureData(ID, 3, 1, 3);
        small.nonAirCount = 5;
        var full = new StructureData(ID, 32, 4, 3);
        full.generation = new JsonObject();
        full.generation.addProperty("possiblyIncomplete", true); // 同样可能触及世界底部
        full.nonAirCount = 90;
        assertSame(full, first.retrySparse(env, small, next -> {
            assertTrue(next.fixedBiome());
            assertEquals(6, next.start().getPieces().size());
            assertSame(full, next.retrySparse(env, full, ignored -> fail("recursive retry")));
            return full;
        }));
        assertEquals("minecraft:lush_caves", full.generation.getAsJsonObject("biomeRetry").get("biome").getAsString());
        full.generation.addProperty("partialPlacement", true);
        assertSame(small, first.retrySparse(env, small, next -> full));
        full.generation.remove("partialPlacement");
        full.nonAirCount = 6;
        assertSame(small, first.retrySparse(env, small, next -> full));
    }

    @Test void vanillaFortressUsesItsOwnBiomeAndSourceChunk() {
        var access = TestRegistries.vanilla();
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.NETHER);
        var biomes = access.lookupOrThrow(Registries.BIOME);
        var wastes = biomes.getOrThrow(Biomes.NETHER_WASTES);
        var source = new FixedBiomeSource(wastes);
        var noise = new NoiseBasedChunkGenerator(source, settings);
        var random = RandomState.createForTesting(access.lookupOrThrow(Registries.NOISE), 9876L, settings.value());
        // 离线注册表没有经过服务端标签绑定，显式提供允许的群系。
        var fortress = new NetherFortressStructure(new Structure.StructureSettings(HolderSet.direct(wastes), java.util.Map.of(),
                net.minecraft.world.level.levelgen.GenerationStep.Decoration.UNDERGROUND_DECORATION, TerrainAdjustment.NONE));
        Holder<Structure> holder = Holder.direct(fortress);
        // 要塞使用代码生成件，无需模板管理器或真实存档。
        var environment = new StructureGeneration.Environment(access, null, Level.NETHER.identifier(), 9876L,
                LevelHeightAccessor.create(0, 256));
        var center = new ChunkPos(-17, 22);
        var result = StructureGeneration.findIn(environment, holder, noise, random, center);
        assertNotNull(result);
        assertSame(noise, result.generator());
        assertSame(random, result.random());
        assertFalse(result.fixedBiome());
        assertEquals(center, result.start().getChunkPos());
        assertTrue(result.start().getPieces().size() > 1);
        var placement = new RandomSpreadStructurePlacement(7, 2, RandomSpreadType.LINEAR, 99);
        var set = new StructureSet(holder, placement);
        var state = ChunkGeneratorStructureState.createForFlat(random, environment.seed(), new ChunkPos(0, 0), source,
                java.util.stream.Stream.of(Holder.direct(set)));
        var located = StructureGeneration.findPlacement(environment, holder, noise, state, center);
        assertNotNull(located);
        var actual = located.start().getChunkPos();
        assertTrue(placement.isStructureChunk(state, actual.x(), actual.z()));
        assertSame(fortress, located.start().getStructure());
        // 自定义生成器可完全接管起点判定。这个区块不符合固定步长，且无需任何额外字段或模组方法。
        var target = new ChunkPos(center.x() + 3, center.z() - 1);
        var custom = new DebugLevelSource(wastes) {
            @Override public CompletableFuture<ChunkAccess> createStructures(HolderGetter.Provider registries,
                                                                             ChunkGeneratorStructureState world, StructureManager manager,
                                                                             ChunkAccess chunk, StructureTemplateManager templates,
                                                                             ResourceKey<Level> dimension) {
                if (target.equals(chunk.getPos())) {
                    chunk.setStartForStructure(fortress, new StructureStart(fortress, target, 0,
                            new PiecesContainer(result.start().getPieces())));
                }
                return CompletableFuture.completedFuture(chunk);
            }
        };
        assertTrue(StructureTerrain.usesRegion(custom));
        var customResult = StructureGeneration.findPlacement(environment, holder, custom, state, center);
        assertNotNull(customResult);
        assertEquals(target, customResult.start().getChunkPos());
        // 首次有效起点有远离主体的部件。下一次仅有一个部件，必须继续等待完整起点。
        var disconnected = new DebugLevelSource(wastes) {
            @Override public CompletableFuture<ChunkAccess> createStructures(HolderGetter.Provider registries,
                                                                             ChunkGeneratorStructureState world, StructureManager manager,
                                                                             ChunkAccess chunk, StructureTemplateManager templates,
                                                                             ResourceKey<Level> dimension) {
                var pos = chunk.getPos();
                if (pos.equals(center)) {
                    chunk.setStartForStructure(fortress, new StructureStart(fortress, pos, 0, new PiecesContainer(List.of(
                            new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(5, 50, 5)),
                            new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(1050, 50, 5))))));
                } else if (pos.equals(new ChunkPos(center.x()-1, center.z()-1))) {
                    chunk.setStartForStructure(fortress, new StructureStart(fortress, pos, 0, new PiecesContainer(List.of(
                            new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(5, 50, 5))))));
                } else {
                    chunk.setStartForStructure(fortress, new StructureStart(fortress, pos, 0,
                            new PiecesContainer(result.start().getPieces())));
                }
                return CompletableFuture.completedFuture(chunk);
            }
        };
        var connected = StructureGeneration.findPlacement(environment, holder, disconnected, state, center);
        assertNotNull(connected);
        assertEquals(new ChunkPos(center.x()-1, center.z()), connected.start().getChunkPos());
        assertEquals(environment.seed(), connected.seed());
        // 近处 4096 次盲探都落空，远处符合结构集放置规则的起点仍应被检查。
        var far = placement.getPotentialStructureChunk(environment.seed(), 35, 35);
        var rare = new DebugLevelSource(wastes) {
            @Override public CompletableFuture<ChunkAccess> createStructures(HolderGetter.Provider registries,
                                                                             ChunkGeneratorStructureState world, StructureManager manager,
                                                                             ChunkAccess chunk, StructureTemplateManager templates,
                                                                             ResourceKey<Level> dimension) {
                if (far.equals(chunk.getPos())) {
                    chunk.setStartForStructure(fortress, new StructureStart(fortress, far, 0,
                            new PiecesContainer(result.start().getPieces())));
                }
                return CompletableFuture.completedFuture(chunk);
            }
        };
        var locatedFar = StructureGeneration.findPlacement(environment, holder, rare, state, center);
        assertNotNull(locatedFar);
        assertEquals(far, locatedFar.start().getChunkPos());
        var unrelated = new NoiseBasedChunkGenerator(new FixedBiomeSource(biomes.getOrThrow(Biomes.PLAINS)), settings);
        assertNull(StructureGeneration.findIn(environment, holder, unrelated, random, center));
    }

    @Test void surfaceOnlyChangesKeepCavitiesAndHillsButIgnoreSoilReplacements() {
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

    @Test void spanningSurfaceIsExcludedButPlacementAndStartSpecificChangesSurvive() {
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

    @Test void foundationDropsDetachedStoneButKeepsExplicitSameStateAndIndependentPieces() {
        var data = new StructureData(ID, 5, 6, 3);
        var terrain = new StructureTerrain(new BoundingBox(-18, -4, 9, -14, 1, 11));
        var stone = Blocks.STONE.defaultBlockState();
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
        terrain.retainStructure(data, TerrainAdjustment.BEARD_BOX);
        assertEquals(7, data.nonAirCount);
        assertEquals(0, data.cells[top]);
        assertEquals(-1, data.cells[data.index(2, 0, 1)]);
        assertEquals(0, data.cells[data.index(0, 5, 0)]);
    }

    @Test void levelGroundRestoresOnlyExistingSurfaceInsideTheRim() {
        var data = new StructureData(ID, 7, 3, 7);
        var terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 6, 2, 6));
        var grass = Blocks.GRASS_BLOCK.defaultBlockState();
        data.states.add(grass);
        for (int x = 0; x < 7; x++) for (int z = 0; z < 7; z++) {
            if (x == 2 && z == 2) continue;
            int i = data.index(x, 1, z);
            boolean rim = Math.max(Math.abs(3 - x), Math.abs(3 - z)) == 2;
            terrain.record(i, rim ? Blocks.AIR.defaultBlockState() : grass, grass);
            data.cells[i] = 0;
            data.nonAirCount++;
        }
        terrain.recordPlacement(new BlockPos(1, 1, 3), grass);
        terrain.retainStructure(data, TerrainAdjustment.BEARD_THIN);
        assertEquals(0, data.cells[data.index(3, 1, 3)]);
        assertEquals(-1, data.cells[data.index(2, 1, 2)]);
        assertEquals(-1, data.cells[data.index(0, 1, 0)]);
    }

    @Test void burialNeedsCompatibleTerrainButOtherAdaptationsStillRun() {
        var access = TestRegistries.vanilla();
        var biomes = access.lookupOrThrow(Registries.BIOME);
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var plains = biomes.getOrThrow(Biomes.PLAINS);
        var swamp = biomes.getOrThrow(Biomes.SWAMP);
        var buried = new NetherFortressStructure(new Structure.StructureSettings(HolderSet.direct(swamp), java.util.Map.of(),
                net.minecraft.world.level.levelgen.GenerationStep.Decoration.UNDERGROUND_STRUCTURES, TerrainAdjustment.BURY));
        var supported = new NetherFortressStructure(new Structure.StructureSettings(HolderSet.direct(swamp), java.util.Map.of(),
                net.minecraft.world.level.levelgen.GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.BEARD_BOX));
        var fallback = new NoiseBasedChunkGenerator(new FixedBiomeSource(plains), settings);
        assertFalse(StructureTerrain.useBurial(buried, fallback));
        assertTrue(StructureTerrain.useBurial(buried, new NoiseBasedChunkGenerator(new FixedBiomeSource(swamp), settings)));
        assertTrue(StructureTerrain.useBurial(supported, fallback));
    }

    @Test void generatedBarsUseFinalNeighboursAndPreserveWater() {
        var data = new StructureData(ID, 3, 1, 3);
        var bars = (net.minecraft.world.level.block.IronBarsBlock) Blocks.IRON_BARS;
        var original = bars.defaultBlockState().setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true)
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

    @Test void misplacedAxisUsesAnotherValidStartWithoutMovingAnyPieces() {
        var access = TestRegistries.vanilla();
        var biome = access.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.NETHER_WASTES);
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.NETHER);
        var random = RandomState.createForTesting(access.lookupOrThrow(Registries.NOISE), 9876L, settings.value());
        var structure = new NetherFortressStructure(new Structure.StructureSettings(HolderSet.direct(biome), Map.of(),
                GenerationStep.Decoration.UNDERGROUND_DECORATION, TerrainAdjustment.NONE));
        Holder<Structure> holder = Holder.direct(structure);
        var environment = new StructureGeneration.Environment(access, null, Level.NETHER.identifier(), 9876L,
                LevelHeightAccessor.create(0, 256));
        var placement = new RandomSpreadStructurePlacement(7, 2, RandomSpreadType.LINEAR, 99);
        var state = ChunkGeneratorStructureState.createForFlat(random, environment.seed(), new ChunkPos(0, 0),
                new FixedBiomeSource(biome), java.util.stream.Stream.of(Holder.direct(new StructureSet(holder, placement))));
        var center = new ChunkPos(992, 1056);
        var target = placement.getPotentialStructureChunk(environment.seed(), 1024, 1024);
        var custom = new DebugLevelSource(biome) {
            @Override public CompletableFuture<ChunkAccess> createStructures(HolderGetter.Provider registries,
                                                                             ChunkGeneratorStructureState world, StructureManager manager,
                                                                             ChunkAccess chunk, StructureTemplateManager templates,
                                                                             ResourceKey<Level> dimension) {
                var pos = chunk.getPos();
                if (!pos.equals(center) && !pos.equals(target)) return CompletableFuture.completedFuture(chunk);
                int x = pos.getMiddleBlockX(), z = pos.getMiddleBlockZ();
                chunk.setStartForStructure(structure, new StructureStart(structure, pos, 0, new PiecesContainer(List.of(
                        new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(x, 50, z)),
                        new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(pos.equals(center) ? z : x, 40, z))))));
                return CompletableFuture.completedFuture(chunk);
            }
        };
        var chosen = StructureGeneration.findPlacement(environment, holder, custom, state, center);
        assertNotNull(chosen);
        assertEquals(target, chosen.start().getChunkPos());
        assertEquals(target.getMiddleBlockX(), chosen.start().getPieces().getLast().getBoundingBox().minX());
    }

    @Test void longStructuresNeedAnActualBreakToTriggerAnotherSearch() {
        var left = new BoundingBox(0, 0, 0, 277, 240, 279);
        var right = new BoundingBox(1111, -14, 80, 1254, 70, 150);
        var bridge = new BoundingBox(278, 80, 90, 1110, 84, 100);
        assertEquals(833, StructureGeneration.gap(List.of(right, left)));
        assertEquals(0, StructureGeneration.gap(List.of(right, bridge, left)));
        assertEquals(220, StructureGeneration.gap(List.of(left, new BoundingBox(0, 0, -230, 7, 5, -221))));
    }

    @Test void oversizedTerrainKeepsOnlyCarvedWallsAndRespectsLaterWrites() {
        var access = TestRegistries.vanilla();
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var biome = access.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
        var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), settings);
        var random = RandomState.createForTesting(access.lookupOrThrow(Registries.NOISE), 1234L, settings.value());
        var start = new StructureStart(access.lookupOrThrow(Registries.STRUCTURE)
                .get(Identifier.parse("minecraft:buried_treasure")).orElseThrow().value(), new ChunkPos(0, 0), 0,
                new PiecesContainer(List.of(new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(5, 50, 5)))));
        var context = new StructureGeneration(start, generator, random, ID, 1234L, true);
        var terrain = new StructureBackdrop(access, context, StructureTerrain.terrainHeight(generator, null));
        var air = Blocks.AIR.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        var cut = new BlockPos(-1, -63, 6);
        assertFalse(terrain.resolve(cut, air).isAir());
        terrain.record(cut, air);
        assertTrue(terrain.resolve(cut, air).isAir());
        var walls = new java.util.HashMap<BlockPos, BlockState>();
        var box = new BoundingBox(-2, -64, 4, 1, -62, 8);
        terrain.retainWalls(box, walls::put);
        assertTrue(walls.containsKey(cut.below()));
        assertTrue(walls.containsKey(cut.east()));
        assertTrue(walls.keySet().stream().allMatch(p -> p.distManhattan(cut) == 1));
        terrain.record(cut, stone);
        assertSame(stone, terrain.resolve(cut, stone));
        walls.clear();
        terrain.retainWalls(box, walls::put);
        assertTrue(walls.isEmpty());
        int top = terrain.height(Heightmap.Types.WORLD_SURFACE_WG, -1, 6, -64);
        terrain.record(new BlockPos(-1, top - 1, 6), air);
        assertTrue(terrain.height(Heightmap.Types.WORLD_SURFACE_WG, -1, 6, -64) < top);
        assertEquals(top + 1, terrain.height(Heightmap.Types.WORLD_SURFACE_WG, -1, 6, top + 1));
    }

    @Test void surfaceAndNoiseCanRunWithoutWorldOrStoredChunks() {
        var access = TestRegistries.vanilla();
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var biome = access.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
        var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), settings);
        var random = RandomState.createForTesting(access.lookupOrThrow(Registries.NOISE), 1234L, settings.value());
        var start = new StructureStart(access.lookupOrThrow(Registries.STRUCTURE)
                .get(Identifier.parse("minecraft:buried_treasure")).orElseThrow().value(), new ChunkPos(0, 0), 0,
                new PiecesContainer(List.of(new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(5, 50, 5)))));
        var context = new StructureGeneration(start, generator, random, ID, 1234L, true);
        var empty = StructureTerrain.manager(access, null);
        var placed = StructureTerrain.manager(access, start);
        assertSame(access, empty.registryAccess());
        assertTrue(empty.startsForStructure(start.getChunkPos().x(), start.getChunkPos().z(), s -> true).isEmpty());
        assertEquals(List.of(start), placed.startsForStructure(start.getChunkPos().x(), start.getChunkPos().z(), s ->
                placed.registryAccess().lookupOrThrow(Registries.STRUCTURE).getKey(s) != null));
        var terrain = StructureTerrain.generate(access, context, new BoundingBox(0, 40, 0, 15, 90, 15));
        assertNotNull(terrain);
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

    @Test void keepsCarvedSurfaceAndPlacedBlocksWithoutBackgroundOrWrapping() {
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

    @Test void preserveRealSingleBlockButFlagLargeEmptyBounds() {
        assertTrue(StructureCapture.suspicious(new BoundingBox(0, 0, 0, 68, 17, 68), 1));
        assertFalse(StructureCapture.suspicious(new BoundingBox(0, 0, 0, 0, 0, 0), 1));
    }

    @Test void positionTintPreservesShadeAndReusesIdenticalColors() {
        var states = new JsonArray();
        var base = new JsonObject();
        base.addProperty("id", "test:block");
        var q = new JsonArray();
        for (int i = 0; i < 23; i++) q.add(0);
        base.add("q", q);
        base.add("qAlpha", q.deepCopy());
        states.add(base);
        var tint = new StructureTints(Blocks.STONE.defaultBlockState(), 0, states);
        BlockTintSource source = new BlockTintSource() {
            public int color(BlockState state) { return -1; }
            public int colorInWorld(BlockState state, BlockAndTintGetter level, BlockPos pos) {
                return pos.getY() == 0 ? 0xff0000 : 0x00ff00;
            }
        };
        tint.add(source, false, 20, 0.5f);
        tint.add(source, true, 20, 1f);
        assertEquals(0, tint.at(null, BlockPos.ZERO));
        assertEquals(1, tint.at(null, BlockPos.ZERO.above()));
        assertEquals(1, tint.at(null, BlockPos.ZERO.above(2)));
        assertEquals(2, states.size());
        assertEquals(0.5f, q.get(20).getAsFloat());
        assertEquals(1f, states.get(1).getAsJsonObject().getAsJsonArray("qAlpha").get(21).getAsFloat());
    }

    @Test void cropKeepsAbsoluteTintPosition() {
        var snapshot = new StructureData(ID, 9, 6, 7);
        snapshot.tintOrigin = new BlockPos(100, -40, -90);
        snapshot.states.add(Blocks.STONE.defaultBlockState());
        snapshot.cells[snapshot.index(3, 5, 2)] = 0;
        snapshot.nonAirCount = 1;
        var compact = StructureCapture.compact(snapshot);
        assertEquals(new BlockPos(103, -35, -88), compact.tintOrigin);
        assertTrue(new StructureTintView(compact).getBlockState(compact.tintOrigin).is(Blocks.STONE));
    }
}
