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
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.OverworldBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.StructureFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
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
        return new ConfiguredStructureFeature<>(StructureFeature.NETHER_BRIDGE, NoneFeatureConfiguration.INSTANCE);
    }

    private static LevelHeightAccessor height(int minY, int height) {
        return new LevelHeightAccessor() {
            @Override public int getHeight() { return height; }
            @Override public int getMinBuildHeight() { return minY; }
        };
    }

    @Test
    @SuppressWarnings("unchecked")
    void vanillaFortressUsesItsOwnBiomeAndSourceChunk() {
        NoiseGeneratorSettings settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .get(NoiseGeneratorSettings.NETHER);
        Registry<Biome> biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        Biome wastes = biomes.get(Biomes.NETHER_WASTES);
        FixedBiomeSource source = new FixedBiomeSource(wastes);
        NoiseBasedChunkGenerator noise = new NoiseBasedChunkGenerator(source, 9876L, () -> settings);
        ConfiguredStructureFeature<NoneFeatureConfiguration, StructureFeature<NoneFeatureConfiguration>> fortress = fortress();
        // 离线注册表没有经过服务端群系绑定；这里只靠群系自身的生成设置判定可用群系。
        LevelHeightAccessor height = height(0, 256);
        StructureGeneration.Environment environment = new StructureGeneration.Environment(access, null,
                Level.NETHER.location(), 9876L, height, null, () -> settings, null);
        ChunkPos center = new ChunkPos(-17, 22);
        StructureGeneration result = StructureGeneration.findIn(environment, fortress, noise, center);
        assertNotNull(result);
        assertSame(noise, result.generator());
        assertEquals(9876L, result.seed());
        assertFalse(result.fixedBiome());
        StructureFeatureConfiguration config = noise.getSettings().getConfig(StructureFeature.NETHER_BRIDGE);
        assertNotNull(config);
        // 1.17.1 的要塞在自带的间距候选区块上还会按随机数筛一次；验证实际展开的区块就是它自己的候选区块。
        ChunkPos actual = result.start().getChunkPos();
        ChunkPos potential = StructureFeature.NETHER_BRIDGE.getPotentialFeatureChunk(config, 9876L,
                new WorldgenRandom(), actual.x, actual.z);
        assertEquals(potential, actual);
        assertTrue(result.start().getPieces().size() > 1);
        NoiseBasedChunkGenerator unrelated = new NoiseBasedChunkGenerator(
                new FixedBiomeSource(biomes.get(Biomes.PLAINS)), 9876L, () -> settings);
        assertNull(StructureGeneration.findIn(environment, fortress, unrelated, center));
    }

    @Test
    void tintViewSamplesByAbsolutePositionWithoutWorld() {
        NoiseGeneratorSettings settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .get(NoiseGeneratorSettings.OVERWORLD);
        Biome biome = access.registryOrThrow(Registry.BIOME_REGISTRY).get(Biomes.PLAINS);
        OverworldBiomeSource source = new OverworldBiomeSource(1234L, false, false,
                access.registryOrThrow(Registry.BIOME_REGISTRY));
        NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, 1234L, () -> settings);
        StructureGeneration context = new StructureGeneration(null, generator, fortress(), ID, 1234L, true,
                source, null, null, height(-64, 384));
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
        // 1.17.1 的地表规则需要 WorldGenRegion 载体；没有原维度 ServerLevel 时不得伪造地形。
        assertNull(StructureTerrain.generate(access, context, new BoundingBox(0, 40, 0, 15, 90, 15)));
    }

    @Test
    void keepsCarvedSurfaceAndPlacedBlocksWithoutBackgroundOrWrapping() {
        StructureTerrain terrain = new StructureTerrain(new BoundingBox(0, 0, 0, 4, 4, 4));
        StructureData data = new StructureData(ID, 5, 5, 5);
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
        JsonArray states = new JsonArray();
        JsonObject base = new JsonObject();
        base.addProperty("id", "test:block");
        JsonArray q = new JsonArray();
        for (int i = 0; i < 23; i++) q.add(0);
        base.add("q", q);
        base.add("qAlpha", new com.google.gson.JsonParser().parse(q.toString()));
        states.add(base);
        BlockColors colors = new BlockColors();
        colors.register((state, level, pos, slot) -> {
            if (slot == 3) return -1;
            assertEquals(2, slot);
            return pos.getY() == 0 ? 0xff0000 : 0x00ff00;
        }, Blocks.STONE);
        StructureTints tint = new StructureTints(Blocks.STONE.defaultBlockState(), 0, states, colors::getColor);
        tint.add(2, false, 20, 0.5f, 0xffffff);
        tint.add(2, true, 20, 1f, 0xffffff);
        tint.add(3, true, 43, 1f, 0x3f76e4);
        JsonArray alpha = base.getAsJsonArray("qAlpha");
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
    void cropKeepsAbsoluteTintPosition() {
        StructureData snapshot = new StructureData(ID, 9, 6, 7);
        snapshot.tintOrigin = new BlockPos(100, -40, -90);
        snapshot.states.add(Blocks.STONE.defaultBlockState());
        snapshot.cells[snapshot.index(3, 5, 2)] = 0;
        snapshot.nonAirCount = 1;
        StructureData compact = StructureVolume.compact(snapshot);
        assertEquals(new BlockPos(103, -35, -88), compact.tintOrigin);
        assertTrue(new StructureTintView(compact).getBlockState(compact.tintOrigin).is(Blocks.STONE));
        StructureData captureCompact = StructureCapture.compact(snapshot);
        assertEquals(new BlockPos(103, -35, -88), captureCompact.tintOrigin);
        assertTrue(new StructureTintView(captureCompact).getBlockState(captureCompact.tintOrigin).is(Blocks.STONE));
    }
}
