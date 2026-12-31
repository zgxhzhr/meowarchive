package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.google.gson.JsonObject;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StructureResourcesTest {
    @Test
    void exportsLightByBlockStateWithoutClientModels() {
        TemplateSnapshotTest.bootstrap();
        var furnace = Blocks.FURNACE.defaultBlockState();
        var blocks = List.of(Blocks.LANTERN.defaultBlockState(), Blocks.SOUL_LANTERN.defaultBlockState(),
                furnace, furnace.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT, true),
                Blocks.STONE.defaultBlockState(), Blocks.GLASS.defaultBlockState(), Blocks.OAK_SLAB.defaultBlockState());
        var data = new StructureData(Identifier.parse("test:lighting"), blocks.size(), 1, 1);
        for (int i = 0; i < blocks.size(); i++) {
            data.states.add(blocks.get(i));
            data.cells[i] = i;
        }
        data.nonAirCount = blocks.size();
        var states = StructureModelBuilder.fromResources(data, id -> Optional.empty()).json.getAsJsonArray("states");
        for (int i = 0; i < blocks.size(); i++) {
            var json = states.get(i).getAsJsonObject();
            assertEquals(blocks.get(i).getLightEmission(), json.get("emission").getAsInt());
            assertEquals(blocks.get(i).getLightDampening(), json.get("lightBlock").getAsInt());
        }
        assertTrue(states.get(6).getAsJsonObject().get("lightFaces").getAsInt() != 0);
    }

    @Test
    void cameraUsesBlockCollisionEvenWhenClientModelsAreUnavailable() {
        TemplateSnapshotTest.bootstrap();
        var blocks = List.of(Blocks.STONE, Blocks.WHITE_CARPET, Blocks.OAK_STAIRS, Blocks.LADDER,
                Blocks.GLASS_PANE, Blocks.RED_STAINED_GLASS_PANE, Blocks.OAK_DOOR,
                Blocks.IRON_TRAPDOOR, Blocks.OAK_FENCE_GATE);
        var data = new StructureData(Identifier.parse("test:camera"), blocks.size(), 1, 1);
        for (int i = 0; i < blocks.size(); i++) {
            data.states.add(blocks.get(i).defaultBlockState());
            data.cells[i] = i;
        }
        data.nonAirCount = blocks.size();
        var model = StructureModelBuilder.fromResources(data, id -> Optional.empty()).json;
        var states = model.getAsJsonArray("states");
        assertTrue(states.get(0).getAsJsonObject().get("collision").getAsBoolean());
        assertEquals(1.0 / 16, states.get(1).getAsJsonObject().getAsJsonArray("collision").get(4).getAsDouble());
        assertTrue(states.get(2).getAsJsonObject().getAsJsonArray("collision").size() >= 12);
        var ladder = states.get(3).getAsJsonObject().getAsJsonArray("collision");
        assertTrue(ladder.get(5).getAsDouble() - ladder.get(2).getAsDouble() < 0.25);
        for (int i = 4; i < blocks.size(); i++) {
            assertEquals(0, states.get(i).getAsJsonObject().getAsJsonArray("collision").size());
        }
    }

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
        var data = StructureResources.previewUnregistered(files, key -> switch (key.toString()) {
            case "demo:plate" -> Optional.of(plate);
            case "minecraft:pillager_outpost/watchtower" -> Optional.of(tower);
            default -> Optional.empty();
        }, id, BuiltInRegistries.BLOCK);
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

    private static TemplateSnapshotTest.Fixture vanillaTemplate(String name) throws Exception {
        var path = "/data/minecraft/structure/pillager_outpost/" + name + ".nbt";
        try (var in = StructureResourcesTest.class.getResourceAsStream(path)) {
            assertNotNull(in);
            var template = new TemplateSnapshotTest.Fixture();
            template.load(BuiltInRegistries.BLOCK, NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap()));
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
        TemplateSnapshotTest.bootstrap();
        Identifier[] cubeFaces = StructureCubeResources.faces(cubeResources(variants),
                net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), directions);
        assertEquals(6, cubeFaces.length);
        assertEquals("demo:textures/block/stone.png", cubeFaces[0].toString());
        // 7. 缺失文件：资源缺失或解析失败不能当成明确空模型。
        assertThrows(Exception.class, () -> StructureCubeResources.resolve(
                cubeResources(java.util.Collections.<String, String>emptyMap()), variant, directions));
    }

    private static net.minecraft.server.packs.resources.ResourceProvider cubeResources(final java.util.Map<String, String> files) {
        return id -> {
            String text = files.get(id.toString());
            return text == null ? java.util.Optional.empty() : json(text);
        };
    }

    private static boolean usableParticle(String id) {
        return StructureModelBuilder.usableParticle(Identifier.parse(id));
    }

}
