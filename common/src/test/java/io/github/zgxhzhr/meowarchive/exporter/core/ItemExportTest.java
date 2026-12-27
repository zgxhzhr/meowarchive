package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.Tag;
import net.minecraft.tags.TagCollection;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.world.level.material.Fluids;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ItemExportTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static ItemStack lamp(int model) {
        ItemStack stack = new ItemStack(Items.LANTERN);
        CompoundTag tag = new CompoundTag();
        tag.putString("family", "lamp");
        tag.putInt("CustomModelData", model);
        stack.setTag(tag);
        return stack;
    }

    private static ItemStack withCount(ItemStack stack, int count) {
        ItemStack copy = stack.copy();
        copy.setCount(count);
        return copy;
    }

    private static Target item(String path, ItemStack stack) {
        return Target.item(new ResourceLocation("demo", path), stack);
    }

    private static DatapackItemExport.Snapshot snapshot(Map<String, List<ItemStack>> items) {
        return new DatapackItemExport.Snapshot(List.copyOf(items.keySet()), Map.of(), items);
    }

    @Test
    void lootReferencesDoNotRecurseOrHideSiblingItems() {
        var buckets = new DatapackItemExport.ItemBuckets();
        var pool = new JsonParser().parse("""
                {"entries":[
                    {"type":"minecraft:loot_table","name":"demo:self","value":"demo:self"},
                    {"type":"minecraft:item","name":"minecraft:lantern","functions":[
                        {"function":"minecraft:set_nbt","tag":"{display:{Lore:[]}}"},
                        {"function":"minecraft:set_name","name":{"text":"Lamp"}}
                    ]}
                ]}
                """);
        DatapackItemExport.walkPool(pool, "demo", buckets);
        var stack = buckets.items.get("demo").values().iterator().next();
        assertEquals("Lamp", stack.getHoverName().getString());
        assertTrue(stack.getTag().getCompound("display").contains("Lore"));
    }

    @Test
    void giveCountsAndNbtOrderDoNotSplitItemsWithTheSameTag() {
        var buckets = new DatapackItemExport.ItemBuckets();
        DatapackItemExport.scanCommand("give @s lantern{CustomModelData:1,label:'A B'} 2", "demo", buckets);
        DatapackItemExport.scanCommand("give @s minecraft:lantern{label:'A B',CustomModelData:1}", "demo", buckets);
        assertEquals(1, buckets.items.get("demo").size());
        DatapackItemExport.scanCommand("give @s lantern{CustomModelData:1,label:'C'} 3", "demo", buckets);
        assertEquals(2, buckets.items.get("demo").size());
    }

    @Test
    void identityIgnoresCountButKeepsNbtAndBaseItem() {
        ItemStack blue = lamp(11);
        ItemIdentity key = new ItemIdentity(blue);
        ItemStack same = withCount(lamp(11), 23);
        assertEquals(key, new ItemIdentity(same));
        assertEquals(key.hashCode(), new ItemIdentity(same).hashCode());
        blue.setHoverName(new TextComponent("Named"));
        assertNotEquals(key, new ItemIdentity(blue));
        assertNotEquals(key, new ItemIdentity(lamp(12)));
        assertNotEquals(new ItemIdentity(new ItemStack(Items.STONE)),
                new ItemIdentity(new ItemStack(Items.DIRT)));
        assertEquals(key, new ItemIdentity(lamp(11)));
    }

    @Test
    void multiplePackSourcesOnlyCollapseExactMatches() {
        var buckets = new DatapackItemExport.ItemBuckets();
        buckets.add("demo", lamp(11));
        buckets.add("demo", withCount(lamp(11), 12));
        buckets.add("demo", lamp(12));
        buckets.add("other", lamp(11));
        assertEquals(2, buckets.items.get("demo").size());
        assertEquals(1, buckets.items.get("other").size());
    }

    @Test
    void sameNamespaceMergesBeforeWritingAndKeepsRegistryMetadata(@TempDir Path output) throws IOException {
        Target base = item("lamp", new ItemStack(Items.LANTERN));
        Target blue = item("lamp_blue", lamp(11));
        blue.creativeTab = "Lighting";
        List<Target> batch = new ArrayList<>(List.of(base, blue));
        var pack = snapshot(Map.of("demo", List.of(withCount(lamp(11), 5), lamp(12))));
        DatapackItemExport.appendTargets(batch, Set.of("demo"), pack);
        assertEquals(3, batch.size());
        assertSame(blue, batch.get(1));
        assertEquals(Target.ItemSource.BOTH, blue.itemSource);
        assertEquals(Target.ItemSource.DATAPACK, batch.get(2).itemSource);
        assertEquals("dp2", batch.get(2).path());
        Path file = output.resolve("demo/demo_items.json");
        for (int i = 0; i < 2; i++) {
            ArchiveWriter.write(output, batch, false, "BUFF");
            var lines = Files.readAllLines(file).stream()
                    .map(s -> new JsonParser().parse(s).getAsJsonObject()).toList();
            assertEquals(3, lines.size());
            assertTrue(lines.stream().anyMatch(o -> o.get("CreativeTabName").getAsString().equals("Lighting")));
            assertEquals(3, lines.stream().map(o -> o.get("registerName").getAsString()).distinct().count());
        }
    }

    @Test
    void itemTagsFollowRealStacksAfterMergeAndReload(@TempDir Path output) throws IOException {
        List<Target> targets = new ArrayList<>();
        targets.add(Target.item(new ResourceLocation("minecraft", "stone"), new ItemStack(Items.STONE)));
        DatapackItemExport.appendTargets(targets, Set.of("minecraft"),
                snapshot(Map.of("minecraft", List.of(new ItemStack(Items.STONE, 4)))));
        assertEquals(Target.ItemSource.BOTH, targets.get(0).itemSource);
        ItemStack variant = new ItemStack(Items.STONE);
        variant.getOrCreateTag().putInt("CustomModelData", 8);
        DatapackItemExport.appendTargets(targets, Set.of("demo"), snapshot(Map.of("demo", List.of(variant))));
        assertEquals(Target.ItemSource.DATAPACK, targets.get(1).itemSource);
        targets.add(item("lamp", lamp(1)));
        Map<ResourceLocation, Tag<Item>> tags = new HashMap<>();
        tags.put(new ResourceLocation("demo:stones"), Tag.fromSet(Set.of(Items.STONE)));
        tags.put(new ResourceLocation("demo:stone"), new Tag<Item>() {
            @Override
            public List<Item> getValues() {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean contains(Item item) {
                if (item == Items.LANTERN) throw new IllegalStateException();
                return item == Items.STONE;
            }
        });
        ItemTagIndex.populate(targets, TagCollection.of(tags));
        assertEquals("[]", targets.get(2).tags);
        ArchiveWriter.write(output, targets, false, "neutral");
        PreviewWriter.write(output, targets);
        String expected = "[demo:stone,demo:stones]";
        for (String ns : List.of("minecraft", "demo")) {
            Path dir = output.resolve(ns);
            String row = Files.readAllLines(dir.resolve(ns + "_items.json")).stream()
                    .filter(line -> line.contains("minecraft:stone")).findFirst().get();
            assertEquals(expected, new JsonParser().parse(row)
                    .getAsJsonObject().get("OredictList").getAsString());
            assertTrue(Files.readString(dir.resolve("preview.html")).contains(expected));
        }
        ItemTagIndex.populate(targets, TagCollection.empty());
        assertEquals("[]", targets.get(0).tags);
        assertEquals("[]", targets.get(1).tags);
        ItemTagIndex.populate(targets, null);
        assertEquals("[]", targets.get(0).tags);
    }

    @Test
    void mixedPreviewKeepsEntitiesAndBothItemSources(@TempDir Path output) throws IOException {
        Target blue = item("lamp_blue", lamp(11));
        blue.nameZh = "蓝灯";
        Target cat = Target.entity(new ResourceLocation("demo", "cat"), EntityType.CAT);
        cat.nameZh = "档案猫";
        List<Target> batch = new ArrayList<>(List.of(blue, cat));
        var pack = snapshot(Map.of("demo", List.of(lamp(11), lamp(12))));
        DatapackItemExport.appendTargets(batch, Set.of("demo"), pack);
        assertEquals(3, batch.size());
        batch.get(2).nameZh = "红灯";
        PreviewWriter.write(output, batch);
        String html = Files.readString(output.resolve("demo/preview.html"));
        assertTrue(html.contains("蓝灯"));
        assertTrue(html.contains("红灯"));
        assertTrue(html.contains("档案猫"));
    }

    @Test
    void namespaceIsolationAndIdCollision() {
        List<Target> targets = new ArrayList<>(List.of(item("dp1", lamp(11))));
        var pack = snapshot(Map.of("demo", List.of(lamp(12)), "another", List.of(lamp(11)),
                "unselected", List.of(lamp(10))));
        DatapackItemExport.appendTargets(targets, Set.of("demo", "another"), pack);
        assertEquals(3, targets.size());
        assertEquals(Set.of("demo:dp1", "demo:dp2", "another:dp1"),
                targets.stream().map(t -> t.id.toString()).collect(java.util.stream.Collectors.toSet()));
    }

    private static ExporterConfig config(Path output) {
        ExporterConfig config = new ExporterConfig();
        config.outputDir = output.toString();
        config.embedIcons = false;
        return config;
    }

    /** 模拟两个尺寸均已命中动图缓存，使整条收尾路径不依赖 OpenGL。 */
    private static Target animated() {
        Target t = item("lamp", lamp(11));
        assertFalse(t.hasIcon());
        for (int size : List.of(32, 128)) {
            t.animatedGifs.put(size, new byte[] { 'G', 'I', 'F', '8', '9', 'a' });
        }
        assertTrue(t.hasIcon());
        return t;
    }

    @Test
    void statusIdentifiesRegistryItemsAlsoFoundInPack(@TempDir Path output) throws IOException {
        var service = new ExportService();
        List<Target> batch = new ArrayList<>(List.of(animated()));
        DatapackItemExport.appendTargets(batch, Set.of("demo"), snapshot(Map.of("demo", List.of(lamp(11)))));
        assertNull(service.startBatch(new ExportRequest(ExportMode.FULL), batch, config(output)));
        service.onHudRender(null);
        var status = new JsonParser().parse(Files.readString(output.resolve("status.json"))).getAsJsonObject();
        assertEquals("DONE", status.get("state").getAsString());
        assertEquals(1, status.get("total").getAsInt());
        assertEquals("demo:lamp", status.getAsJsonArray("mergedDatapackItems").get(0).getAsString());
    }

    @Test
    void cancelledBatchPreservesPreviousArchiveAndPreview(@TempDir Path output) throws IOException {
        Path file = Files.createDirectories(output.resolve("demo")).resolve("demo_items.json");
        Path preview = file.resolveSibling("preview.html");
        Files.writeString(file, "old archive");
        Files.writeString(preview, "old preview");
        var service = new ExportService();
        var request = new ExportRequest(ExportMode.FULL);
        assertNull(service.startBatch(request, List.of(animated(), item("next", lamp(12))), config(output)));
        service.onHudRender(null);
        assertEquals(1, service.done());
        service.cancel();
        service.tick();
        assertFalse(service.isRunning());
        assertTrue(service.cancelled());
        var status = new JsonParser().parse(Files.readString(output.resolve("status.json"))).getAsJsonObject();
        assertEquals("FAILED", status.get("state").getAsString());
        assertTrue(status.get("cancelled").getAsBoolean());
        assertEquals(1, status.get("processed").getAsInt());
        assertEquals("old archive", Files.readString(file));
        assertEquals("old preview", Files.readString(preview));
        assertNull(service.startBatch(request, List.of(animated()), config(output)));
        assertFalse(service.cancelled());
        service.onHudRender(null);
        assertEquals("", service.error());
    }

    @Test
    void animatedOnlyExportAndEmbeddingPolicy(@TempDir Path output) throws IOException {
        var service = new ExportService();
        Files.writeString(output.resolve("failures.txt"), "previous run");
        for (var mode : List.of(ExportMode.FULL, ExportMode.JSON_ONLY)) {
            assertNull(service.startBatch(new ExportRequest(mode), List.of(animated()), config(output)));
            service.onHudRender(null);
            assertEquals("", service.error());
            assertEquals(0, service.failed());
            assertFalse(Files.exists(output.resolve("failures.txt")));
            assertTrue(Files.exists(output.resolve("demo/preview.html")));
            var json = new JsonParser().parse(Files.readString(output.resolve("demo/demo_items.json")))
                    .getAsJsonObject();
            assertEquals(mode == ExportMode.FULL, json.get("largeIcon").getAsString().isEmpty());
        }
    }

    @Test
    void onlyRequestedSizesAreWrittenForPackAndRegistryItems() {
        for (ExportMode mode : ExportMode.values()) {
            var request = new ExportRequest(mode);
            request.namespaces.add("demo");
            request.datapackNamespaces.add("demo");
            request.sizes.add(32);
            assertEquals(mode != ExportMode.JSON_ONLY, request.writesIcon(32));
            assertFalse(request.writesIcon(128));
        }
    }

    @Test
    void iconOnlyRequiresSizeAndNeverReplacesJson(@TempDir Path output) throws IOException {
        var service = new ExportService();
        for (var mode : List.of(ExportMode.ICONS_ONLY, ExportMode.SINGLE_ICON)) {
            var request = new ExportRequest(mode);
            assertNotNull(service.startBatch(request, List.of(animated()), config(output)));
            assertFalse(service.isRunning());
            request.sizes.add(32);
            assertNull(service.startBatch(request, List.of(animated()), config(output)));
            service.onHudRender(null);
            assertFalse(Files.exists(output.resolve("demo/demo_items.json")));
            assertEquals("", service.error());
        }
    }

    @Test
    void previewCountsAnimationAndShowsSignedFluidColor(@TempDir Path output) throws IOException {
        Target fluid = Target.fluid(new ResourceLocation("demo:brew"), Fluids.WATER);
        fluid.fluidTint = 0xFF224466;
        fluid.fluidVariant = "test_variant";
        fluid.animatedGifs.putAll(animated().animatedGifs);
        PreviewWriter.write(output, List.of(fluid));
        String html = Files.readString(output.resolve("demo/preview.html"));
        assertTrue(html.contains("图标 1/1"));
        assertTrue(html.contains("颜色 #224466"));
        assertTrue(html.contains("test_variant"));
        assertFalse(html.contains("__CARDS__"));
        assertTrue(html.contains("&quot;Icon&quot;: &quot;&lt;gif "));
        ArchiveWriter.write(output, List.of(fluid), true, "BUFF");
        var row = new JsonParser().parse(Files.readString(output.resolve("demo/demo_fluids.json"))).getAsJsonObject();
        assertEquals(0xFF224466, row.get("color").getAsInt());
        assertFalse(row.get("Icon").getAsString().isEmpty());
    }

    @Test
    void resumeRejectsBrokenAnimationAndKeepsGoodPng(@TempDir Path output) throws IOException {
        Path dir = Files.createDirectories(output.resolve("demo/icons"));
        for (int size : new int[]{32, 128}) {
            var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            for (int y=0; y<size; y++) for (int x=0; x<size; x++) image.setRGB(x, y, 0xFF2277BB);
            Files.write(dir.resolve("lamp_" + size + ".png"), ImageUtil.png(image));
            Files.write(dir.resolve("lamp_" + size + ".webp"), new byte[0]);
            Files.writeString(dir.resolve("lamp_" + size + ".gif"), "GIF89a");
        }
        var config = config(output);
        config.resume = true;
        var service = new ExportService();
        var request = new ExportRequest(ExportMode.FULL);
        request.sizes.addAll(Set.of(32, 128));
        Target target = item("lamp", lamp(11));
        assertNull(service.startBatch(request, List.of(target), config));
        var event = new JsonParser().parse(Files.readString(output.resolve("events.jsonl"))).getAsJsonObject();
        assertEquals("resume", event.get("event").getAsString());
        assertEquals(1, event.get("reusedTargets").getAsInt());
        assertTrue(target.animatedGifs.isEmpty());
        assertTrue(target.icons.isEmpty(), "续跑不应保留解码像素");
        for (int size : request.sizes) {
            assertTrue(target.hasPng(size));
            assertArrayEquals(Files.readAllBytes(dir.resolve("lamp_" + size + ".png")), target.iconBytes(size));
        }
        assertTrue(Files.isRegularFile(dir.resolve("lamp_32.png")));
        service.onHudRender(null);
        assertFalse(service.isRunning());
        assertEquals(0, service.failed());
        assertEquals(1, service.total());
        assertEquals(1, service.done());
        assertEquals(1.0, service.progressFraction());
    }

    @Test
    void archivePreservesArrayFormatAndStableOrdering(@TempDir Path output) throws IOException {
        Target a = Target.effect(new ResourceLocation("demo:a"), null);
        Target b = Target.effect(new ResourceLocation("demo:b"), null);
        ArchiveWriter.write(output, List.of(b, a), false, "DEBUFF");
        var array = new JsonParser().parse(Files.readString(output.resolve("demo/demo_effects.json"))).getAsJsonArray();
        assertEquals(2, array.size());
        var first = array.get(0).getAsJsonObject();
        assertEquals("demo:a", first.get("registerName").getAsString());
        assertEquals("DEBUFF", first.get("category").getAsString());
        assertTrue(first.has("exporterVersion"));
        assertFalse(first.has("kind"));
    }

    @Test
    void iconNamesSeparateKindsPathsAndFluidVariants() {
        var egg = item("egg", new ItemStack(Items.EGG));
        var entity = Target.entity(egg.id, EntityType.EGG);
        var flat = item("dust_iron", lamp(1));
        var nested = item("dust/iron", lamp(2));
        var water = Target.fluid(new ResourceLocation("demo:water"), Fluids.WATER);
        var potion = Target.fluid(water.id, Fluids.WATER);
        potion.fluidVariant = "potion";
        potion.fluidTint = 0xFF112233;
        var still = item("water_still", lamp(3));
        var batch = List.of(entity, nested, potion, water, flat, egg, still);
        var names = new IconNames(batch);
        var reversed = new ArrayList<>(batch);
        java.util.Collections.reverse(reversed);
        var reverse = new IconNames(reversed);
        assertEquals(batch.size(), batch.stream().map(names::base).distinct().count());
        assertEquals("egg", names.base(egg));
        assertEquals("dust_iron", names.base(flat));
        assertEquals("water", names.base(water));
        assertFalse(names.canCleanStill(water));
        assertTrue(names.ambiguous(egg));
        assertFalse(names.ambiguous(still));
        for (Target t : batch) assertEquals(names.base(t), reverse.base(t));
    }

    @Test
    void spilledIconsRoundTripThroughBothWriters(@TempDir Path output) throws IOException {
        Target target = item("lamp", lamp(11));
        var image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xffabcdef);
        byte[] png = ImageUtil.png(image);
        byte[] animation = new byte[65537];
        new java.util.Random(1).nextBytes(animation);
        System.arraycopy("GIF89a".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, animation, 0, 6);
        try (var store = new BatchIconStore(output, 1)) {
            byte[] first = {1};
            assertSame(first, store.keep(first).read());
            target.rememberPng(128, image, store.keep(png));
            target.rememberAnimation(32, store.keep(animation));
            try (var files = Files.list(output)) {
                assertEquals(1, files.count());
            }
            ArchiveWriter.write(output, List.of(target), true, "BUFF");
            PreviewWriter.write(output, List.of(target));
            String json = Files.readString(output.resolve("demo/demo_items.json"));
            String html = Files.readString(output.resolve("demo/preview.html"));
            for (byte[] bytes : List.of(png, animation)) {
                String encoded = java.util.Base64.getEncoder().encodeToString(bytes);
                assertTrue(json.contains(encoded));
                assertTrue(html.contains(encoded));
                assertTrue(html.contains(encoded.length() + " chars"));
            }
        }
        try (var files = Files.list(output)) {
            assertTrue(files.noneMatch(path -> path.toString().endsWith(".tmp")));
        }
    }

    @Test
    void onlyStandaloneIconsSkipUnselectedSizes() {
        for (var mode : ExportMode.values()) {
            var request = new ExportRequest(mode);
            request.sizes.add(32);
            assertTrue(request.needsIcon(32));
            assertEquals(mode == ExportMode.FULL || mode == ExportMode.JSON_ONLY, request.needsIcon(128));
        }
    }

    @Test
    void onlyNewSearchVariantsNeedDistinctIcons() {
        var base = item("lamp", new ItemStack(Items.LANTERN));
        var same = item("lamp_1", lamp(1));
        var different = item("lamp_2", lamp(2));
        var repeat = item("lamp_3", lamp(3));
        var merged = item("lamp_4", lamp(4));
        var classified = item("lamp_5", lamp(5));
        var missing = item("lamp_6", lamp(6));
        same.searchVariant = different.searchVariant = repeat.searchVariant = merged.searchVariant = missing.searchVariant = true;
        merged.itemSource = Target.ItemSource.BOTH;
        var batch = List.of(base, classified, same, different, repeat, merged, missing);
        for (Target target : batch) {
            target.icons.put(32, new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB));
            if (target == missing) continue;
            BufferedImage icon = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
            icon.setRGB(64, 64, target == different || target == repeat ? 0xffff0000 : 0xff0000ff);
            target.icons.put(128, icon);
        }
        var filter = new ItemVariantFilter(batch, new ExportRequest(ExportMode.FULL));
        batch.forEach(filter::accept);
        assertEquals(List.of(base, classified, different, merged), filter.retained(batch));
        assertEquals("minecraft:lantern", PreviewWriter.giveName(base.stack));
        assertNull(base.stack.getTag());
        assertEquals("minecraft:lantern" + different.stack.getTag(), PreviewWriter.giveName(different.stack));
    }

    @Test
    void searchIconsRespectRequestedSizesAndExplicitSelection() {
        var base = animated();
        var extra = item("lamp_alt", lamp(12));
        extra.searchVariant = true;
        extra.animatedGifs.put(32, base.animatedGifs.get(32).clone());
        extra.animatedGifs.put(128, new byte[] {'G', 'I', 'F', '8', '9', 'a', 1});
        var batch = List.of(base, extra);
        var request = new ExportRequest(ExportMode.ICONS_ONLY);
        request.sizes.add(32);
        var small = new ItemVariantFilter(batch, request);
        batch.forEach(small::accept);
        assertEquals(List.of(base), small.retained(batch));

        request.sizes.add(128);
        var both = new ItemVariantFilter(batch, request);
        batch.forEach(both::accept);
        assertEquals(batch, both.retained(batch));

        var single = new ExportRequest(ExportMode.SINGLE_ICON);
        single.sizes.add(32);
        var selected = new ItemVariantFilter(List.of(extra), single);
        assertFalse(selected.candidate(extra));
        assertTrue(selected.accept(extra));
    }

    @Test
    void batchWritesOnlyDistinctNbtVariants(@TempDir Path output) throws IOException {
        var base = item("lamp", new ItemStack(Items.LANTERN));
        var note = item("lamp_note", new ItemStack(Items.LANTERN));
        note.stack.getOrCreateTag().putString("Note", "same icon");
        var changed = item("lamp_alt", lamp(7));
        note.searchVariant = changed.searchVariant = true;
        var batch = List.of(base, note, changed);
        for (var target : batch) {
            for (int size : List.of(32, 128)) {
                var icon = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
                icon.setRGB(0, 0, target == changed ? 0xff00ff00 : 0xff0000ff);
                target.icons.put(size, icon);
            }
        }
        var service = new ExportService();
        var request = new ExportRequest(ExportMode.FULL);
        request.sizes.add(32);
        assertNull(service.startBatch(request, batch, config(output)));
        for (var ignored : batch) service.onHudRender(null);
        assertEquals("", service.error());
        assertEquals(2, service.total());
        assertFalse(Files.exists(output.resolve("demo/icons/lamp_note_32.png")));
        assertTrue(Files.exists(output.resolve("demo/icons/lamp_alt_32.png")));
        assertFalse(Files.exists(output.resolve("demo/icons/lamp_alt_128.png")));
        var rows = Files.readAllLines(output.resolve("demo/demo_items.json"));
        assertEquals(2, rows.size());
        var names = new java.util.HashSet<String>();
        rows.forEach(row -> names.add(new JsonParser().parse(row).getAsJsonObject().get("registerName").getAsString()));
        assertEquals(Set.of("minecraft:lantern", "minecraft:lantern" + changed.stack.getTag()), names);
    }
}
