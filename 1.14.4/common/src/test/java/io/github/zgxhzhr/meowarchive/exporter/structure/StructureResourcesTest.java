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
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    @Test
    void emptyDoorwayDoesNotNeedAParticleCube() throws Exception {
        JsonObject variant = new JsonParser().parse("{\"model\":\"demo:block/doorway\"}").getAsJsonObject();
        net.minecraft.core.Direction[] directions = net.minecraft.core.Direction.values();
        // 1. 直接空对象：资源明确指定空模型，返回零面而不是恢复失败。
        assertEquals(0, StructureCubeResources.resolve(
                cubeResources(java.util.Collections.singletonMap("demo:models/block/doorway.json", "{}")),
                variant, directions).length);
        // 2. 未知 loader：仍属恢复失败，保留原有恢复路径。
        assertNull(StructureCubeResources.resolve(
                cubeResources(java.util.Collections.singletonMap("demo:models/block/doorway.json",
                        "{\"loader\":\"demo:custom\"}")), variant, directions));
        // 3. 缺失粒子 / 4. 正常模组粒子 / 8. 水纹理都不能充当方块外壳。
        assertFalse(usableParticle("minecraft:missingno"));
        assertTrue(usableParticle("demo:block/stone"));
        assertFalse(usableParticle("minecraft:block/water_still"));
        // 5. 空父模型：不能把父链上的空对象误认为整个子模型为空。
        java.util.Map<String, String> parents = new java.util.HashMap<>();
        parents.put("demo:models/block/doorway.json", "{\"parent\":\"demo:block/empty_parent\"}");
        parents.put("demo:models/block/empty_parent.json", "{}");
        assertNull(StructureCubeResources.resolve(cubeResources(parents), variant, directions));
        // 6. 空候选后接正常立方体：变体数组应跳过空候选继续找可用面。
        java.util.Map<String, String> variants = new java.util.HashMap<>();
        variants.put("minecraft:blockstates/stone.json",
                "{\"variants\":{\"\":[{\"model\":\"demo:block/empty\"},{\"model\":\"demo:block/normal\"}]}}");
        variants.put("demo:models/block/empty.json", "{}");
        variants.put("demo:models/block/normal.json",
                "{\"parent\":\"minecraft:block/cube\",\"textures\":{\"all\":\"demo:block/stone\","
                        + "\"up\":\"#all\",\"down\":\"#all\",\"north\":\"#all\",\"south\":\"#all\","
                        + "\"east\":\"#all\",\"west\":\"#all\"}}");
        ResourceLocation[] cubeFaces = StructureCubeResources.faces(cubeResources(variants),
                net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), directions);
        assertEquals(6, cubeFaces.length);
        assertEquals("demo:textures/block/stone.png", cubeFaces[0].toString());
        // 7. 缺失文件：资源缺失或解析失败不能当成明确空模型。
        assertThrows(Exception.class, () -> StructureCubeResources.resolve(
                cubeResources(java.util.Collections.<String, String>emptyMap()), variant, directions));
    }

    private static net.minecraft.server.packs.resources.ResourceManager cubeResources(final java.util.Map<String, String> files) {
        return manager(files);
    }

    private static boolean usableParticle(String id) {
        return StructureFallbackMesh.usableParticle(new ResourceLocation(id));
    }

    private static net.minecraft.server.packs.resources.ResourceManager manager(
            final java.util.Map<String, String> files) {
        return new net.minecraft.server.packs.resources.ResourceManager() {
            @Override
            public java.util.Set<String> getNamespaces() {
                java.util.Set<String> names = new java.util.HashSet<>();
                names.add("demo");
                names.add("minecraft");
                return names;
            }

            @Override
            public net.minecraft.server.packs.resources.Resource getResource(ResourceLocation id) {
                String text = files.get(id.toString());
                return text == null ? null : resource(id, text);
            }

            @Override
            public boolean hasResource(ResourceLocation id) {
                return files.containsKey(id.toString());
            }

            @Override
            public java.util.List<net.minecraft.server.packs.resources.Resource> getResources(ResourceLocation id) {
                net.minecraft.server.packs.resources.Resource value = getResource(id);
                return value == null ? java.util.Collections.emptyList() : java.util.Collections.singletonList(value);
            }

            @Override
            public java.util.Collection<ResourceLocation> listResources(String path,
                    java.util.function.Predicate<String> filter) {
                return java.util.Collections.emptyList();
            }

            @Override
            public void add(net.minecraft.server.packs.Pack pack) {
            }
        };
    }

    private static net.minecraft.server.packs.resources.Resource resource(
            final ResourceLocation id, final String text) {
        return new net.minecraft.server.packs.resources.Resource() {
            @Override
            public ResourceLocation getLocation() {
                return id;
            }

            @Override
            public java.io.InputStream getInputStream() {
                return new java.io.ByteArrayInputStream(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }

            @Override
            public <T> T getMetadata(
                    net.minecraft.server.packs.metadata.MetadataSectionSerializer<T> serializer) {
                return null;
            }

            @Override
            public String getSourceName() {
                return "test";
            }

            @Override
            public void close() {
            }
        };
    }

}
