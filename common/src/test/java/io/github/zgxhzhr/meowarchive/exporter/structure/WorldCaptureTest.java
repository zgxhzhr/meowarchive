package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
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
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void includesLoadedAndDefinedDimensionsOnlyOnceAndExcludesMirrors() {
        var configured = new ResourceLocation("demo:configured");
        var shared = new ResourceLocation("demo:shared");
        var live = new ResourceLocation("demo:live");
        var mirror = new ResourceLocation("meowarchive:meow_terrain");
        var defined = Set.of(configured, shared, mirror);
        var loaded = Set.of(Level.OVERWORLD, ResourceKey.create(Registry.DIMENSION_REGISTRY, shared),
                ResourceKey.create(Registry.DIMENSION_REGISTRY, live), ResourceKey.create(Registry.DIMENSION_REGISTRY, mirror));

        assertEquals(List.of(configured, live, shared), WorldCapture.dimensionIds(defined, loaded, "demo"));
        assertEquals(List.of(configured, live, shared, Level.OVERWORLD.location()),
                WorldCapture.dimensionIds(defined, loaded, ""));
        assertEquals(List.of(live, shared), WorldCapture.dimensionIds(Set.of(), loaded, "demo"));
    }

    @Test
    void skipsWideSearchOnlyForKnownSourcesWithoutTarget() {
        var plains = RegistryAccess.BUILTIN.get().registryOrThrow(Registry.BIOME_REGISTRY)
                .getHolder(Biomes.PLAINS).orElseThrow();
        var source = new FixedBiomeSource(plains);
        var absent = new ResourceLocation("demo:missing");
        assertFalse(WorldCapture.shouldScanWide(source, absent));
        assertTrue(WorldCapture.shouldScanWide(source, Biomes.PLAINS.location()));
        assertTrue(WorldCapture.shouldScanWide(new FixedBiomeSource(plains) {}, absent));
    }
}
