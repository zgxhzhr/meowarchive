package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StructureTerrainTest {
    private static final Identifier ID = Identifier.parse("test:cave");

    @BeforeAll static void bootstrap() { TemplateSnapshotTest.bootstrap(); }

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

    @Test void surfaceAndNoiseCanRunWithoutWorldOrStoredChunks() {
        var access = TestRegistries.vanilla();
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var biome = access.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
        var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), settings);
        var random = RandomState.create(settings.value(), access.lookupOrThrow(Registries.NOISE), 1234L);
        var start = new StructureStart(access.lookupOrThrow(Registries.STRUCTURE)
                .get(Identifier.parse("minecraft:buried_treasure")).orElseThrow().value(), new ChunkPos(0, 0), 0,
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
}
