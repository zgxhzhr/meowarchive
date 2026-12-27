package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.OverworldBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainPreviewTest {
    private static RegistryAccess access;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        access = RegistryAccess.builtin();
    }

    @Test
    void normalMirrorUsesVanillaOverworldTypeAndNoiseSource() throws Exception {
        try (var in = getClass().getResourceAsStream("/data/meowarchive/dimension/meow_terrain_normal.json")) {
            assertNotNull(in);
            var json = new JsonParser().parse(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals("minecraft:overworld", json.get("type").getAsString());
            var generator = json.getAsJsonObject("generator");
            assertEquals("minecraft:noise", generator.get("type").getAsString());
            assertEquals("minecraft:overworld", generator.get("settings").getAsString());
            assertEquals(0L, generator.get("seed").getAsLong());
            var source = generator.getAsJsonObject("biome_source");
            assertEquals("minecraft:vanilla_layered", source.get("type").getAsString());
            assertEquals(0L, source.get("seed").getAsLong());
            // 1.17.1 的编解码器要求显式 seed；这里按 JSON 声明的参数构造同类采样器，确认字段可用。
            OverworldBiomeSource biomeSource = new OverworldBiomeSource(
                    source.get("seed").getAsLong(),
                    source.get("large_biomes").getAsBoolean(),
                    source.get("legacy_biome_init_layer").getAsBoolean(),
                    access.registryOrThrow(Registry.BIOME_REGISTRY));
            NoiseBasedChunkGenerator generatorInstance = new NoiseBasedChunkGenerator(biomeSource,
                    generator.get("seed").getAsLong(), () -> builtinNoise(NoiseGeneratorSettings.OVERWORLD));
            assertInstanceOf(OverworldBiomeSource.class, generatorInstance.getBiomeSource());
            assertNotNull(biomeSource.getNoiseBiome(0, 16, 0));
        }
    }

    @Test
    void fixedFallsBackToReferenceWithoutServerLevel() {
        Biome desert = biome(Biomes.DESERT);
        TerrainPreview.Profile profile = TerrainPreview.preset(access, desert);
        assertSame(builtinNoise(NoiseGeneratorSettings.OVERWORLD), profile.settings().get());
        JsonObject meta = new JsonObject();
        StructureData data = TerrainPreview.fixed(access, 1234, Biomes.DESERT.location(), profile, desert, meta, null);
        assertNotNull(data);
        assertEquals("reference", meta.getAsJsonObject("terrainSource").get("mode").getAsString());
        assertTrue(data.states.stream().anyMatch(state -> state.is(Blocks.SAND)));
    }

    @Test
    void explicitVoidDoesNotTurnIntoGrassland() {
        NoiseGeneratorSettings overworld = builtinNoise(NoiseGeneratorSettings.OVERWORLD);
        JsonObject json = NoiseGeneratorSettings.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, overworld)
                .getOrThrow(false, fail -> {
                    throw new AssertionError(fail);
                }).getAsJsonObject();
        json.add("default_block", encodeState(Blocks.AIR.defaultBlockState()));
        json.add("default_fluid", encodeState(Blocks.AIR.defaultBlockState()));
        NoiseGeneratorSettings air = NoiseGeneratorSettings.DIRECT_CODEC.parse(JsonOps.INSTANCE, json)
                .getOrThrow(false, fail -> {
                    throw new AssertionError(fail);
                });
        assertTrue(air.getDefaultBlock().isAir());
        Biome target = biome(Biomes.THE_VOID);
        TerrainPreview.Profile profile = new TerrainPreview.Profile(new ResourceLocation("test:void"), () -> air);
        JsonObject meta = new JsonObject();
        assertNull(TerrainPreview.fixed(access, 42, Biomes.THE_VOID.location(), profile, target, meta, null));
        assertNull(TerrainReference.build(Biomes.THE_VOID.location(), air, target, 42));
    }

    @Test
    void referenceUsesBiomeSurfaceAndStableSeed() {
        Biome desert = biome(Biomes.DESERT);
        NoiseGeneratorSettings settings = TerrainPreview.preset(access, desert).settings().get();
        StructureData a = TerrainReference.build(Biomes.DESERT.location(), settings, desert, 42);
        StructureData b = TerrainReference.build(Biomes.DESERT.location(), settings, desert, 42);
        assertTrue(a.states.stream().anyMatch(state -> state.is(Blocks.SAND)));
        assertArrayEquals(a.cells, b.cells);
    }

    private static Biome biome(net.minecraft.resources.ResourceKey<Biome> key) {
        return access.registryOrThrow(Registry.BIOME_REGISTRY).get(key);
    }

    private static NoiseGeneratorSettings builtinNoise(net.minecraft.resources.ResourceKey<NoiseGeneratorSettings> key) {
        return access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY).get(key);
    }

    private static com.google.gson.JsonElement encodeState(BlockState state) {
        return BlockState.CODEC.encodeStart(JsonOps.INSTANCE, state)
                .getOrThrow(false, fail -> {
                    throw new AssertionError(fail);
                });
    }
}
