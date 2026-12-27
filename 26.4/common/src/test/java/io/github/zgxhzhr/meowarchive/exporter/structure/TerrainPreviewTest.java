package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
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
        access = TestRegistries.vanilla();
    }

    @Test
    void normalMirrorUsesVanillaOverworldTypeAndNoiseSource() throws Exception {
        try (var in = getClass().getResourceAsStream("/data/meowarchive/dimension/meow_terrain_normal.json")) {
            assertNotNull(in);
            var json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            var stem = LevelStem.CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, access), json)
                    .getOrThrow(fail -> new AssertionError(fail));
            assertTrue(stem.type().is(BuiltinDimensionTypes.OVERWORLD));
            assertInstanceOf(MultiNoiseBiomeSource.class, stem.generator().getBiomeSource());
        }
    }

    @Test
    void isolatedSurfaceHasRealSandAndNoPreviousBiomeResidue() {
        var biomes = access.lookupOrThrow(Registries.BIOME);
        var desert = biomes.getOrThrow(Biomes.DESERT);
        var plains = biomes.getOrThrow(Biomes.PLAINS);
        var profile = TerrainPreview.preset(access, desert);
        var meta = new JsonObject();
        var a = TerrainPreview.fixed(access, 1234, Biomes.DESERT.identifier(), profile, desert, meta);
        assertNotNull(a);
        assertEquals("fixed", meta.getAsJsonObject("terrainSource").get("mode").getAsString());
        assertEquals(32, a.sizeX);
        assertEquals(32, a.sizeZ);
        assertTrue(a.states.stream().anyMatch(state -> state.is(Blocks.SAND)));
        assertEquals(a.nonAirCount, Arrays.stream(a.cells).filter(cell -> cell >= 0).count());
        var b = TerrainPreview.fixed(access, 1234, Biomes.PLAINS.identifier(), profile, plains, new JsonObject());
        assertNotNull(b);
        assertTrue(b.states.stream().anyMatch(state -> state.is(Blocks.GRASS_BLOCK)));
        assertFalse(Arrays.equals(a.cells, b.cells) && a.states.equals(b.states));
    }

    @Test
    void explicitVoidDoesNotTurnIntoGrassland() {
        var settings = access.lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
        // 26.4 的噪声设置去掉了 default_block，改为由材质规则决定方块；全空气材质规则即纯虚空维度。
        var air = new NoiseGeneratorSettings(settings.noiseSettings(), Blocks.AIR.defaultBlockState(),
                settings.noiseRouter(), Holder.direct(new BlockRule(Blocks.AIR.defaultBlockState())),
                settings.spawnTarget(), 0, true, settings.aquifers(), false, settings.debugFunctions());
        var target = access.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.THE_VOID);
        var profile = new TerrainPreview.Profile(Identifier.parse("test:void"), Holder.direct(air));
        assertNull(TerrainPreview.fixed(access, 42, Biomes.THE_VOID.identifier(), profile, target, new JsonObject()));
        assertNull(TerrainReference.build(Biomes.THE_VOID.identifier(), air, target, 42));
    }

    @Test
    void referenceUsesBiomeSurfaceRuleAndStableSeed() {
        var biome = access.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.DESERT);
        var settings = TerrainPreview.preset(access, biome).settings().value();
        var a = TerrainReference.build(Biomes.DESERT.identifier(), settings, biome, 42);
        var b = TerrainReference.build(Biomes.DESERT.identifier(), settings, biome, 42);
        assertTrue(a.states.stream().anyMatch(state -> state.is(Blocks.SAND)));
        assertArrayEquals(a.cells, b.cells);
    }
}
