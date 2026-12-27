package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldCaptureTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void includesLoadedAndDefinedDimensionsOnlyOnceAndExcludesMirrors() {
        ResourceLocation configured = new ResourceLocation("demo:configured");
        ResourceLocation shared = new ResourceLocation("demo:shared");
        ResourceLocation live = new ResourceLocation("demo:live");
        ResourceLocation mirror = new ResourceLocation("meowarchive:meow_terrain");
        Set<ResourceLocation> defined = Set.of(configured, shared, mirror);
        Set<ResourceKey<Level>> loaded = Set.of(Level.OVERWORLD,
                ResourceKey.create(Registry.DIMENSION_REGISTRY, shared),
                ResourceKey.create(Registry.DIMENSION_REGISTRY, live),
                ResourceKey.create(Registry.DIMENSION_REGISTRY, mirror));

        assertEquals(List.of(configured, live, shared), WorldCapture.dimensionIds(defined, loaded, "demo"));
        assertEquals(List.of(configured, live, shared, Level.OVERWORLD.location()),
                WorldCapture.dimensionIds(defined, loaded, ""));
        assertEquals(List.of(live, shared), WorldCapture.dimensionIds(Set.of(), loaded, "demo"));
    }

    @Test
    void skipsWideSearchOnlyForKnownSourcesWithoutTarget() {
        Registry<Biome> biomes = RegistryAccess.builtin().registryOrThrow(Registry.BIOME_REGISTRY);
        Biome plains = biomes.get(Biomes.PLAINS);
        Biome desert = biomes.get(Biomes.DESERT);
        FixedBiomeSource source = new FixedBiomeSource(plains);
        assertFalse(WorldCapture.shouldScanWide(source, desert));
        assertTrue(WorldCapture.shouldScanWide(source, plains));
        assertTrue(WorldCapture.shouldScanWide(new FixedBiomeSource(plains) {
        }, desert));
    }
}
