package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.Registry;
import net.minecraft.data.BuiltinRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldCaptureTest {
    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
    }

    @Test
    void includesLoadedAndDefinedDimensionsOnlyOnceAndExcludesMirrors() {
        ResourceLocation configured = new ResourceLocation("demo:configured");
        ResourceLocation shared = new ResourceLocation("demo:shared");
        ResourceLocation live = new ResourceLocation("demo:live");
        ResourceLocation mirror = new ResourceLocation("meowarchive:meow_terrain");
        Set<ResourceLocation> defined = new HashSet<ResourceLocation>(Arrays.asList(configured, shared, mirror));
        Set<ResourceKey<Level>> loaded = new HashSet<ResourceKey<Level>>(Arrays.asList(Level.OVERWORLD,
                ResourceKey.create(Registry.DIMENSION_REGISTRY, shared),
                ResourceKey.create(Registry.DIMENSION_REGISTRY, live),
                ResourceKey.create(Registry.DIMENSION_REGISTRY, mirror)));

        assertEquals(Arrays.asList(configured, live, shared),
                WorldCapture.dimensionIds(defined, loaded, "demo"));
        assertEquals(Arrays.asList(configured, live, shared, Level.OVERWORLD.location()),
                WorldCapture.dimensionIds(defined, loaded, ""));
        assertEquals(Arrays.asList(live, shared),
                WorldCapture.dimensionIds(new HashSet<ResourceLocation>(), loaded, "demo"));
    }

    @Test
    void skipsWideSearchOnlyForKnownSourcesWithoutTarget() {
        Biome plains = BuiltinRegistries.BIOME.get(Biomes.PLAINS);
        Biome desert = BuiltinRegistries.BIOME.get(Biomes.DESERT);
        FixedBiomeSource source = new FixedBiomeSource(plains);
        assertFalse(WorldCapture.shouldScanWide(source, desert));
        assertTrue(WorldCapture.shouldScanWide(source, plains));
        assertTrue(WorldCapture.shouldScanWide(new FixedBiomeSource(plains) {
        }, desert));
    }
}
