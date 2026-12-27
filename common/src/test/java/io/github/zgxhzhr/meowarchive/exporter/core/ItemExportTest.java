package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.Tag;
import net.minecraft.tags.TagCollection;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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

    @Test
    void itemTagsFollowRealStacksAfterMergeAndReload(@org.junit.jupiter.api.io.TempDir Path root)
            throws java.io.IOException {
        List<Target> targets = mergedBatch();
        ItemStack variant = new ItemStack(Items.STONE);
        variant.getOrCreateTag().putInt("CustomModelData", 8);
        DatapackItemExport.appendTargets(targets, Collections.singleton("demo"),
                new DatapackItemExport.Snapshot(Collections.singletonList("demo"), Collections.emptyMap(),
                        Collections.singletonMap("demo", Collections.singletonList(variant))));
        assertEquals(Target.ItemSource.DATAPACK, targets.get(1).itemSource);
        targets.add(item("lamp", lamp(1)));
        Map<ResourceLocation, Tag<Item>> table = new HashMap<>();
        table.put(new ResourceLocation("demo:stones"),
                Tag.Builder.<Item>tag().add(Items.STONE).build(new ResourceLocation("demo:stones")));
        table.put(new ResourceLocation("demo:stone"), new Tag<Item>(new ResourceLocation("demo:stone")) {
            @Override
            public Collection<Item> getValues() {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean contains(Item item) {
                if (item == Items.LANTERN) throw new IllegalStateException();
                return item == Items.STONE;
            }
        });
        ItemTagIndex.populate(targets, tagTable(table));
        assertEquals("[]", targets.get(2).tags);
        ArchiveWriter.write(root, targets, false, "neutral");
        PreviewWriter.write(root, targets);
        String expected = "[demo:stone,demo:stones]";
        List<String> namespaces = Arrays.asList("minecraft", "demo");
        List<String> registerNames = Arrays.asList("minecraft:stone", "demo:dp1");
        for (int i = 0; i < namespaces.size(); i++) {
            String ns = namespaces.get(i);
            Path dir = root.resolve(ns);
            String registerName = registerNames.get(i);
            String row = null;
            for (String line : Files.readAllLines(dir.resolve(ns + "_items.json"))) {
                if (registerName.equals(new com.google.gson.JsonParser().parse(line)
                        .getAsJsonObject().get("registerName").getAsString())) {
                    row = line;
                    break;
                }
            }
            assertNotNull(row, "缺少 " + registerName + " 的导出行");
            assertEquals(expected, new com.google.gson.JsonParser().parse(row)
                    .getAsJsonObject().get("OredictList").getAsString());
            assertTrue(new String(Files.readAllBytes(dir.resolve("preview.html")), StandardCharsets.UTF_8)
                    .contains(expected));
        }
        ItemTagIndex.populate(targets, tagTable(Collections.<ResourceLocation, Tag<Item>>emptyMap()));
        assertEquals("[]", targets.get(0).tags);
        assertEquals("[]", targets.get(1).tags);
        assertEquals("[]", targets.get(2).tags);
        ItemTagIndex.populate(targets, null);
        assertEquals("[]", targets.get(0).tags);
    }

    private static TagCollection<Item> tagTable(final Map<ResourceLocation, Tag<Item>> tags) {
        return new TagCollection<Item>(id -> Optional.empty(), "items", false, "items") {
            @Override
            public Map<ResourceLocation, Tag<Item>> getAllTags() {
                return tags;
            }
        };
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

    private static ItemStack lamp(int model) {
        ItemStack stack = new ItemStack(Items.LANTERN);
        CompoundTag tag = new CompoundTag();
        tag.putString("family", "lamp");
        tag.putInt("CustomModelData", model);
        stack.setTag(tag);
        return stack;
    }

    private static Target item(String path, ItemStack stack) {
        return Target.item(new ResourceLocation("demo", path), stack);
    }

    private static io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig config(Path output) {
        io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig config =
                new io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig();
        config.outputDir = output.toString();
        config.embedIcons = false;
        return config;
    }

    /** 模拟两个尺寸均已命中动图缓存，使整条收尾路径不依赖 OpenGL。 */
    private static Target animated() {
        Target t = item("lamp", lamp(11));
        assertFalse(t.hasIcon());
        for (int size : Arrays.asList(32, 128)) {
            t.animatedGifs.put(size, new byte[]{'G', 'I', 'F', '8', '9', 'a'});
        }
        assertTrue(t.hasIcon());
        return t;
    }

    @Test
    void spilledIconsRoundTripThroughBothWriters(@org.junit.jupiter.api.io.TempDir Path output)
            throws java.io.IOException {
        Target target = Target.item(new ResourceLocation("demo:lamp"), new ItemStack(Items.LANTERN));
        java.awt.image.BufferedImage image =
                new java.awt.image.BufferedImage(128, 128, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xffabcdef);
        byte[] png = io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil.png(image);
        byte[] animation = new byte[65537];
        new java.util.Random(1).nextBytes(animation);
        System.arraycopy("GIF89a".getBytes(StandardCharsets.US_ASCII), 0, animation, 0, 6);
        try (BatchIconStore store = new BatchIconStore(output, 1)) {
            byte[] first = {1};
            assertSame(first, store.keep(first).read());
            target.rememberPng(128, image, store.keep(png));
            target.rememberAnimation(32, store.keep(animation));
            try (java.util.stream.Stream<Path> files = Files.list(output)) {
                assertEquals(1, files.count());
            }
            ArchiveWriter.write(output, Collections.singletonList(target), true, "BUFF");
            PreviewWriter.write(output, Collections.singletonList(target));
            String json = new String(Files.readAllBytes(output.resolve("demo/demo_items.json")),
                    StandardCharsets.UTF_8);
            String html = new String(Files.readAllBytes(output.resolve("demo/preview.html")),
                    StandardCharsets.UTF_8);
            for (byte[] bytes : Arrays.asList(png, animation)) {
                String encoded = java.util.Base64.getEncoder().encodeToString(bytes);
                assertTrue(json.contains(encoded));
                assertTrue(html.contains(encoded));
                assertTrue(html.contains(encoded.length() + " chars"));
            }
        }
        try (java.util.stream.Stream<Path> files = Files.list(output)) {
            assertFalse(files.anyMatch(path -> path.toString().endsWith(".tmp")));
        }
    }

    @Test
    void onlyStandaloneIconsSkipUnselectedSizes() {
        for (ExportMode mode : ExportMode.values()) {
            ExportRequest request = new ExportRequest(mode);
            request.sizes.add(32);
            assertTrue(request.needsIcon(32));
            assertEquals(mode == ExportMode.FULL || mode == ExportMode.JSON_ONLY, request.needsIcon(128));
        }
    }

    @Test
    void resumeReusesIconBytesWithoutDecodedPixels(@org.junit.jupiter.api.io.TempDir Path output)
            throws java.io.IOException {
        Path dir = Files.createDirectories(output.resolve("demo/icons"));
        for (int size : new int[]{32, 128}) {
            java.awt.image.BufferedImage image =
                    new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    image.setRGB(x, y, 0xFF2277BB);
                }
            }
            Files.write(dir.resolve("lamp_" + size + ".png"),
                    io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil.png(image));
        }
        io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig config =
                new io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig();
        config.outputDir = output.toString();
        config.embedIcons = false;
        config.resume = true;
        ExportService service = new ExportService();
        ExportRequest request = new ExportRequest(ExportMode.FULL);
        request.sizes.add(32);
        request.sizes.add(128);
        Target target = Target.item(new ResourceLocation("demo:lamp"), new ItemStack(Items.LANTERN));
        assertNull(service.startBatch(request, Collections.singletonList(target), config));
        String line = Files.readAllLines(output.resolve("events.jsonl")).get(0);
        com.google.gson.JsonObject event = new com.google.gson.JsonParser().parse(line).getAsJsonObject();
        assertEquals("resume", event.get("event").getAsString());
        assertEquals(1, event.get("reusedTargets").getAsInt());
        assertTrue(target.animatedGifs.isEmpty());
        assertTrue(target.icons.isEmpty(), "续跑不应保留解码像素");
        for (int size : request.sizes) {
            assertTrue(target.hasPng(size));
            assertArrayEquals(Files.readAllBytes(dir.resolve("lamp_" + size + ".png")), target.iconBytes(size));
        }
        service.onHudRender();
        assertFalse(service.isRunning());
        assertEquals(0, service.failed());
        assertEquals(1, service.total());
        assertEquals(1, service.done());
        assertEquals(1.0, service.progressFraction());
    }

    @Test
    void onlyNewSearchVariantsNeedDistinctIcons() {
        Target base = item("lamp", new ItemStack(Items.LANTERN));
        Target same = item("lamp_1", lamp(1));
        Target different = item("lamp_2", lamp(2));
        Target repeat = item("lamp_3", lamp(3));
        Target merged = item("lamp_4", lamp(4));
        Target classified = item("lamp_5", lamp(5));
        Target missing = item("lamp_6", lamp(6));
        same.searchVariant = different.searchVariant = repeat.searchVariant = merged.searchVariant = missing.searchVariant = true;
        merged.itemSource = Target.ItemSource.BOTH;
        List<Target> batch = Arrays.asList(base, classified, same, different, repeat, merged, missing);
        for (Target target : batch) {
            target.icons.put(32, new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB));
            if (target == missing) continue;
            BufferedImage icon = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
            icon.setRGB(64, 64, target == different || target == repeat ? 0xffff0000 : 0xff0000ff);
            target.icons.put(128, icon);
        }
        ItemVariantFilter filter = new ItemVariantFilter(batch, new ExportRequest(ExportMode.FULL));
        for (Target target : batch) filter.accept(target);
        assertEquals(Arrays.asList(base, classified, different, merged), filter.retained(batch));
        assertEquals("minecraft:lantern", DatapackItemExport.giveName(base.stack));
        assertNull(base.stack.getTag());
        assertEquals("minecraft:lantern" + different.stack.getTag(), DatapackItemExport.giveName(different.stack));
    }

    @Test
    void searchIconsRespectRequestedSizesAndExplicitSelection() {
        Target base = animated();
        Target extra = item("lamp_alt", lamp(12));
        extra.searchVariant = true;
        extra.animatedGifs.put(32, base.animatedGifs.get(32).clone());
        extra.animatedGifs.put(128, new byte[]{'G', 'I', 'F', '8', '9', 'a', 1});
        List<Target> batch = Arrays.asList(base, extra);
        ExportRequest request = new ExportRequest(ExportMode.ICONS_ONLY);
        request.sizes.add(32);
        ItemVariantFilter small = new ItemVariantFilter(batch, request);
        for (Target target : batch) small.accept(target);
        assertEquals(Collections.singletonList(base), small.retained(batch));

        request.sizes.add(128);
        ItemVariantFilter both = new ItemVariantFilter(batch, request);
        for (Target target : batch) both.accept(target);
        assertEquals(batch, both.retained(batch));

        ExportRequest single = new ExportRequest(ExportMode.SINGLE_ICON);
        single.sizes.add(32);
        ItemVariantFilter selected = new ItemVariantFilter(Collections.singletonList(extra), single);
        assertFalse(selected.candidate(extra));
        assertTrue(selected.accept(extra));
    }

    @Test
    void batchWritesOnlyDistinctNbtVariants(@org.junit.jupiter.api.io.TempDir Path output)
            throws java.io.IOException {
        Target base = item("lamp", new ItemStack(Items.LANTERN));
        Target note = item("lamp_note", new ItemStack(Items.LANTERN));
        note.stack.getOrCreateTag().putString("Note", "same icon");
        Target changed = item("lamp_alt", lamp(7));
        note.searchVariant = changed.searchVariant = true;
        List<Target> batch = Arrays.asList(base, note, changed);
        for (Target target : batch) {
            for (int size : Arrays.asList(32, 128)) {
                BufferedImage icon = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
                icon.setRGB(0, 0, target == changed ? 0xff00ff00 : 0xff0000ff);
                target.icons.put(size, icon);
            }
        }
        ExportService service = new ExportService();
        ExportRequest request = new ExportRequest(ExportMode.FULL);
        request.sizes.add(32);
        assertNull(service.startBatch(request, batch, config(output)));
        for (int i = 0; i < batch.size(); i++) service.onHudRender();
        assertEquals("", service.error());
        assertEquals(2, service.total());
        assertFalse(Files.exists(output.resolve("demo/icons/lamp_note_32.png")));
        assertTrue(Files.exists(output.resolve("demo/icons/lamp_alt_32.png")));
        assertFalse(Files.exists(output.resolve("demo/icons/lamp_alt_128.png")));
        List<String> rows = Files.readAllLines(output.resolve("demo/demo_items.json"));
        assertEquals(2, rows.size());
        Set<String> names = new HashSet<>();
        for (String row : rows) {
            names.add(new com.google.gson.JsonParser().parse(row).getAsJsonObject()
                    .get("registerName").getAsString());
        }
        // 1.15.2 的归档 JSON 仍以条目 id 作 registerName；变体的 NBT 写法由 giveName 提供。
        assertEquals(new HashSet<>(Arrays.asList("demo:lamp", "demo:lamp_alt")), names);
        assertEquals("minecraft:lantern" + changed.stack.getTag(), DatapackItemExport.giveName(changed.stack));
    }
}
