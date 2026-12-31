package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StructureBoundsTest {
    private static final LevelHeightAccessor WORLD = LevelHeightAccessor.create(-64,384);

    @Test void extendedReadKeepsSeparatedRoofAndBasementButNotBarriersOrOldNeighbour() {
        var biomes = TestRegistries.vanilla().lookupOrThrow(Registries.BIOME);
        var original = new BoundingBox(-12,32,2,6,112,13);
        var writes = new StructureBounds.Written(original);
        var platform = new LevelChunkSection(net.minecraft.world.level.chunk.PalettedContainerFactory.create(TestRegistries.vanilla()));
        platform.setBlockState(5, 0, 2, Blocks.BARRIER.defaultBlockState());
        platform.setBlockState(0, 1, 2, Blocks.STONE.defaultBlockState()); // x=-16 outside reset area
        writes.include(platform,-16,48,0);
        assertNull(writes.result());
        var lower = new LevelChunkSection(net.minecraft.world.level.chunk.PalettedContainerFactory.create(TestRegistries.vanilla()));
        lower.setBlockState(4, 1, 6, Blocks.CHEST.defaultBlockState());
        var upper = new LevelChunkSection(net.minecraft.world.level.chunk.PalettedContainerFactory.create(TestRegistries.vanilla()));
        upper.setBlockState(5, 0, 7, Blocks.OAK_PLANKS.defaultBlockState());
        upper.setBlockState(6, 3, 9, Blocks.OAK_STAIRS.defaultBlockState());
        writes.include(upper,0,64,0);
        writes.include(lower,-16,-32,0);
        assertEquals(new BoundingBox(-12,-31,6,6,67,9),writes.result());
        var read = StructureBounds.readWindow(writes.result(),original,WORLD);
        assertEquals(-32,read.minY());
        assertEquals(69,read.maxY());
        assertEquals(-12,read.minX());
        assertTrue(StructureBounds.platformWindow(original,WORLD,60).isInside(new BlockPos(-12,-31,6)));
    }

    @Test void largeHouseGetsTerrainWithoutShrinkingAnyPieceOrExceedingBudget() {
        var core = new BoundingBox(-88,60,-88,87,80,87);
        var padded = new BoundingBox(-104,28,-104,103,112,103);
        var terrain = StructureBounds.terrainWindow(core,padded,5_000_000L);
        assertNotNull(terrain);
        assertEquals(-96,terrain.minX());
        assertEquals(95,terrain.maxZ());
        assertTrue(StructureBounds.area(terrain)<=40_000);
        assertNull(StructureBounds.terrainWindow(core,padded,500_000L));
        var huge = new BoundingBox(0,0,0,511,119,511);
        assertSame(huge,StructureBounds.platformWindow(huge,WORLD,63));
    }

    @Test void oversizedStructureFocusesOnTheDensePieceClusterWithoutExceedingBudget() {
        // 复现 twilightforest:final_castle 原维度布局：2238x233x278，整座体积远超 32M。
        var huge = new BoundingBox(16000,0,16000,18237,232,16277);
        var pieces = new java.util.ArrayList<BoundingBox>();
        for (int i=0;i<20;i++) pieces.add(new BoundingBox(17000+i,10,16100,17010+i,60,16110));
        pieces.add(new BoundingBox(18200,10,16200,18230,60,16230));
        var window = StructureBounds.focusWindow(huge,32_000_000L,pieces);
        assertNotNull(window);
        assertTrue(StructureBounds.area(window)<=40_000);
        assertTrue(StructureBounds.area(window)*window.getYSpan()<=32_000_000L);
        assertEquals(huge.minY(),window.minY());
        assertEquals(huge.maxY(),window.maxY());
        assertTrue(window.isInside(new BlockPos(17005,30,16105)));
        assertFalse(window.isInside(new BlockPos(18215,30,16215)));
        assertNull(StructureBounds.focusWindow(huge,1000L,pieces));

        // 聚焦后的窗口仍要能取到地形预算窗口，才能重建原维度地貌（含地下部分）。
        var padded = new BoundingBox(window.minX()-16,-32,window.minZ()-16,
                window.maxX()+16,264,window.maxZ()+16);
        var terrain = StructureBounds.terrainWindow(window,padded,12_000_000L);
        assertNotNull(terrain);
        assertTrue(StructureBounds.area(terrain)<=40_000);
        assertTrue(StructureBounds.area(terrain)*terrain.getYSpan()<=12_000_000L);
    }

    @Test void surfaceWindowIsConservativeAndRespectsWorldAndMemoryLimits() {
        var core = new BoundingBox(0,65,0,15,84,15);
        var padded = new BoundingBox(-16,33,-16,31,116,31);
        assertSame(padded,StructureBounds.followSurface(core,padded,WORLD,58,78,5_000_000L));
        assertSame(padded,StructureBounds.followSurface(core,padded,WORLD,-60,299,200_000L));
        var next = StructureBounds.followSurface(core,padded,WORLD,-62,304,5_000_000L);
        assertEquals(-64,next.minY());
        assertEquals(319,next.maxY());
    }

    @Test void measuresActualNoiseHeightWithoutLoadingSavedChunks() {
        var access = TestRegistries.vanilla();
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var biome = access.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.DESERT);
        var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome),settings);
        var random = RandomState.create(settings.value(),access.lookupOrThrow(Registries.NOISE),1234L);
        var id = ResourceLocation.parse("minecraft:desert_pyramid");
        var start = new StructureStart(access.lookupOrThrow(Registries.STRUCTURE)
                        .getOrThrow(ResourceKey.create(Registries.STRUCTURE, id)).value(),new ChunkPos(0,0),0,
                new PiecesContainer(List.of(new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(5,192,5)))));
        var context = new StructureGeneration(start,generator,random,id,1234L,true);
        var core = new BoundingBox(0,192,0,15,207,15);
        var padded = new BoundingBox(-16,160,-16,31,239,31);
        var measured = StructureBounds.measure(context,core,padded,WORLD,5_000_000);
        int surface = generator.getBaseHeight(0,0,Heightmap.Types.WORLD_SURFACE_WG,WORLD,random);
        assertTrue(surface<padded.minY());
        assertTrue(measured.minY()<=surface-4);
        assertEquals(padded.maxY(),measured.maxY());
    }

    @Test void generationQueriesUseHeightmapsThatTrackWorkspaceEdits() {
        assertEquals(Heightmap.Types.WORLD_SURFACE,StructureRegion.liveHeightmap(Heightmap.Types.WORLD_SURFACE_WG));
        assertEquals(Heightmap.Types.OCEAN_FLOOR,StructureRegion.liveHeightmap(Heightmap.Types.OCEAN_FLOOR_WG));
        assertEquals(Heightmap.Types.MOTION_BLOCKING,StructureRegion.liveHeightmap(Heightmap.Types.MOTION_BLOCKING));
    }
}
