package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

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
            assertTrue(stem.typeHolder().is(BuiltinDimensionTypes.OVERWORLD));
            assertInstanceOf(MultiNoiseBiomeSource.class, stem.generator().getBiomeSource());
        }
    }

    @Test
    void isolatedSurfaceHasRealSandAndNoPreviousBiomeResidue() {
        var biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        var desert = biomes.getHolderOrThrow(Biomes.DESERT);
        var plains = biomes.getHolderOrThrow(Biomes.PLAINS);
        var profile = TerrainPreview.preset(access, desert);
        var meta = new JsonObject();
        var a = TerrainPreview.fixed(access, 1234, Biomes.DESERT.location(), profile, desert, meta);
        assertNotNull(a);
        assertEquals("fixed", meta.getAsJsonObject("terrainSource").get("mode").getAsString());
        assertEquals(32, a.sizeX);
        assertEquals(32, a.sizeZ);
        assertTrue(a.states.stream().anyMatch(state -> state.is(Blocks.SAND)));
        assertEquals(a.nonAirCount, Arrays.stream(a.cells).filter(cell -> cell >= 0).count());
        var b = TerrainPreview.fixed(access, 1234, Biomes.PLAINS.location(), profile, plains, new JsonObject());
        assertNotNull(b);
        assertTrue(b.states.stream().anyMatch(state -> state.is(Blocks.GRASS_BLOCK)));
        assertFalse(Arrays.equals(a.cells, b.cells) && a.states.equals(b.states));
    }

    @Test
    void explicitVoidDoesNotTurnIntoGrassland() {
        var settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .getHolderOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
        var air = new NoiseGeneratorSettings(settings.noiseSettings(), Blocks.AIR.defaultBlockState(),
                Blocks.AIR.defaultBlockState(), settings.noiseRouter(), settings.surfaceRule(), settings.spawnTarget(),
                0, true, false, false, false);
        var target = access.registryOrThrow(Registry.BIOME_REGISTRY).getHolderOrThrow(Biomes.THE_VOID);
        var profile = new TerrainPreview.Profile(new ResourceLocation("test:void"), net.minecraft.core.Holder.direct(air));
        assertNull(TerrainPreview.fixed(access, 42, Biomes.THE_VOID.location(), profile, target, new JsonObject()));
        assertNull(TerrainReference.build(Biomes.THE_VOID.location(), air, target, 42));
    }

    @Test
    void referenceUsesBiomeSurfaceRuleAndStableSeed() {
        var biome = access.registryOrThrow(Registry.BIOME_REGISTRY).getHolderOrThrow(Biomes.DESERT);
        var settings = TerrainPreview.preset(access, biome).settings().value();
        var a = TerrainReference.build(Biomes.DESERT.location(), settings, biome, 42);
        var b = TerrainReference.build(Biomes.DESERT.location(), settings, biome, 42);
        assertTrue(a.states.stream().anyMatch(state -> state.is(Blocks.SAND)));
        assertArrayEquals(a.cells, b.cells);
    }
}
