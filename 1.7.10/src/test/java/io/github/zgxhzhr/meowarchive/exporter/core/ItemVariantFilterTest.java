package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ItemVariantFilterTest {
    private static Target item(Item item, String name, String tagValue, boolean search) {
        ItemStack stack = new ItemStack(item, 1, 0);
        if (tagValue != null) {
            NBTTagCompound tag = new NBTTagCompound();
            tag.setString("variant", tagValue);
            stack.setTagCompound(tag);
        }
        Target t = Target.item(new ResourceLocation("demo", name), stack);
        t.searchVariant = search;
        return t;
    }

    private static void icon(Target t, int size, int rgb) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                image.setRGB(x, y, rgb);
            }
        }
        t.icons.put(size, image);
    }

    private static ExportRequest request(ExportMode mode, int... sizes) {
        ExportRequest request = new ExportRequest(mode);
        for (int size : sizes) {
            request.sizes.add(size);
        }
        return request;
    }

    private static void acceptAll(ItemVariantFilter filter, List<Target> batch) {
        for (Target target : batch) {
            filter.accept(target);
        }
    }

    @Test
    void onlyNewSearchVariantsNeedDistinctIcons() {
        Item item = new Item();
        // base：无 NBT 基础栈；classified：非搜索来源（分类页）即使同图也保留
        Target base = item(item, "lamp", null, false);
        Target classified = item(item, "lamp_classified", "classified", false);
        Target same = item(item, "lamp_same", "same", true);
        Target different = item(item, "lamp_different", "different", true);
        Target repeat = item(item, "lamp_repeat", "repeat", true);
        Target missing = item(item, "lamp_missing", "missing", true);
        List<Target> batch = new ArrayList<>(Arrays.asList(base, classified, same, different, repeat, missing));
        for (Target target : batch) {
            icon(target, 32, 0xff0000ff);
            if (target == missing) {
                continue;
            }
            icon(target, 128, target == different || target == repeat ? 0xffff0000 : 0xff0000ff);
        }
        ItemVariantFilter filter = new ItemVariantFilter(batch, request(ExportMode.FULL));
        assertFalse(filter.candidate(base));
        assertFalse(filter.candidate(classified));
        assertTrue(filter.candidate(same));
        acceptAll(filter, batch);
        assertEquals(Arrays.asList(base, classified, different), filter.retained(batch));
        // 再次确认：缺席任何请求尺寸的候选不保留
        assertTrue(filter.retained(batch).stream().noneMatch(t -> t == missing));
    }

    @Test
    void searchIconsRespectRequestedSizesAndExplicitSelection() {
        Item item = new Item();
        byte[] gif32 = {'G', 'I', 'F', '8', '9', 'a', 1};
        byte[] gif128a = {'G', 'I', 'F', '8', '9', 'a', 2};
        byte[] gif128b = {'G', 'I', 'F', '8', '9', 'a', 3};
        Target base = item(item, "lamp", null, false);
        base.animatedGifs.put(32, gif32.clone());
        base.animatedGifs.put(128, gif128a.clone());
        Target extra = item(item, "lamp_alt", "alt", true);
        extra.animatedGifs.put(32, gif32.clone());
        extra.animatedGifs.put(128, gif128b.clone());
        List<Target> batch = Arrays.asList(base, extra);

        // 只导出 32：32 图标相同即视为同图，不保留候选
        ItemVariantFilter small = new ItemVariantFilter(batch, request(ExportMode.ICONS_ONLY, 32));
        acceptAll(small, batch);
        assertEquals(Arrays.asList(base), small.retained(batch));

        // 32+128 都导出：128 不同，保留候选
        ItemVariantFilter both = new ItemVariantFilter(batch, request(ExportMode.ICONS_ONLY, 32, 128));
        acceptAll(both, batch);
        assertEquals(batch, both.retained(batch));

        // 手动单图导出没有同组基准：直接保留用户选择
        ItemVariantFilter selected = new ItemVariantFilter(Arrays.asList(extra),
                request(ExportMode.SINGLE_ICON, 32, 128));
        assertFalse(selected.candidate(extra));
        assertFalse(selected.compares(extra));
        assertTrue(selected.accept(extra));
        assertSame(selected.retained(Arrays.asList(extra)).get(0), extra);
    }

    @Test
    void emptyNbtAndMissingIconsAreNotVariants() {
        Item item = new Item();
        Target base = item(item, "lamp", null, false);
        icon(base, 32, 0xff00ff00);
        icon(base, 128, 0xff00ff00);

        // 空 NBTTagCompound 不算带 NBT 变体
        Target emptyTag = item(item, "lamp_empty", null, true);
        emptyTag.stack.setTagCompound(new NBTTagCompound());
        icon(emptyTag, 32, 0xffff0000);
        icon(emptyTag, 128, 0xffff0000);
        // 真实 NBT + 不同图标：保留
        Target realTag = item(item, "lamp_real", "real", true);
        icon(realTag, 32, 0xff0000ff);
        icon(realTag, 128, 0xff0000ff);
        // 真实 NBT 但缺 128 图标：无法比较完整编码，不保留
        Target missing128 = item(item, "lamp_missing", "missing", true);
        icon(missing128, 32, 0xff00ffff);

        List<Target> batch = new ArrayList<>(Arrays.asList(base, emptyTag, realTag, missing128));
        ItemVariantFilter filter = new ItemVariantFilter(batch, request(ExportMode.FULL));
        acceptAll(filter, batch);
        assertEquals(Arrays.asList(base, realTag), filter.retained(batch));
    }

    @Test
    void itemsWithoutSearchCandidatesAreNotCompared() {
        Item item = new Item();
        Target base = item(item, "lamp", null, false);
        Target classified = item(item, "lamp_classified", "c", false);
        icon(base, 32, 0xff111111);
        icon(base, 128, 0xff111111);
        icon(classified, 32, 0xff111111);
        icon(classified, 128, 0xff111111);
        List<Target> batch = Arrays.asList(base, classified);
        ItemVariantFilter filter = new ItemVariantFilter(batch, request(ExportMode.FULL));
        assertFalse(filter.compares(base));
        assertFalse(filter.compares(classified));
        assertTrue(filter.accept(base));
        assertTrue(filter.accept(classified));
        assertSame(batch, filter.retained(batch));
    }
}
