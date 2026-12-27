package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructureResourcesTest {
    @Test
    void includesInactiveDefinitionsWithoutDuplicatingRegisteredIds() {
        var registered = Identifier.parse("demo:a");
        var extra = Identifier.parse("demo:sub/b");
        var files = List.of(Identifier.parse("demo:worldgen/structure/a.json"),
                Identifier.parse("demo:worldgen/structure/sub/b.json"),
                Identifier.parse("other:worldgen/structure/c.json"));
        assertEquals(List.of(registered, extra), StructureResources.merge(List.of(registered), files, "demo"));
    }

    @Test
    void followsPoolResourceWithoutRegistryOrDependency() {
        String pool = """
                {"elements":[{"element":{"location":"demo:building/entry"}},
                  {"element":{"location":"demo:building/entry"}},{"element":{"feature":"demo:test"}}]}
                """;
        ResourceProvider files = id -> {
            assertEquals("demo:worldgen/template_pool/start.json", id.toString());
            return json(pool);
        };
        var definition = JsonParser.parseString("""
                {"start_pool":"demo:start","neoforge:conditions":[{"type":"neoforge:mod_loaded","modid":"absent"}]}
                """).getAsJsonObject();
        var id = Identifier.parse("demo:building");
        assertEquals(List.of(Identifier.parse("demo:building/entry"), id),
                List.copyOf(StructureResources.candidates(files, id, definition)));
    }

    @Test
    void emptyBasePlateResolvesTowerWithoutRegisteredStructure() throws Exception {
        TemplateSnapshotTest.bootstrap();
        var plate = vanillaTemplate("base_plate");
        var tower = vanillaTemplate("watchtower");
        ResourceProvider files = id -> switch (id.getPath()) {
            case "worldgen/structure/outpost.json" -> json("""
                    {"size":1,"start_pool":"demo:base","neoforge:conditions":[{"type":"neoforge:mod_loaded","modid":"absent"}]}
                    """);
            case "worldgen/template_pool/base.json" -> json("""
                    {"elements":[{"element":{"location":"demo:plate"}}]}
                    """);
            case "worldgen/template_pool/pillager_outpost/towers.json" -> json("""
                    {"elements":[{"element":{"element_type":"minecraft:legacy_single_pool_element",
                        "location":"minecraft:pillager_outpost/watchtower"}}]}
                    """);
            default -> Optional.empty();
        };
        var id = Identifier.parse("demo:outpost");
        // 26.4 的 StructureTemplate 构造与加载改为私有 / 静态工厂，JUnit 无法继承模拟 Mixin，
        // 这里用与 TemplateSnapshotTest 相同的公开 filterBlocks 方式读取模板。
        var data = StructureResources.previewUnregistered(files, key -> switch (key.toString()) {
            case "demo:plate" -> Optional.of(plate);
            case "minecraft:pillager_outpost/watchtower" -> Optional.of(tower);
            default -> Optional.empty();
        }, id, BuiltInRegistries.BLOCK, StructureResourcesTest::read);
        assertEquals("demo:plate", data.templateSource.get("template").getAsString());
        assertEquals("unregistered", data.templateSource.get("mode").getAsString());
        assertFalse(data.templateSource.get("registered").getAsBoolean());
        assertEquals(1, data.templateSource.getAsJsonArray("conditions").size());
        assertEquals(id, data.id);
        assertEquals(2, data.templateSource.get("templates").getAsInt());
        assertTrue(data.nonAirCount > 100);
    }

    private static Optional<Resource> json(String text) {
        return Optional.of(new Resource(null, () -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))));
    }

    private static TemplateSnapshot.Part read(StructureTemplate template, BlockPos position,
                                              StructurePlaceSettings settings, boolean ignoreAir) {
        List<StructureBlockInfo> blocks = new ArrayList<>();
        for (var block : BuiltInRegistries.BLOCK) {
            blocks.addAll(template.filterBlocks(position, settings, block, false));
        }
        return new TemplateSnapshot.Part(position, settings, template.getBoundingBox(settings, position),
                blocks, List.of(), ignoreAir);
    }

    private static StructureTemplate vanillaTemplate(String name) throws Exception {
        var path = "/data/minecraft/structure/pillager_outpost/" + name + ".nbt";
        try (var in = StructureResourcesTest.class.getResourceAsStream(path)) {
            assertNotNull(in);
            return StructureTemplate.load(BuiltInRegistries.BLOCK,
                    NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap()));
        }
    }
}
