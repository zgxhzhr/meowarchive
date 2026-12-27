package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonParser;
import net.minecraft.core.Registry;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.BeforeAll;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructureResourcesTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void includesInactiveDefinitionsWithoutDuplicatingRegisteredIds() {
        ResourceLocation registered = new ResourceLocation("demo:a");
        ResourceLocation extra = new ResourceLocation("demo:sub/b");
        List<ResourceLocation> files = List.of(new ResourceLocation("demo:worldgen/structure/a.json"),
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
        ResourceManager files = manager(Map.of("demo:worldgen/template_pool/start.json", pool));
        var definition = new JsonParser().parse("""
                {"start_pool":"demo:start","neoforge:conditions":[{"type":"neoforge:mod_loaded","modid":"absent"}]}
                """).getAsJsonObject();
        ResourceLocation id = new ResourceLocation("demo:building");
        assertEquals(List.of(new ResourceLocation("demo:building/entry"), id),
                List.copyOf(StructureResources.candidates(files, id, definition, null)));
    }

    @Test
    void emptyBasePlateResolvesTowerWithoutRegisteredStructure() throws Exception {
        StructureTemplateHolder plate = vanillaTemplate("base_plate");
        StructureTemplateHolder tower = vanillaTemplate("watchtower");
        ResourceManager files = manager(Map.of(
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
        ResourceLocation id = new ResourceLocation("demo:outpost");
        StructureData data = StructureResources.previewUnregistered(files, key -> switch (key.toString()) {
            case "demo:plate" -> Optional.of(plate.template());
            case "minecraft:pillager_outpost/watchtower" -> Optional.of(tower.template());
            default -> Optional.empty();
        }, null, id, Registry.BLOCK);
        assertEquals("demo:plate", data.templateSource.get("template").getAsString());
        assertEquals("unregistered", data.templateSource.get("mode").getAsString());
        assertFalse(data.templateSource.get("registered").getAsBoolean());
        assertEquals(1, data.templateSource.getAsJsonArray("conditions").size());
        assertEquals(id, data.id);
        assertEquals(2, data.templateSource.get("templates").getAsInt());
        assertTrue(data.nonAirCount > 100);
    }

    @Test
    void missingTemplateFailsHonestly() {
        ResourceManager files = manager(Map.of("demo:worldgen/structure/outpost.json", """
                {"size":0,"start_pool":{"elements":[{"element":{"location":"demo:missing"}}]}}
                """));
        ResourceLocation id = new ResourceLocation("demo:outpost");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> StructureResources.previewUnregistered(files, key -> Optional.empty(), null, id, Registry.BLOCK));
        assertTrue(error.getMessage().contains("未找到可用模板"));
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
                Resource resource = getResource(id);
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

    /** 测试模板持有者：结构模板需要先装进带读取接口的 fixture，解析与只读访问才算真实。 */
    private record StructureTemplateHolder(TemplateSnapshotTest.Fixture template) {
    }

    private static StructureTemplateHolder vanillaTemplate(String name) throws Exception {
        String path = "/data/minecraft/structures/pillager_outpost/" + name + ".nbt";
        try (InputStream in = StructureResourcesTest.class.getResourceAsStream(path)) {
            assertNotNull(in);
            TemplateSnapshotTest.Fixture template = new TemplateSnapshotTest.Fixture();
            template.load(NbtIo.readCompressed(in));
            return new StructureTemplateHolder(template);
        }
    }
}
