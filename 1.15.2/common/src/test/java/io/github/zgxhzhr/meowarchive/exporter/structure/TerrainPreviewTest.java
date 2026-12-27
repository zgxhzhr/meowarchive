package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.15.2 没有可独立构造的噪声设置与 ServerLevel，单元测试覆盖可离线验证的部分：
 * 参考地形的表层、水/岩浆、植被与确定性，以及无上下文维度时 {@code fixed} 回退参考地形。
 */
class TerrainPreviewTest {
    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
    }

    private static Biome biome(String path) {
        Biome biome = Registry.BIOME.get(new ResourceLocation("minecraft", path));
        assertNotNull(biome, "缺少原版群系 " + path);
        return biome;
    }

    @Test
    void fixedFallsBackToReferenceWithoutServerLevel() {
        ResourceLocation id = new ResourceLocation("minecraft", "desert");
        Biome desert = biome("desert");
        JsonObject meta = new JsonObject();
        StructureData data = TerrainPreview.fixed(null, 1234L, id, desert, meta);
        assertNotNull(data);
        assertEquals("reference", meta.getAsJsonObject("terrainSource").get("mode").getAsString());
        assertEquals("按定义合成的参考地形",
                meta.getAsJsonObject("terrainSource").get("label").getAsString());
        assertTrue(data.states.stream().anyMatch(state -> state.getBlock() == Blocks.SAND));
    }

    @Test
    void referenceUsesBiomeSurfaceAndStableSeed() {
        ResourceLocation desertId = new ResourceLocation("minecraft", "desert");
        Biome desert = biome("desert");
        StructureData a = TerrainReference.build(desertId, desert, 42L);
        StructureData b = TerrainReference.build(desertId, desert, 42L);
        assertNotNull(a);
        assertTrue(a.states.stream().anyMatch(state -> state.getBlock() == Blocks.SAND));
        assertTrue(a.states.stream().anyMatch(state -> state.getBlock() == Blocks.STONE));
        assertArrayEquals(a.cells, b.cells);
        assertEquals(a.nonAirCount, b.nonAirCount);

        ResourceLocation plainsId = new ResourceLocation("minecraft", "plains");
        StructureData plains = TerrainReference.build(plainsId, biome("plains"), 7L);
        assertNotNull(plains);
        assertTrue(plains.states.stream().anyMatch(state -> state.getBlock() == Blocks.GRASS_BLOCK));
        // 平原的装饰特征（花/草）至少带入一种非表层植物。
        assertTrue(plains.states.stream().anyMatch(state -> state.getBlock() instanceof BushBlock
                        && state.getBlock() != Blocks.GRASS_BLOCK),
                "平原参考地形应包含植被特征");
    }

    @Test
    void oceanReferenceContainsWaterAndNetherUsesLavaAndNetherrack() {
        StructureData ocean = TerrainReference.build(new ResourceLocation("minecraft", "ocean"),
                biome("ocean"), 11L);
        assertNotNull(ocean);
        assertTrue(ocean.states.stream().anyMatch(state -> state.getBlock() == Blocks.WATER));
        assertTrue(ocean.states.stream().anyMatch(state -> state.getBlock() == Blocks.SAND));

        StructureData nether = TerrainReference.build(new ResourceLocation("minecraft", "nether"),
                biome("nether"), 11L);
        assertNotNull(nether);
        assertTrue(nether.states.stream().anyMatch(state -> state.getBlock() == Blocks.NETHERRACK));
        assertTrue(nether.states.stream().anyMatch(state -> state.getBlock() == Blocks.LAVA));
    }

    @Test
    void endAndVoidReference() {
        StructureData end = TerrainReference.build(new ResourceLocation("minecraft", "the_end"),
                biome("the_end"), 3L);
        assertNotNull(end);
        assertTrue(end.states.stream().anyMatch(state -> state.getBlock() == Blocks.END_STONE));
        assertTrue(end.states.stream().noneMatch(state -> state.getBlock() == Blocks.WATER));

        assertNull(TerrainReference.build(new ResourceLocation("minecraft", "the_void"),
                biome("the_void"), 3L));
        assertNull(TerrainPreview.fixed(null, 3L, new ResourceLocation("minecraft", "the_void"),
                biome("the_void"), new JsonObject()));
    }

    @Test
    void markWritesSourceFields() {
        JsonObject meta = new JsonObject();
        TerrainPreview.mark(meta, "mirror", "镜像维度采样",
                new ResourceLocation("meowarchive", "meow_terrain"), 16, -32);
        JsonObject source = meta.getAsJsonObject("terrainSource");
        assertEquals("mirror", source.get("mode").getAsString());
        assertEquals("镜像维度采样", source.get("label").getAsString());
        assertEquals("meowarchive:meow_terrain", source.get("dimension").getAsString());
        assertEquals(16, source.get("x").getAsInt());
        assertEquals(-32, source.get("z").getAsInt());
        JsonObject empty = new JsonObject();
        TerrainPreview.mark(empty, "empty", "仅定义", null, null, null);
        assertEquals("empty", empty.getAsJsonObject("terrainSource").get("mode").getAsString());
        assertTrue(empty.getAsJsonObject("terrainSource").getAsJsonObject().size() == 2);
    }
}
