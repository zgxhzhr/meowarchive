package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeArchiveWriterTest {

    @TempDir
    Path dir;

    // ------------------------------------------------------------ 键

    @Test
    void backgroundKeyIsTruncatedAndLowercased() {
        String key = AssetKeys.background("AABBCCDDEEFF00112233445566778899");
        assertEquals("bg:aabbccddeeff0011", key);
    }

    @Test
    void iconKeyCarriesSizeAndOptionalComponent() {
        assertEquals("icon:minecraft:iron_ingot@32", AssetKeys.icon("minecraft:iron_ingot", 32));
        assertEquals("icon:minecraft:potion#abc123@32",
                AssetKeys.icon("minecraft:potion", "abc123", 32));
        assertEquals(128, AssetKeys.sizeOf("icon:example:ruby@128"));
        assertEquals(0, AssetKeys.sizeOf("bg:deadbeef"));
    }

    @Test
    void assetTableDedupesAndWarnsOnCollision() {
        AssetTable table = new AssetTable();
        assertTrue(table.add(icon("icon:a@32", "AAA")));
        assertFalse(table.add(icon("icon:a@32", "AAA")));
        assertFalse(table.add(icon("icon:a@32", "BBB")));
        assertEquals(1, table.size());
        assertEquals(List.of("asset-key-collision:icon:a@32"), table.warnings());
    }

    // ------------------------------------------------------------ 落盘

    @Test
    void guiOnlyExportLeavesRecipesAndAssetsUntouched() throws IOException {
        Path folder = Files.createDirectories(dir.resolve("example"));
        Path recipes = Files.writeString(folder.resolve("example_recipes.json"), "previous recipes");
        Path sidecar = Files.writeString(folder.resolve("example_recipe_assets.json"), "previous assets");
        boolean before = RecipeExportApi.guisOnly();
        try {
            RecipeExportApi.setGuisOnly(true);
            for (Layout layout : Layout.values()) {
                var result = RecipeArchiveWriter.write(dir, "example", List.of(), new AssetTable(), layout);
                assertEquals(0, result.totalBytes());
                assertEquals("previous recipes", Files.readString(recipes));
                assertEquals("previous assets", Files.readString(sidecar));
            }
        } finally {
            RecipeExportApi.setGuisOnly(before);
        }
    }

    @Test
    void reportsUnwritableGuiDirectory() throws IOException {
        Files.writeString(Files.createDirectories(dir.resolve("example")).resolve("guis"), "occupied");
        AssetTable assets = new AssetTable();
        assets.add(icon("icon:example:ruby@32", "AAAA"));
        assets.add(background("bg:0011223344556677", "AAAA"));
        RecipeRecord rec = record("example:test", "example:press");
        rec.background = "bg:0011223344556677";
        var result = RecipeArchiveWriter.write(dir, "example", List.of(rec), assets, Layout.INLINE);
        assertFalse(result.ok());
        assertTrue(result.errors().stream().anyMatch(e -> e.startsWith("gui-write-failed:")));
    }

    @Test
    void dualLayoutPutsAssetsBeforeRecipes() throws IOException {
        AssetTable assets = new AssetTable();
        assets.add(icon("icon:example:ruby@32", "RUBY"));
        assets.add(background("bg:0011223344556677", "BG"));

        RecipeArchiveWriter.Result result = RecipeArchiveWriter.write(
                dir, "example", List.of(record("example:a", "example:press")), assets, Layout.DUAL);

        assertTrue(result.ok(), result.errors().toString());
        assertEquals(1, result.recipeCount());
        assertEquals(2, result.assetCount());

        List<JsonObject> lines = readLines(result.recipesFile());
        assertEquals(3, lines.size());
        assertEquals("asset", lines.get(0).get("kind").getAsString());
        assertEquals("bg:0011223344556677", lines.get(0).get("key").getAsString());
        assertEquals("asset", lines.get(1).get("kind").getAsString());
        assertEquals("recipe", lines.get(2).get("kind").getAsString());
    }

    @Test
    void mergesSameRecipeIdAndPicksSmallestCategoryId() throws IOException {
        RecipeRecord zzz = record("example:ruby_recipe", "zzz:machine");
        RecipeRecord aaa = record("example:ruby_recipe", "aaa:machine");

        RecipeArchiveWriter.Result merged = RecipeArchiveWriter.write(
                dir, "example", List.of(zzz, aaa), new AssetTable(), Layout.DUAL);

        assertEquals(1, merged.recipeCount());
        assertEquals(1, merged.mergedDuplicates());

        JsonObject line = readLines(merged.recipesFile()).stream()
                .filter(o -> "recipe".equals(o.get("kind").getAsString()))
                .findFirst().orElseThrow();
        assertEquals("aaa:machine", line.getAsJsonObject("machine").get("categoryId").getAsString());
        assertEquals("zzz:machine", line.getAsJsonArray("alsoDisplayedBy").get(0).getAsString());
    }

    @Test
    void mergeResultDoesNotDependOnInputOrder() throws IOException {
        RecipeRecord zzz = record("example:ruby_recipe", "zzz:machine");
        RecipeRecord aaa = record("example:ruby_recipe", "aaa:machine");

        RecipeArchiveWriter.write(dir, "a", List.of(zzz, aaa), new AssetTable(), Layout.DUAL);
        RecipeArchiveWriter.write(dir, "b", List.of(aaa, zzz), new AssetTable(), Layout.DUAL);

        List<String> forward = Files.readAllLines(dir.resolve("a").resolve("a_recipes.json"), StandardCharsets.UTF_8);
        List<String> reversed = Files.readAllLines(dir.resolve("b").resolve("b_recipes.json"), StandardCharsets.UTF_8);
        assertEquals(forward, reversed);
    }

    @Test
    void mergePrefersRecordThatHasMachine() throws IOException {
        RecipeRecord withoutMachine = record("example:x", null);
        RecipeRecord withMachine = record("example:x", "bbb:machine");

        RecipeArchiveWriter.Result merged = RecipeArchiveWriter.write(
                dir, "example", List.of(withMachine, withoutMachine), new AssetTable(), Layout.DUAL);

        JsonObject line = readLines(merged.recipesFile()).stream()
                .filter(o -> "recipe".equals(o.get("kind").getAsString()))
                .findFirst().orElseThrow();
        assertTrue(line.has("machine"));
        assertEquals("jei", line.get("displayedBy").getAsString());
    }

    @Test
    void sameIdWithDifferentContentIsKeptAsTwoRows() throws IOException {
        // JEI 自造类别的 id 会碰撞：同 id 不同内容绝不能合并，否则静默丢配方
        RecipeRecord first = record("minecraft:/anvil.repair.x", "minecraft:anvil");
        first.outputs.get(0).count = 1;

        RecipeRecord second = record("minecraft:/anvil.repair.x", "minecraft:anvil");
        second.outputs.get(0).count = 3;

        RecipeArchiveWriter.Result result = RecipeArchiveWriter.write(
                dir, "minecraft", List.of(first, second), new AssetTable(), Layout.DUAL);

        assertEquals(2, result.recipeCount());
        List<String> ids = readLines(result.recipesFile()).stream()
                .filter(o -> "recipe".equals(o.get("kind").getAsString()))
                .map(o -> o.get("recipeId").getAsString())
                .toList();
        assertEquals(2, ids.stream().distinct().count());
        assertTrue(ids.stream().anyMatch(id -> id.startsWith("minecraft:/anvil.repair.x#")), ids.toString());
        assertTrue(result.warnings().stream().anyMatch(w -> w.startsWith("recipe-id-collision:")),
                result.warnings().toString());
    }

    @Test
    void sortsRecipesByRecipeId() throws IOException {
        List<RecipeRecord> records = List.of(
                record("example:c", "example:m"),
                record("example:a", "example:m"),
                record("example:b", "example:m"));

        RecipeArchiveWriter.Result result = RecipeArchiveWriter.write(
                dir, "example", records, new AssetTable(), Layout.DUAL);

        List<String> ids = readLines(result.recipesFile()).stream()
                .filter(o -> "recipe".equals(o.get("kind").getAsString()))
                .map(o -> o.get("recipeId").getAsString())
                .toList();
        assertEquals(List.of("example:a", "example:b", "example:c"), ids);
    }

    @Test
    void sidecarWritesTwoFiles() throws IOException {
        AssetTable assets = new AssetTable();
        assets.add(icon("icon:example:ruby@32", "RUBY"));

        RecipeArchiveWriter.Result result = RecipeArchiveWriter.write(
                dir, "example", List.of(record("example:a", "example:press")), assets, Layout.SIDECAR);

        assertTrue(result.ok(), result.errors().toString());
        assertTrue(Files.exists(result.recipesFile()));
        assertTrue(result.assetsFile() != null && Files.exists(result.assetsFile()));
        assertTrue(readLines(result.recipesFile()).stream()
                .allMatch(o -> "recipe".equals(o.get("kind").getAsString())));
    }

    @Test
    void inlineLayoutEmbedsBase64AndWritesNoAssetLines() throws IOException {
        AssetTable assets = new AssetTable();
        assets.add(icon("icon:example:ruby@32", "RUBY"));

        RecipeArchiveWriter.Result result = RecipeArchiveWriter.write(
                dir, "example", List.of(record("example:a", "example:press")), assets, Layout.INLINE);

        assertEquals(0, result.assetCount());
        JsonObject line = readLines(result.recipesFile()).get(0);
        assertEquals("recipe", line.get("kind").getAsString());
        JsonObject output = line.getAsJsonArray("outputs").get(0).getAsJsonObject();
        assertEquals("icon:example:ruby@32", output.get("icon32").getAsString());
        assertEquals("RUBY", output.get("icon32Data").getAsString());
    }

    // ------------------------------------------------------------ 校验

    @Test
    void danglingAssetRefIsAnError() throws IOException {
        RecipeArchiveWriter.Result result = RecipeArchiveWriter.write(
                dir, "example", List.of(record("example:a", "example:press")), new AssetTable(), Layout.DUAL);

        assertFalse(result.ok());
        assertTrue(result.errors().stream().anyMatch(e -> e.startsWith("output.icon32:")), result.errors().toString());
    }

    @Test
    void unresolvedInputSlotIsAnError() throws IOException {
        RecipeRecord record = record("example:a", "example:press");
        RecipeInput input = new RecipeInput();
        input.slot = 3;
        input.registerName = "minecraft:iron_ingot";
        input.icon32 = "icon:minecraft:iron_ingot@32";
        record.inputs.add(input);

        AssetTable assets = new AssetTable();
        assets.add(icon("icon:example:ruby@32", "RUBY"));
        assets.add(icon("icon:minecraft:iron_ingot@32", "IRON"));

        RecipeArchiveWriter.Result result = RecipeArchiveWriter.write(
                dir, "example", List.of(record), assets, Layout.DUAL);

        assertTrue(result.errors().stream().anyMatch(e -> e.startsWith("slot-unresolved:")), result.errors().toString());
    }

    @Test
    void blankRecipeIdIsAnError() throws IOException {
        RecipeArchiveWriter.Result result = RecipeArchiveWriter.write(
                dir, "example", List.of(record("", "example:press")), new AssetTable(), Layout.DUAL);

        assertTrue(result.errors().contains("recipe-blank-id"), result.errors().toString());
    }

    // ------------------------------------------------------------ 工具

    private static RecipeAsset icon(String key, String base64) {
        return new RecipeAsset(key, RecipeAsset.TYPE_ICON, 32, 32, base64);
    }

    private static RecipeAsset background(String key, String base64) {
        return new RecipeAsset(key, RecipeAsset.TYPE_BACKGROUND, 176, 166, base64);
    }

    private static RecipeRecord record(String recipeId, String categoryId) {
        RecipeRecord record = new RecipeRecord();
        record.recipeId = recipeId;
        record.targets.add("example:ruby");
        record.displayedBy = categoryId == null ? "none" : "jei";
        if (categoryId != null) {
            MachineRef machine = new MachineRef();
            machine.categoryId = categoryId;
            machine.name = "压矿机";
            machine.englishName = "Ore Press";
            machine.namespace = categoryId.substring(0, categoryId.indexOf(':'));
            machine.modName = "Example";
            machine.source = MachineRef.sourceOf(machine.namespace);
            record.machine = machine;
        }
        RecipeOutput output = new RecipeOutput();
        output.registerName = "example:ruby";
        output.icon32 = "icon:example:ruby@32";
        record.outputs.add(output);
        return record;
    }

    private static List<JsonObject> readLines(Path file) throws IOException {
        List<JsonObject> out = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                out.add(JsonParser.parseString(line).getAsJsonObject());
            }
        }
        return out;
    }
}
