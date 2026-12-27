package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.levelgen.feature.structures.ListPoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.14.4 没有 worldgen 数据包结构定义，模板池登记在 {@code JigsawPlacement.POOLS}。
 * 这里用原版前哨站模板验证起始池映射、未注册结构预览与沿拼图连接块的合成。
 */
class StructureResourcesTest {
    private static final ResourceLocation OUTPOST = new ResourceLocation("minecraft", "pillager_outpost");
    private static final Map<ResourceLocation, StructureTemplate> TEMPLATES = new HashMap<>();

    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
        StructureResources.ensurePools();
    }

    @Test
    void mapsVanillaJigsawStructuresToStartPools() {
        assertEquals(java.util.Collections.singletonList(
                        new ResourceLocation("minecraft", "pillager_outpost/base_plates")),
                StructureResources.startPools(OUTPOST));
        List<ResourceLocation> village = StructureResources.startPools(new ResourceLocation("minecraft", "village"));
        assertEquals(5, village.size());
        assertTrue(village.contains(new ResourceLocation("minecraft", "village/plains/town_centers")));
        assertTrue(village.contains(new ResourceLocation("minecraft", "village/desert/town_centers")));
        assertTrue(village.contains(new ResourceLocation("minecraft", "village/savanna/town_centers")));
        assertTrue(village.contains(new ResourceLocation("minecraft", "village/snowy/town_centers")));
        assertTrue(village.contains(new ResourceLocation("minecraft", "village/taiga/town_centers")));
        assertTrue(StructureResources.startPools(new ResourceLocation("demo", "unknown")).isEmpty());
        assertEquals(7, StructureResources.depthFor(OUTPOST));
        assertEquals(6, StructureResources.depthFor(new ResourceLocation("minecraft", "village")));
    }

    @Test
    void readsTemplatePoolsFromJigsawRegistry() {
        List<StructurePoolElement> towers = StructureResources.elements(
                new ResourceLocation("minecraft", "pillager_outpost/towers"), 0L);
        assertFalse(towers.isEmpty());
        assertTrue(towers.stream().anyMatch(element -> element instanceof ListPoolElement));
        List<StructurePoolElement> plates = StructureResources.elements(
                new ResourceLocation("minecraft", "pillager_outpost/base_plates"), 0L);
        assertEquals(1, plates.size());
        assertNull(StructureResources.pool(new ResourceLocation("minecraft", "missing_pool")));
        assertNull(StructureResources.pool(new ResourceLocation("minecraft", "empty")));
        assertTrue(StructureResources.elements(new ResourceLocation("demo", "missing_pool"), 0L).isEmpty());
    }

    @Test
    void unregisteredOutpostAssemblesAlongJigsawConnections() {
        StructureData data = StructureResources.previewUnregistered(OUTPOST, StructureResourcesTest::template);
        assertNotNull(data, "未注册的前哨站应能按起始池合成预览");
        assertEquals(OUTPOST, data.id);
        assertEquals("unregistered", data.templateSource.get("mode").getAsString());
        assertFalse(data.templateSource.get("registered").getAsBoolean());
        assertEquals("minecraft:pillager_outpost/base_plate",
                data.templateSource.get("template").getAsString());
        int templates = data.templateSource.get("templates").getAsInt();
        assertTrue(templates >= 2, "起始基板应至少接上一个塔或功能板，实际 " + templates);
        assertTrue(data.nonAirCount > 1000);
        // 基板是 16×30×16；接上塔/功能板后总体尺寸应超过基板本身。
        assertTrue(data.sizeX > 16 || data.sizeZ > 16, "合成结果应超出基板："
                + data.sizeX + "x" + data.sizeY + "x" + data.sizeZ);
    }

    @Test
    void startPoolFallbackUsesStartPoolMode() {
        StructureData data = StructureResources.previewStartPool(OUTPOST, StructureResources.startPools(OUTPOST),
                StructureResourcesTest::template, "startPool", StructureResources.depthFor(OUTPOST));
        assertNotNull(data);
        assertEquals("startPool", data.templateSource.get("mode").getAsString());
        assertEquals("minecraft:pillager_outpost/base_plate",
                data.templateSource.get("template").getAsString());
        assertTrue(data.templateSource.get("templates").getAsInt() >= 2);
    }

    @Test
    void missingUnregisteredStructureReturnsNull() {
        assertNull(StructureResources.previewUnregistered(new ResourceLocation("demo", "missing"), key -> null));
        assertNull(StructureResources.fallbackTemplate(new ResourceLocation("demo", "missing"), key -> null));
    }

    @Test
    void sameNameTemplateWinsWithoutStartingPool() {
        // 未注册 ID 恰好有同名模板时直接按同名模板预览，不再找起始池。
        ResourceLocation towerId = new ResourceLocation("minecraft", "pillager_outpost/watchtower");
        StructureData data = StructureResources.previewUnregistered(towerId, StructureResourcesTest::template);
        assertNotNull(data);
        assertEquals("unregistered", data.templateSource.get("mode").getAsString());
        assertFalse(data.templateSource.get("registered").getAsBoolean());
        assertEquals(towerId.toString(), data.templateSource.get("template").getAsString());
        assertEquals(1, data.templateSource.get("templates").getAsInt());
        assertTrue(data.nonAirCount > 100);
        // 已注册结构没有同名模板、也没有起始池时如实返回 null。
        assertNull(StructureResources.fallbackTemplate(new ResourceLocation("demo", "missing"), key -> null));
    }

    @Test
    void directTemplateKeepsTemplateSource() {
        StructureTemplate tower = template(new ResourceLocation("minecraft", "pillager_outpost/watchtower"));
        assertNotNull(tower);
        StructureData data = StructureResources.directTemplate(new ResourceLocation("demo", "tower"), tower, "template");
        assertEquals("template", data.templateSource.get("mode").getAsString());
        assertTrue(data.nonAirCount > 100);
        assertEquals(tower.getSize().getX(), data.sizeX);
    }

    private static StructureTemplate template(ResourceLocation id) {
        if (!"minecraft".equals(id.getNamespace())) {
            return null;
        }
        StructureTemplate cached = TEMPLATES.get(id);
        if (cached != null) {
            return cached;
        }
        try (InputStream stream = StructureResourcesTest.class.getResourceAsStream(
                "/data/minecraft/structures/" + id.getPath() + ".nbt")) {
            if (stream == null) {
                return null;
            }
            TemplateSnapshotTest.Fixture fixture = new TemplateSnapshotTest.Fixture();
            fixture.load(NbtIo.readCompressed(stream));
            TEMPLATES.put(id, fixture);
            return fixture;
        } catch (Exception failure) {
            return null;
        }
    }
}
