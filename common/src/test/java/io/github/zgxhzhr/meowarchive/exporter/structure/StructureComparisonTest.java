package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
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
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.storage.LevelData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StructureComparisonTest {
    private static final ResourceLocation ID = new ResourceLocation("test", "compare");

    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
        StructureFeatureIO.bootstrap();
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
        reference.tintOrigin = new BlockPos(-5, 4, 11);
        net.minecraft.world.level.block.state.BlockState stone = Blocks.STONE.defaultBlockState();
        for (int i = 0; i < 8; i++) {
            terrain.record(i, stone, stone);
        }
        actual.cells[3] = -1;
        actual.nonAirCount--;
        actual.states.add(Blocks.MOSSY_COBBLESTONE.defaultBlockState());
        actual.cells[4] = 1;
        terrain.recordPlacement(new BlockPos(-3, 4, 11), Blocks.MOSSY_COBBLESTONE.defaultBlockState());
        StructureComparison comparison = new StructureComparison(actual, reference);
        terrain.retainStructure(actual, comparison);
        assertArrayEquals(new int[]{-1, -1, 0, -1, 1, 0, 0, -1}, actual.cells);
        assertEquals(4, actual.nonAirCount);
        assertEquals(4, comparison.report().get("occupied").getAsInt());
        assertEquals(3, comparison.report().get("matched").getAsInt());
        assertEquals(3, comparison.report().get("protected").getAsInt());
    }

    @Test
    void outOfBoundsOrIncidentalMatchesDoNotRestoreTerrain() {
        StructureData actual = stone(8);
        StructureData ref = stone(8);
        ref.tintOrigin = new BlockPos(1, 0, 0);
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
    void replayUsesIndependentPiecesAndRejectsRelocation() {
        StructureFeature<?> fortress = Registry.STRUCTURE_FEATURE.get(new ResourceLocation("minecraft", "fortress"));
        assertNotNull(fortress, "缺少原版下界要塞注册项");
        Biome nether = Registry.BIOME.get(new ResourceLocation("minecraft", "nether"));
        LevelAccessor level = level(9876L);
        FixedBiomeSourceSettings settings = new FixedBiomeSourceSettings(null);
        settings.setBiome(nether);
        BiomeSource source = new FixedBiomeSource(settings);
        ChunkGenerator<?> generator = new OverworldLevelSource(level, source, new OverworldGeneratorSettings());
        StructureGeneration.Environment environment = new StructureGeneration.Environment(level, null,
                new ResourceLocation("minecraft", "the_nether"), 9876L);
        StructureGeneration result = StructureGeneration.findIn(environment, fortress, generator,
                new ChunkPos(-17, 22));
        assertNotNull(result);
        List<StructurePiece> original = result.start().getPieces();
        // 普通代码部件应按序列化数据独立克隆，且位置变化能被布局比对识别。
        StructurePiece ordinary = null;
        for (StructurePiece piece : original) {
            if (!"StartPiece".equals(piece.getClass().getSimpleName())) {
                ordinary = piece;
                break;
            }
        }
        assertNotNull(ordinary, "下界要塞应包含普通代码部件");
        List<StructurePiece> single = java.util.Collections.singletonList(ordinary);
        List<StructurePiece> copy = StructureCapture.clonePieces(single, null);
        assertNotNull(copy, "普通代码部件应按序列化数据克隆");
        assertTrue(StructureCapture.sameLayout(single, copy));
        assertNotSame(ordinary, copy.get(0));
        copy.get(0).move(0, 2, 0);
        assertFalse(StructureCapture.sameLayout(single, copy));
        assertFalse(StructureCapture.sameLayout(original, null));
        // 1.15.2 没有 StructureStart 静态反序列化入口，StartPiece 逐件 load 会还原成别的类；
        // 无法保证同布局时必须拒绝克隆，由导出回退到原地形放置。
        boolean hasStartPiece = false;
        for (StructurePiece piece : original) {
            if ("StartPiece".equals(piece.getClass().getSimpleName())) {
                hasStartPiece = true;
                break;
            }
        }
        if (hasStartPiece) {
            assertNull(StructureCapture.clonePieces(original, null));
        }
    }
}
