package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.PatchedDataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class ItemExportTest {
    /** 26.2 起 ItemTags 不再暴露 SLABS 常量，但数据包里的 minecraft:slabs 物品标签仍然存在。 */
    private static final TagKey<Item> SLABS = TagKey.create(Registries.ITEM,
            Identifier.fromNamespaceAndPath("minecraft", "slabs"));

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // 26.x 的物品默认组件由数据包重载统一绑定，单元测试没有完整重载流程；
        // 这里只为本测试用到的物品绑定最小默认组件，使物品栈可构造且可产生移除标记。
        Items.LANTERN.builtInRegistryHolder().bindComponents(DataComponentMap.EMPTY);
        PatchedDataComponentMap swordDefaults = new PatchedDataComponentMap(DataComponentMap.EMPTY);
        swordDefaults.set(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
        Items.IRON_SWORD.builtInRegistryHolder().bindComponents(swordDefaults);
        Items.OAK_SLAB.builtInRegistryHolder().bindComponents(DataComponentMap.EMPTY);
    }

    private static Target item(String path) {
        return Target.item(Identifier.fromNamespaceAndPath("demo", path), ItemStack.EMPTY);
    }

    private static ItemStack lamp(int model) {
        ItemStack stack = new ItemStack(Items.LANTERN);
        CompoundTag tag = new CompoundTag();
        tag.putString("family", "lamp");
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(
                List.of((float) model), List.of(), List.of(), List.of()));
        return stack;
    }

    private static Target item(String path, ItemStack stack) {
        return Target.item(Identifier.fromNamespaceAndPath("demo", path), stack);
    }

    private static DatapackItemExport.Snapshot snapshot(Map<String, List<ItemStack>> items) {
        return new DatapackItemExport.Snapshot(List.copyOf(items.keySet()), Map.of(), items);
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
    void onlyRequestedSizesAreWrittenForPackAndRegistryItems() {
        for (ExportMode mode : ExportMode.values()) {
            var request = new ExportRequest(mode);
            request.sizes.add(32);
            assertTrue(request.needsIcon(32));
            assertEquals(mode == ExportMode.FULL || mode == ExportMode.JSON_ONLY, request.needsIcon(128));
            assertEquals(mode != ExportMode.JSON_ONLY, request.writesIcon(32));
            assertFalse(request.writesIcon(128));
        }
    }

    @Test
    void spilledIconsRoundTripThroughBothWriters(@TempDir Path output) throws IOException {
        Target target = item("lamp");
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
            assertTrue(target.hasIcon());
            assertTrue(target.hasPng(128));
            assertFalse(target.hasPng(32));
            assertTrue(target.hasAnimation(32));
            assertFalse(target.hasAnimation(128));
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
    void storedIconBytesAreReadableWithoutDecodedImages(@TempDir Path temp) throws IOException {
        var image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xffabcdef);
        byte[] png = ImageUtil.png(image);
        Target target = item("lamp");
        try (var store = new BatchIconStore(temp, 16)) {
            target.rememberPng(128, image, store.keep(png));
            assertTrue(target.hasPng(128));
            assertTrue(target.hasIcon());
            assertArrayEquals(png, target.iconBytes(128));
            assertEquals(0, target.largeColorCount());
            Target entity = Target.entity(Identifier.fromNamespaceAndPath("demo", "cat"), null);
            entity.rememberPng(128, image, store.keep(png));
            assertEquals(1, entity.largeColorCount());
            target.forgetStoredIcons();
            assertFalse(target.hasIcon());
            assertFalse(target.hasPng(128));
            assertNull(target.iconBytes(128));
        } finally {
            target.icons.clear();
            target.animatedGifs.clear();
        }
    }

    @Test
    void previewKeepsEmptyGiveName() {
        assertEquals("", PreviewWriter.giveName(ItemStack.EMPTY));
    }

    @Test
    void datapackVariantsKeepRealItemTagsInArchive(@TempDir Path output) throws IOException {
        // Bootstrap 已冻结内置注册表：bindTags 会触发 validateWrite 抛 "Registry is already frozen"，
        // 且不会刷新各 Holder 的标签集合；标签重载必须走公开的 prepareTagReload(...).apply()。
        MappedRegistry<Item> registry = (MappedRegistry<Item>) (Object) BuiltInRegistries.ITEM;
        Map<TagKey<Item>, List<Holder<Item>>> previous = new LinkedHashMap<>();
        registry.getTags().forEach(named -> previous.put(named.key(), named.stream().toList()));
        var slab = new ItemStack(Items.OAK_SLAB);
        slab.set(DataComponents.CUSTOM_NAME, Component.literal("Wind Moor Slab"));
        try {
            // 未加载标签（Bootstrap 后各持有者标签为空集合）时读取不抛异常，写出空列表。
            assertEquals("[]", item("plain", new ItemStack(Items.OAK_SLAB)).tags);
            // 持有者本身未绑定（key 已设、value 未设）时同样不抛异常，直接回落空列表。
            Holder.Reference<Item> unbound = Holder.Reference.createStandAlone(registry,
                    ResourceKey.create(Registries.ITEM,
                            Identifier.fromNamespaceAndPath("demo", "unbound_slab")));
            unbound.bindComponents(DataComponentMap.EMPTY);
            assertEquals("[]", Target.item(Identifier.fromNamespaceAndPath("demo", "unbound_slab"),
                    new ItemStack(unbound, 1)).tags);
            Holder<Item> holder = registry.wrapAsHolder(Items.OAK_SLAB);
            registry.prepareTagReload(new TagLoader.LoadResult<>(registry.key(),
                    Map.of(ItemTags.WOODEN_SLABS, List.of(holder), SLABS, List.of(holder)))).apply();
            assertEquals(Set.of(SLABS, ItemTags.WOODEN_SLABS),
                    new ItemStack(Items.OAK_SLAB).typeHolder().tags().collect(Collectors.toSet()));
            var batch = new ArrayList<Target>();
            batch.add(item("slab", slab.copy()));
            var pack = snapshot(Map.of("demo", List.of(slab), "other", List.of(slab)));
            DatapackItemExport.appendTargets(batch, Set.of("demo", "other"), pack);
            assertEquals(2, batch.size());
            assertEquals(Target.ItemSource.BOTH, batch.get(0).itemSource);
            assertEquals(Target.ItemSource.DATAPACK, batch.get(1).itemSource);
            String expected = "[minecraft:slabs,minecraft:wooden_slabs]";
            // 独立数据包条目（appendTargets 与 start(String) 的建表逻辑）同样从真实栈读取标签。
            assertEquals(expected, batch.get(1).tags);
            assertEquals(expected, Target.item(Identifier.fromNamespaceAndPath("other", "dp1"), slab).tags);
            assertEquals("[]", Target.item(Identifier.fromNamespaceAndPath("demo", "dp2"),
                    new ItemStack(Items.LANTERN)).tags);
            ArchiveWriter.write(output, batch, false, "BUFF");
            for (String ns : List.of("demo", "other")) {
                var file = output.resolve(ns).resolve(ns + "_items.json");
                var row = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                assertEquals(expected, row.get("OredictList").getAsString());
            }
        } finally {
            // 恢复测试前标签表并刷新各 Holder，避免影响其它测试。
            registry.prepareTagReload(new TagLoader.LoadResult<>(registry.key(), previous)).apply();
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
        assertTrue(base.stack.getComponentsPatch().isEmpty());
        assertTrue(PreviewWriter.giveName(different.stack).contains("minecraft:custom_model_data="),
                PreviewWriter.giveName(different.stack));
        assertTrue(PreviewWriter.giveName(different.stack).contains("minecraft:custom_data="),
                PreviewWriter.giveName(different.stack));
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
    void emptyComponentValuesAreNotRemovalFlags() {
        var stack = new ItemStack(Items.IRON_SWORD);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(new CompoundTag()));
        stack.remove(DataComponents.ATTRIBUTE_MODIFIERS);
        String name = PreviewWriter.giveName(stack);
        assertTrue(name.contains("minecraft:custom_data={}"), name);
        assertTrue(name.contains("!minecraft:attribute_modifiers"), name);
        assertFalse(name.contains("!minecraft:custom_data"), name);
        assertFalse(name.contains("minecraft:damage="), name);
    }

    @Test
    void batchWritesOnlyDistinctComponentVariants(@TempDir Path output) throws IOException {
        var base = item("lamp", new ItemStack(Items.LANTERN));
        var note = item("lamp_note", new ItemStack(Items.LANTERN));
        note.stack.set(DataComponents.CUSTOM_NAME, Component.literal("same icon"));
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
        var service = ExportService.get();
        var request = new ExportRequest(ExportMode.FULL);
        request.sizes.add(32);
        assertNull(service.startBatch(request, batch, config(output)));
        for (var ignored : batch) service.onHudRender(null);
        assertEquals("", service.error());
        assertEquals(2, service.total());
        try (var icons = Files.list(output.resolve("demo/icons"))) {
            // 基础条目与同图候选都不落盘；只有接受的搜索变体按请求尺寸写 32，128 未勾选不写。
            assertEquals(Set.of("lamp_alt_32.png"),
                    icons.map(path -> path.getFileName().toString())
                            .collect(java.util.stream.Collectors.toSet()));
        }
        var rows = Files.readAllLines(output.resolve("demo/demo_items.json"));
        assertEquals(2, rows.size());
        var names = new java.util.HashSet<String>();
        rows.forEach(row -> names.add(JsonParser.parseString(row).getAsJsonObject().get("registerName").getAsString()));
        assertEquals(Set.of("minecraft:lantern", PreviewWriter.giveName(changed.stack)), names);
    }
}
