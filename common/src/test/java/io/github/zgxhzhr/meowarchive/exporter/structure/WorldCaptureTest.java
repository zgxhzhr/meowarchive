package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WorldCaptureTest {
    @BeforeAll
    static void bootstrap() {
        TestRegistries.vanilla();
    }

    @Test
    void includesLoadedAndDefinedDimensionsOnlyOnceAndExcludesMirrors() {
        var configured = ResourceLocation.fromNamespaceAndPath("demo", "configured");
        var shared = ResourceLocation.fromNamespaceAndPath("demo", "shared");
        var live = ResourceLocation.fromNamespaceAndPath("demo", "live");
        var mirror = ResourceLocation.fromNamespaceAndPath("meowarchive", "meow_terrain");
        var defined = Set.of(configured, shared, mirror);
        var loaded = Set.of(Level.OVERWORLD, ResourceKey.create(Registries.DIMENSION, shared),
                ResourceKey.create(Registries.DIMENSION, live), ResourceKey.create(Registries.DIMENSION, mirror));

        assertEquals(List.of(configured, live, shared), WorldCapture.dimensionIds(defined, loaded, "demo"));
        assertEquals(List.of(configured, live, shared, Level.OVERWORLD.location()),
                WorldCapture.dimensionIds(defined, loaded, ""));
        assertEquals(List.of(live, shared), WorldCapture.dimensionIds(Set.of(), loaded, "demo"));
    }

    @Test
    void skipsWideSearchOnlyForKnownSourcesWithoutTarget() {
        var plains = TestRegistries.vanilla().registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.PLAINS);
        var source = new FixedBiomeSource(plains);
        var absent = ResourceLocation.fromNamespaceAndPath("demo", "missing");
        assertFalse(WorldCapture.shouldScanWide(source, absent));
        assertTrue(WorldCapture.shouldScanWide(source, Biomes.PLAINS.location()));
        assertTrue(WorldCapture.shouldScanWide(new FixedBiomeSource(plains) {}, absent));
    }
}
