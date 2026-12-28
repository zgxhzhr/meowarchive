package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StructureTerrainTest {
    private static final ResourceLocation ID = new ResourceLocation("test", "cave");

    @BeforeAll static void bootstrap() { TemplateSnapshotTest.bootstrap(); }

    @Test void vanillaFortressUsesItsOwnBiomeAndSourceChunk() {
        var access = TestRegistries.vanilla();
        var settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .getHolderOrThrow(NoiseGeneratorSettings.NETHER);
        var biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        var wastes = biomes.getHolderOrThrow(Biomes.NETHER_WASTES);
        var source = new FixedBiomeSource(wastes);
        var structureSets = access.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY);
        var noises = access.registryOrThrow(Registry.NOISE_REGISTRY);
        var noise = new NoiseBasedChunkGenerator(structureSets, noises, source, settings);
        var random = RandomState.create(settings.value(), noises, 9876L);
        // 离线注册表没有经过服务端标签绑定，显式提供允许的群系。
        var fortress = new NetherFortressStructure(new Structure.StructureSettings(HolderSet.direct(wastes), Map.of(),
                GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.NONE));
        // 要塞使用代码生成件，无需模板管理器或真实存档。
        var environment = new StructureGeneration.Environment(access, null, Level.NETHER.location(), 9876L,
                LevelHeightAccessor.create(0, 256));
        var center = new ChunkPos(-17, 22);
        var result = StructureGeneration.findIn(environment, fortress, noise, random, center);
        assertNotNull(result);
        assertSame(noise, result.generator());
        assertSame(random, result.random());
        assertFalse(result.fixedBiome());
        assertEquals(center, result.start().getChunkPos());
        assertTrue(result.start().getPieces().size() > 1);
        var unrelated = new NoiseBasedChunkGenerator(structureSets, noises,
                new FixedBiomeSource(biomes.getHolderOrThrow(Biomes.PLAINS)), settings);
        assertNull(StructureGeneration.findIn(environment, fortress, unrelated, random, center));
    }

    @Test void surfaceAndNoiseCanRunWithoutWorldOrStoredChunks() {
        var access = TestRegistries.vanilla();
        var settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .getHolderOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var biome = access.registryOrThrow(Registry.BIOME_REGISTRY).getHolderOrThrow(Biomes.PLAINS);
        var structureSets = access.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY);
        var noises = access.registryOrThrow(Registry.NOISE_REGISTRY);
        var generator = new NoiseBasedChunkGenerator(structureSets, noises, new FixedBiomeSource(biome), settings);
        var random = RandomState.create(settings.value(), noises, 1234L);
        var start = new StructureStart(access.registryOrThrow(Registry.STRUCTURE_REGISTRY)
                .get(new ResourceLocation("minecraft", "buried_treasure")), new ChunkPos(0, 0), 0,
                new PiecesContainer(List.of(new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(5, 50, 5)))));
        var context = new StructureGeneration(start, generator, random, ID, 1234L, true);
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

    @Test void cropKeepsAbsoluteTintPosition() {
        var snapshot = new StructureData(ID, 9, 6, 7);
        snapshot.tintOrigin = new BlockPos(100, -40, -90);
        snapshot.states.add(Blocks.STONE.defaultBlockState());
        snapshot.cells[snapshot.index(3, 5, 2)] = 0;
        snapshot.nonAirCount = 1;
        var compact = StructureVolume.compact(snapshot);
        assertEquals(new BlockPos(103, -35, -88), compact.tintOrigin);
        assertTrue(new StructureTintView(compact).getBlockState(compact.tintOrigin).is(Blocks.STONE));
    }
}
