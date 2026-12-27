package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.data.BuiltinRegistries;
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

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainPreviewTest {
    private static RegistryAccess access;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
        access = RegistryAccess.builtin();
    }

    @Test
    void normalMirrorUsesVanillaOverworldTypeAndNoiseSource() throws Exception {
        InputStream in = getClass().getResourceAsStream("/data/meowarchive/dimension/meow_terrain_normal.json");
        assertNotNull(in);
        try {
            JsonObject json = new JsonParser().parse(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            assertEquals("minecraft:overworld", json.get("type").getAsString());
            JsonObject generator = json.getAsJsonObject("generator");
            assertEquals("minecraft:noise", generator.get("type").getAsString());
            assertEquals("minecraft:overworld", generator.get("settings").getAsString());
            assertEquals(0L, generator.get("seed").getAsLong());
            JsonObject source = generator.getAsJsonObject("biome_source");
            assertEquals("minecraft:vanilla_layered", source.get("type").getAsString());
            assertEquals(0L, source.get("seed").getAsLong());
            // 1.16.5 的编解码器要求显式 seed；这里按 JSON 声明的参数构造同类采样器，确认字段可用。
            OverworldBiomeSource biomeSource = new OverworldBiomeSource(
                    source.get("seed").getAsLong(),
                    source.get("large_biomes").getAsBoolean(),
                    source.get("legacy_biome_init_layer").getAsBoolean(),
                    BuiltinRegistries.BIOME);
            NoiseBasedChunkGenerator generatorInstance = new NoiseBasedChunkGenerator(biomeSource,
                    generator.get("seed").getAsLong(),
                    new java.util.function.Supplier<NoiseGeneratorSettings>() {
                        @Override
                        public NoiseGeneratorSettings get() {
                            return BuiltinRegistries.NOISE_GENERATOR_SETTINGS
                                    .get(NoiseGeneratorSettings.OVERWORLD);
                        }
                    });
            assertNotNull(generatorInstance);
            assertNotNull(biomeSource.getNoiseBiome(0, 16, 0));
        } finally {
            in.close();
        }
    }

    @Test
    void fixedFallsBackToReferenceWithoutServerLevel() {
        Biome desert = BuiltinRegistries.BIOME.get(Biomes.DESERT);
        TerrainPreview.Profile profile = TerrainPreview.preset(access, Biomes.DESERT.location(), desert);
        assertSame(BuiltinRegistries.NOISE_GENERATOR_SETTINGS.get(NoiseGeneratorSettings.OVERWORLD),
                profile.settings.get());
        JsonObject meta = new JsonObject();
        StructureData data = TerrainPreview.fixed(access, 1234L, Biomes.DESERT.location(), profile, desert, meta, null);
        assertNotNull(data);
        assertEquals("reference", meta.getAsJsonObject("terrainSource").get("mode").getAsString());
        boolean sand = false;
        for (BlockState state : data.states) {
            if (state.is(Blocks.SAND)) {
                sand = true;
            }
        }
        assertTrue(sand);
    }

    @Test
    void explicitVoidDoesNotTurnIntoGrassland() {
        NoiseGeneratorSettings overworld = BuiltinRegistries.NOISE_GENERATOR_SETTINGS
                .get(NoiseGeneratorSettings.OVERWORLD);
        JsonObject json = NoiseGeneratorSettings.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, overworld)
                .result().get().getAsJsonObject();
        json.add("default_block", BlockState.CODEC.encodeStart(JsonOps.INSTANCE,
                Blocks.AIR.defaultBlockState()).result().get());
        json.add("default_fluid", BlockState.CODEC.encodeStart(JsonOps.INSTANCE,
                Blocks.AIR.defaultBlockState()).result().get());
        final NoiseGeneratorSettings air = NoiseGeneratorSettings.DIRECT_CODEC.parse(JsonOps.INSTANCE, json)
                .result().get();
        assertTrue(air.getDefaultBlock().isAir());
        Biome target = BuiltinRegistries.BIOME.get(Biomes.THE_VOID);
        TerrainPreview.Profile profile = new TerrainPreview.Profile(new ResourceLocation("test:void"),
                new java.util.function.Supplier<NoiseGeneratorSettings>() {
                    @Override
                    public NoiseGeneratorSettings get() {
                        return air;
                    }
                });
        JsonObject meta = new JsonObject();
        assertNull(TerrainPreview.fixed(access, 42L, Biomes.THE_VOID.location(), profile, target, meta, null));
        assertNull(TerrainReference.build(Biomes.THE_VOID.location(), air, target, 42L));
    }

    @Test
    void referenceUsesBiomeSurfaceAndStableSeed() {
        Biome desert = BuiltinRegistries.BIOME.get(Biomes.DESERT);
        NoiseGeneratorSettings settings = TerrainPreview.preset(access, Biomes.DESERT.location(), desert)
                .settings.get();
        StructureData a = TerrainReference.build(Biomes.DESERT.location(), settings, desert, 42L);
        StructureData b = TerrainReference.build(Biomes.DESERT.location(), settings, desert, 42L);
        boolean sand = false;
        for (BlockState state : a.states) {
            if (state.is(Blocks.SAND)) {
                sand = true;
            }
        }
        assertTrue(sand);
        assertArrayEquals(a.cells, b.cells);
    }
}
