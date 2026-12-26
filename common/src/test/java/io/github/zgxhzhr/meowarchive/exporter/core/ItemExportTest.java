package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ItemExportTest {
    @BeforeAll
    static void init() {
        Bootstrap.bootStrap();
    }

    @Test
    void identityPreservesNbtAndIgnoresCountAndKeyOrder() {
        ItemStack stack = new ItemStack(Items.STONE);
        stack.getOrCreateTag().putInt("CustomModelData", 5);
        stack.getOrCreateTag().putString("mod", "abc");
        ItemIdentity original = new ItemIdentity(stack);
        ItemStack copy = new ItemStack(Items.STONE, 2);
        copy.getOrCreateTag().putString("mod", "abc");
        copy.getOrCreateTag().putInt("CustomModelData", 5);
        assertEquals(original, new ItemIdentity(copy));
        assertEquals(original.hashCode(), new ItemIdentity(copy).hashCode());
        stack.getOrCreateTag().putInt("CustomModelData", 6);
        assertNotEquals(original, new ItemIdentity(stack));
    }

    @Test
    void flattenedPathsDoNotOverwriteEachOther() {
        Target flat = Target.item(new ResourceLocation("test:a_b"), new ItemStack(Items.STONE));
        Target nested = Target.item(new ResourceLocation("test:a/b"), new ItemStack(Items.DIRT));
        IconNames names = new IconNames(Arrays.asList(nested, flat));
        assertEquals("a_b", names.base(flat));
        assertNotEquals(names.base(flat), names.base(nested));
        assertEquals(names.base(nested), new IconNames(Arrays.asList(flat, nested)).base(nested));
    }

    @Test
    void mergedBatchProducesOneRowAndSingleFilePreview(@org.junit.jupiter.api.io.TempDir Path root)
            throws java.io.IOException {
        List<Target> targets = mergedBatch();
        ArchiveWriter.write(root, targets, false, "neutral");
        PreviewWriter.write(root, targets);
        List<String> rows = Files.readAllLines(root.resolve("minecraft/minecraft_items.json"));
        assertEquals(1, rows.size());
        assertEquals("minecraft:stone", new com.google.gson.JsonParser().parse(rows.get(0))
                .getAsJsonObject().get("registerName").getAsString());
        String html = new String(Files.readAllBytes(root.resolve("minecraft/preview.html")), StandardCharsets.UTF_8);
        assertFalse(html.contains("__CARDS__"));
        assertTrue(html.contains("minecraft:stone"));
    }

    @Test
    void matchingDatapackStackKeepsRegistryId() {
        List<Target> targets = mergedBatch();
        assertEquals(1, targets.size());
        assertEquals("minecraft:stone", targets.get(0).id.toString());
        assertEquals(Target.ItemSource.BOTH, targets.get(0).itemSource);
    }

    private List<Target> mergedBatch() {
        Target stone = Target.item(new ResourceLocation("minecraft:stone"), new ItemStack(Items.STONE));
        List<Target> targets = new ArrayList<>();
        targets.add(stone);
        DatapackItemExport.Snapshot snapshot = new DatapackItemExport.Snapshot(
                Collections.singletonList("minecraft"), Collections.emptyMap(),
                Collections.singletonMap("minecraft", Collections.singletonList(new ItemStack(Items.STONE, 4))));
        DatapackItemExport.appendTargets(targets, Collections.singleton("minecraft"), snapshot);
        return targets;
    }
}
