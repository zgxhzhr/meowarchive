package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSourceSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldCaptureTest {
    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
    }

    @Test
    void dimensionIdsMergeDefinedAndLoadedAndExcludeSamplingDimensions() {
        ResourceLocation configured = new ResourceLocation("demo", "configured");
        ResourceLocation shared = new ResourceLocation("demo", "shared");
        ResourceLocation live = new ResourceLocation("demo", "live");
        ResourceLocation mirror = new ResourceLocation("meowarchive", "meow_terrain");
        Set<ResourceLocation> defined = new LinkedHashSet<>(Arrays.asList(configured, shared, mirror));
        Set<ResourceLocation> loaded = new LinkedHashSet<>(Arrays.asList(
                new ResourceLocation("minecraft", "overworld"), shared, live, mirror));

        assertEquals(Arrays.asList(configured, live, shared),
                WorldCapture.dimensionIds(defined, loaded, "demo"));
        assertEquals(Arrays.asList(configured, live, shared,
                        new ResourceLocation("minecraft", "overworld")),
                WorldCapture.dimensionIds(defined, loaded, ""));
        assertEquals(Arrays.asList(live, shared), WorldCapture.dimensionIds(Collections.emptySet(), loaded, "demo"));
        assertTrue(WorldCapture.dimensionIds(Collections.emptySet(), new LinkedHashSet<>(Arrays.asList(mirror)),
                "demo").isEmpty());
    }

    @Test
    void skipsWideSearchOnlyForKnownSourcesWithoutTarget() {
        Biome plains = Registry.BIOME.get(new ResourceLocation("minecraft", "plains"));
        assertNotNull(plains);
        FixedBiomeSourceSettings settings = new FixedBiomeSourceSettings(null);
        settings.setBiome(plains);
        FixedBiomeSource source = new FixedBiomeSource(settings);
        ResourceLocation absent = new ResourceLocation("demo", "missing");

        assertFalse(WorldCapture.shouldScanWide(source, absent));
        assertTrue(WorldCapture.shouldScanWide(source, new ResourceLocation("minecraft", "plains")));
        assertFalse(WorldCapture.shouldScanWide(source, new ResourceLocation("minecraft", "desert")));
        // 模组自定义群系源（或原版群系源的子类）保持广域补扫，避免漏掉运行时注入的群系。
        assertTrue(WorldCapture.shouldScanWide(new FixedBiomeSource(settings) {
        }, absent));
    }
}
