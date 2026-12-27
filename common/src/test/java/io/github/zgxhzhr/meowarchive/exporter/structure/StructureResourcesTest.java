package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Pair;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.levelgen.feature.structures.StructurePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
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
        Bootstrap.bootStrap();
    }

    @Test
    void includesInactiveDefinitionsWithoutDuplicatingRegisteredIds() {
        ResourceLocation registered = new ResourceLocation("demo:a");
        ResourceLocation extra = new ResourceLocation("demo:sub/b");
        List<ResourceLocation> files = Arrays.asList(
                new ResourceLocation("demo:worldgen/structure/a.json"),
                new ResourceLocation("demo:worldgen/structure/sub/b.json"),
                new ResourceLocation("other:worldgen/structure/c.json"));
        assertEquals(Arrays.asList(registered, extra),
                StructureResources.merge(Collections.singletonList(registered), files, "demo"));
    }

    @Test
    void followsPoolResourceWithoutRegistryOrDependency() {
        String pool = "{\"elements\":[{\"element\":{\"location\":\"demo:building/entry\"}},"
                + "{\"element\":{\"location\":\"demo:building/entry\"}},"
                + "{\"element\":{\"feature\":\"demo:test\"}}]}";
        ResourceManager files = manager(Collections.singletonMap("demo:worldgen/template_pool/start.json", pool));
        com.google.gson.JsonObject definition = new JsonParser().parse(
                "{\"start_pool\":\"demo:start\",\"neoforge:conditions\":"
                        + "[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"absent\"}]}").getAsJsonObject();
        ResourceLocation id = new ResourceLocation("demo:building");
        assertEquals(Arrays.asList(new ResourceLocation("demo:building/entry"), id),
                new java.util.ArrayList<ResourceLocation>(
                        StructureResources.candidates(files, id, definition, null)));
    }

    @Test
    void fallsBackToRegisteredTemplatePoolWhenResourceMissing() {
        StructurePoolElement element = StructurePoolElement.single("demo:registered")
                .apply(StructureTemplatePool.Projection.RIGID);
        Pair<StructurePoolElement, Integer> entry = Pair.of(element, Integer.valueOf(1));
        final StructureTemplatePool pool = new StructureTemplatePool(
                new ResourceLocation("demo", "registered_pool"), new ResourceLocation("minecraft", "empty"),
                Collections.singletonList(entry));
        Function<ResourceLocation, StructureTemplatePool> pools = new Function<ResourceLocation, StructureTemplatePool>() {
            @Override
            public StructureTemplatePool apply(ResourceLocation key) {
                return pool;
            }
        };
        Map<ResourceLocation, Boolean> entries = StructureResources.poolEntries(
                manager(Collections.<String, String>emptyMap()),
                new JsonParser().parse("\"demo:registered_pool\""), pools);
        assertEquals(Boolean.FALSE, entries.get(new ResourceLocation("demo:registered")));
    }

    @Test
    void emptyBasePlateResolvesTowerWithoutRegisteredStructure() throws Exception {
        final StructureTemplateHolder plate = vanillaTemplate("base_plate");
        final StructureTemplateHolder tower = vanillaTemplate("watchtower");
        java.util.Map<String, String> source = new java.util.HashMap<String, String>();
        source.put("demo:worldgen/structure/outpost.json",
                "{\"size\":1,\"start_pool\":\"demo:base\",\"neoforge:conditions\":"
                        + "[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"absent\"}]}");
        source.put("demo:worldgen/template_pool/base.json",
                "{\"elements\":[{\"element\":{\"location\":\"demo:plate\"}}]}");
        source.put("minecraft:worldgen/template_pool/pillager_outpost/towers.json",
                "{\"elements\":[{\"element\":{\"element_type\":\"minecraft:legacy_single_pool_element\","
                        + "\"location\":\"minecraft:pillager_outpost/watchtower\"}}]}");
        ResourceManager files = manager(source);
        ResourceLocation id = new ResourceLocation("demo:outpost");
        StructureData data = StructureResources.previewUnregistered(files,
                new Function<ResourceLocation, StructureTemplate>() {
                    @Override
                    public StructureTemplate apply(ResourceLocation key) {
                        if ("demo:plate".equals(key.toString())) {
                            return plate.template;
                        }
                        if ("minecraft:pillager_outpost/watchtower".equals(key.toString())) {
                            return tower.template;
                        }
                        return null;
                    }
                }, null, id);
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
        ResourceManager files = manager(Collections.singletonMap("demo:worldgen/structure/outpost.json",
                "{\"size\":0,\"start_pool\":{\"elements\":[{\"element\":{\"location\":\"demo:missing\"}}]}}"));
        ResourceLocation id = new ResourceLocation("demo:outpost");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> StructureResources.previewUnregistered(files, key -> null, null, id));
        assertTrue(error.getMessage().contains("未找到可用模板"));
    }

    private static ResourceManager manager(final Map<String, String> files) {
        return new ResourceManager() {
            @Override
            public Set<String> getNamespaces() {
                return new java.util.HashSet<String>(Arrays.asList("demo", "minecraft"));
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
                return resource == null ? Collections.<Resource>emptyList()
                        : Collections.singletonList(resource);
            }

            @Override
            public Collection<ResourceLocation> listResources(String path, Predicate<String> filter) {
                return Collections.emptyList();
            }

            @Override
            public Stream<PackResources> listPacks() {
                return Stream.empty();
            }
        };
    }

    private static Resource resource(final ResourceLocation id, final String text) {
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

    private static final class StructureTemplateHolder {
        final TemplateSnapshotTest.Fixture template;

        StructureTemplateHolder(TemplateSnapshotTest.Fixture template) {
            this.template = template;
        }
    }

    private static StructureTemplateHolder vanillaTemplate(String name) throws Exception {
        String path = "/data/minecraft/structures/pillager_outpost/" + name + ".nbt";
        InputStream in = StructureResourcesTest.class.getResourceAsStream(path);
        assertNotNull(in);
        try {
            TemplateSnapshotTest.Fixture template = new TemplateSnapshotTest.Fixture();
            template.load(NbtIo.readCompressed(in));
            return new StructureTemplateHolder(template);
        } finally {
            in.close();
        }
    }
}
