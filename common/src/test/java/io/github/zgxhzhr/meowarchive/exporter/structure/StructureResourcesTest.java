package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonParser;
import net.minecraft.core.Registry;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.google.gson.JsonObject;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StructureResourcesTest {
    @Test
    void includesInactiveDefinitionsWithoutDuplicatingRegisteredIds() {
        var registered = new ResourceLocation("demo:a");
        var extra = new ResourceLocation("demo:sub/b");
        var files = List.of(new ResourceLocation("demo:worldgen/structure/a.json"),
                new ResourceLocation("demo:worldgen/structure/sub/b.json"),
                new ResourceLocation("other:worldgen/structure/c.json"));
        assertEquals(List.of(registered, extra), StructureResources.merge(List.of(registered), files, "demo"));
    }

    @Test
    void followsPoolResourceWithoutRegistryOrDependency() {
        String pool = """
                {"elements":[{"element":{"location":"demo:building/entry"}},
                  {"element":{"location":"demo:building/entry"}},{"element":{"feature":"demo:test"}}]}
                """;
        var files = manager(Map.of("demo:worldgen/template_pool/start.json", pool));
        var definition = JsonParser.parseString("""
                {"start_pool":"demo:start","neoforge:conditions":[{"type":"neoforge:mod_loaded","modid":"absent"}]}
                """).getAsJsonObject();
        var id = new ResourceLocation("demo:building");
        assertEquals(List.of(new ResourceLocation("demo:building/entry"), id),
                List.copyOf(StructureResources.candidates(files, id, definition)));
    }

    @Test
    void emptyBasePlateResolvesTowerWithoutRegisteredStructure() throws Exception {
        TemplateSnapshotTest.bootstrap();
        var plate = vanillaTemplate("base_plate");
        var tower = vanillaTemplate("watchtower");
        var files = manager(Map.of(
                "demo:worldgen/structure/outpost.json", """
                        {"size":1,"start_pool":"demo:base","neoforge:conditions":[{"type":"neoforge:mod_loaded","modid":"absent"}]}
                        """,
                "demo:worldgen/template_pool/base.json", """
                        {"elements":[{"element":{"location":"demo:plate"}}]}
                        """,
                "minecraft:worldgen/template_pool/pillager_outpost/towers.json", """
                        {"elements":[{"element":{"element_type":"minecraft:legacy_single_pool_element",
                            "location":"minecraft:pillager_outpost/watchtower"}}]}
                        """));
        var id = new ResourceLocation("demo:outpost");
        var data = StructureResources.previewUnregistered(files, key -> switch (key.toString()) {
            case "demo:plate" -> Optional.of(plate);
            case "minecraft:pillager_outpost/watchtower" -> Optional.of(tower);
            default -> Optional.empty();
        }, id, Registry.BLOCK);
        assertEquals("demo:plate", data.templateSource.get("template").getAsString());
        assertEquals("unregistered", data.templateSource.get("mode").getAsString());
        assertFalse(data.templateSource.get("registered").getAsBoolean());
        assertEquals(1, data.templateSource.getAsJsonArray("conditions").size());
        assertEquals(id, data.id);
        assertEquals(2, data.templateSource.get("templates").getAsInt());
        assertTrue(data.nonAirCount > 100);
    }

    private static ResourceManager manager(Map<String, String> files) {
        return new ResourceManager() {
            @Override
            public Set<String> getNamespaces() {
                return Set.of("demo", "minecraft");
            }

            @Override
            public Resource getResource(ResourceLocation id) {
                String text = files.get(id.toString());
                return text == null ? null : resource(id, text);
            }

            @Override
            public boolean hasResource(ResourceLocation id) {
                return files.containsKey(id.toString());
            }

            @Override
            public List<Resource> getResources(ResourceLocation id) {
                var resource = getResource(id);
                return resource == null ? List.of() : List.of(resource);
            }

            @Override
            public Collection<ResourceLocation> listResources(String path, Predicate<String> filter) {
                return List.of();
            }

            @Override
            public Stream<PackResources> listPacks() {
                return Stream.empty();
            }
        };
    }

    private static Resource resource(ResourceLocation id, String text) {
        return new Resource() {
            @Override
            public ResourceLocation getLocation() {
                return id;
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public boolean hasMetadata() {
                return false;
            }

            @Override
            public <T> T getMetadata(net.minecraft.server.packs.metadata.MetadataSectionSerializer<T> serializer) {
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

    private static TemplateSnapshotTest.Fixture vanillaTemplate(String name) throws Exception {
        var path = "/data/minecraft/structures/pillager_outpost/" + name + ".nbt";
        try (var in = StructureResourcesTest.class.getResourceAsStream(path)) {
            assertNotNull(in);
            var template = new TemplateSnapshotTest.Fixture();
            template.load(NbtIo.readCompressed(in));
            return template;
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

}
