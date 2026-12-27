package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class TerrainPreviewTest {
    private static RegistryAccess access;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        access = RegistryAccess.BUILTIN.get();
    }

    @Test
    void normalMirrorUsesVanillaOverworldTypeAndNoiseSource() throws Exception {
        try (var in = getClass().getResourceAsStream("/data/meowarchive/dimension/meow_terrain_normal.json")) {
            assertNotNull(in);
            var json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            var stem = LevelStem.CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, access), json)
                    .getOrThrow(false, fail -> { throw new AssertionError(fail); });
            assertTrue(stem.typeHolder().is(DimensionType.OVERWORLD_LOCATION));
            assertInstanceOf(MultiNoiseBiomeSource.class, stem.generator().getBiomeSource());
        }
    }

    @Test
    void fixedFallsBackToReferenceWithoutServerLevel() {
        var biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        var desert = biomes.getHolder(Biomes.DESERT).orElseThrow();
        var profile = TerrainPreview.preset(access, desert);
        assertEquals(NoiseGeneratorSettings.OVERWORLD, profile.settings().unwrapKey().orElseThrow());
        var meta = new JsonObject();
        var data = TerrainPreview.fixed(access, 1234, Biomes.DESERT.location(), profile, desert, meta, null);
        assertNotNull(data);
        assertEquals("reference", meta.getAsJsonObject("terrainSource").get("mode").getAsString());
        assertTrue(data.states.stream().anyMatch(state -> state.is(Blocks.SAND)));
    }

    @Test
    void explicitVoidDoesNotTurnIntoGrassland() {
        var settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .getHolder(NoiseGeneratorSettings.OVERWORLD).orElseThrow().value();
        var air = new NoiseGeneratorSettings(settings.noiseSettings(), Blocks.AIR.defaultBlockState(),
                Blocks.AIR.defaultBlockState(), settings.noiseRouter(), settings.surfaceRule(),
                0, true, false, false, false);
        var target = access.registryOrThrow(Registry.BIOME_REGISTRY).getHolder(Biomes.THE_VOID).orElseThrow();
        var profile = new TerrainPreview.Profile(new ResourceLocation("test:void"), Holder.direct(air));
        assertNull(TerrainPreview.fixed(access, 42, Biomes.THE_VOID.location(), profile, target, new JsonObject(), null));
        assertNull(TerrainReference.build(Biomes.THE_VOID.location(), air, target, 42));
    }

    @Test
    void referenceUsesBiomeSurfaceRuleAndStableSeed() {
        var biome = access.registryOrThrow(Registry.BIOME_REGISTRY).getHolder(Biomes.DESERT).orElseThrow();
        var settings = TerrainPreview.preset(access, biome).settings().value();
        var a = TerrainReference.build(Biomes.DESERT.location(), settings, biome, 42);
        var b = TerrainReference.build(Biomes.DESERT.location(), settings, biome, 42);
        assertTrue(a.states.stream().anyMatch(state -> state.is(Blocks.SAND)));
        assertArrayEquals(a.cells, b.cells);
    }
}
