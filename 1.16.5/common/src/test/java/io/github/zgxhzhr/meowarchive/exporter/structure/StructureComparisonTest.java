package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class StructureComparisonTest {
    private static final ResourceLocation ID = new ResourceLocation("test", "compare");
    private static RegistryAccess access;

    @BeforeAll
    static void bootstrap() {
        TemplateSnapshotTest.bootstrap();
        access = RegistryAccess.builtin();
    }

    private static StructureData stone(int width) {
        StructureData data = new StructureData(ID, width, 1, 1);
        data.states.add(Blocks.STONE.defaultBlockState());
        Arrays.fill(data.cells, 0);
        data.nonAirCount = width;
        return data;
    }

    @Test
    void replayFootingsCannotTurnUnchangedGroundIntoStructure() {
        StructureData actual = stone(16);
        StructureTerrain terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 15, 0, 0));
        net.minecraft.world.level.block.state.BlockState stone = Blocks.STONE.defaultBlockState();
        for (int i = 0; i < 16; i++) terrain.record(i, stone, stone);
        terrain.recordPlacement(new BlockPos(4, 0, 0), stone);
        actual.cells[7] = 1;
        actual.states.add(Blocks.COBBLESTONE.defaultBlockState());
        StructureComparison comparison = new StructureComparison(actual, stone(16));
        terrain.retainStructure(actual, comparison);
        assertEquals(2, actual.nonAirCount);
        assertEquals(0, actual.cells[4]);
        assertEquals(1, actual.cells[7]);
        assertEquals(15, comparison.report().get("matched").getAsInt());
        assertEquals(0, comparison.report().get("protected").getAsInt());
    }



    @Test
    void alignedTemplateProtectsExistingCellsOnly() {
        StructureTerrain terrain = new StructureTerrain(new BoundingBox(-7, 4, 11, 0, 4, 11));
        StructureData actual = stone(8);
        actual.tintOrigin = new BlockPos(-7, 4, 11);
        StructureData reference = stone(5);
        reference.templateSource = new JsonObject();
        reference.tintOrigin = actual.tintOrigin.east(2);
        BlockState stone = Blocks.STONE.defaultBlockState();
        for (int i = 0; i < 8; i++) {
            terrain.record(i, stone, stone);
        }
        actual.cells[3] = -1;
        actual.nonAirCount--;
        actual.states.add(Blocks.MOSSY_COBBLESTONE.defaultBlockState());
        actual.cells[4] = 1;
        StructureComparison comparison = new StructureComparison(actual, reference);
        terrain.retainStructure(actual, comparison);
        assertArrayEquals(new int[]{-1, -1, 0, -1, 1, 0, 0, -1}, actual.cells);
        assertEquals(4, actual.nonAirCount);
        assertEquals(4, comparison.report().get("occupied").getAsInt());
        assertEquals(3, comparison.report().get("matched").getAsInt());
        // 1.16.5~1.18.2 没有 TerrainAdjustment，不会执行 BEARD 地基筛选，受保护格只新增 2 格。
        assertEquals(2, comparison.report().get("protected").getAsInt());
    }

    @Test
    void outOfBoundsOrIncidentalMatchesDoNotRestoreTerrain() {
        StructureData actual = stone(8);
        StructureData ref = stone(8);
        ref.tintOrigin = BlockPos.ZERO.east();
        java.util.BitSet mask = new java.util.BitSet();
        StructureComparison comparison = new StructureComparison(actual, ref);
        comparison.protect(mask);
        assertTrue(mask.isEmpty());
        assertEquals(1, comparison.report().get("outside").getAsInt());
        ref.tintOrigin = BlockPos.ZERO;
        actual.states.add(Blocks.GRASS_BLOCK.defaultBlockState());
        Arrays.fill(actual.cells, 1, 8, 1);
        new StructureComparison(actual, ref).protect(mask);
        assertTrue(mask.isEmpty());
    }

    @Test
    void onlyProcessedReplayCoveringTheRemnantCanTakeOver() {
        StructureData actual = stone(80);
        Arrays.fill(actual.cells, 2, 80, -1);
        actual.nonAirCount = 2;
        StructureData ref = stone(80);
        assertTrue(new StructureComparison(actual, ref).preferReplay(actual));
        actual.blockEntities.put(0, new CompoundTag());
        assertFalse(new StructureComparison(actual, ref).preferReplay(actual));
        actual.blockEntities.clear();
        ref.templateSource = new JsonObject();
        assertFalse(new StructureComparison(actual, ref).preferReplay(actual));
        ref.templateSource = null;
        ref.cells[1] = -1;
        ref.nonAirCount--;
        assertFalse(new StructureComparison(actual, ref).preferReplay(actual));
        assertFalse(new StructureComparison(ref, stone(80)).preferReplay(ref));
    }

    @Test
    @SuppressWarnings("unchecked")
    void replayUsesIndependentPiecesAndRejectsRelocation() {
        NoiseGeneratorSettings settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .get(NoiseGeneratorSettings.NETHER);
        Registry<Biome> biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        NoiseBasedChunkGenerator noise = new NoiseBasedChunkGenerator(
                new FixedBiomeSource(biomes.get(Biomes.NETHER_WASTES)), 9876L, () -> settings);
        ConfiguredStructureFeature<NoneFeatureConfiguration, StructureFeature<NoneFeatureConfiguration>> fortress =
                new ConfiguredStructureFeature<NoneFeatureConfiguration,
                        StructureFeature<NoneFeatureConfiguration>>(
                        StructureFeature.NETHER_BRIDGE, NoneFeatureConfiguration.INSTANCE);
        StructureGeneration.Environment environment = new StructureGeneration.Environment(access, null,
                Level.NETHER.location(), 9876L, null, () -> settings, null);
        StructureGeneration a = StructureGeneration.findIn(environment, fortress, noise, new ChunkPos(-17, 22));
        StructureGeneration b = StructureGeneration.findIn(environment, fortress, noise, new ChunkPos(-17, 22));
        assertNotNull(a);
        assertNotNull(b);
        assertTrue(StructureCapture.sameLayout(a.start(), b.start()));
        assertNotSame(a.start().getPieces().get(0), b.start().getPieces().get(0));
        b.start().getPieces().get(0).move(0, 2, 0);
        assertFalse(StructureCapture.sameLayout(a.start(), b.start()));
        assertFalse(StructureCapture.sameLayout(a.start(), null));
    }
}
