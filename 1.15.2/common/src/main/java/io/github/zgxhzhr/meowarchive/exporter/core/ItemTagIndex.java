package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagCollection;
import net.minecraft.world.item.Item;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** 合并数据包条目后，按本批次的真实物品反查世界标签。不同 NBT 变体共享结果。 */
final class ItemTagIndex {
    private ItemTagIndex() {}

    static void populate(List<Target> batch, TagCollection<Item> tags) {
        Map<Item, Set<String>> names = new IdentityHashMap<>();
        for (Target target : batch) {
            if (target.kind == Target.Kind.ITEM) {
                names.computeIfAbsent(target.stack.getItem(), ignored -> new TreeSet<>());
            }
        }
        if (names.isEmpty()) return;
        if (tags == null) {
            ExporterLog.LOG.warn("当前世界的物品标签表不可用，保留空标签列表");
            return;
        }
        Map<ResourceLocation, net.minecraft.tags.Tag<Item>> all = tags.getAllTags();
        if (all == null) {
            ExporterLog.LOG.warn("当前世界的物品标签表不可用，请检查数据包和标签同步状态");
            return;
        }
        if (all.isEmpty()) {
            ExporterLog.LOG.warn("当前世界的物品标签表为空，请检查数据包和标签同步状态");
        }
        for (Map.Entry<ResourceLocation, net.minecraft.tags.Tag<Item>> entry : all.entrySet()) {
            String id = entry.getKey().toString();
            net.minecraft.tags.Tag<Item> tag = entry.getValue();
            try {
                for (Item item : tag.getValues()) {
                    Set<String> found = names.get(item);
                    if (found != null) found.add(id);
                }
            } catch (RuntimeException | LinkageError failure) {
                // 部分自定义标签只支持 contains。一个损坏的标签不能清空其余标签。
                int failed = 0;
                for (Map.Entry<Item, Set<String>> item : names.entrySet()) {
                    try {
                        if (tag.contains(item.getKey())) item.getValue().add(id);
                    } catch (RuntimeException | LinkageError ignored) {
                        failed++;
                    }
                }
                ExporterLog.LOG.warn("无法枚举物品标签 {}，改为逐项匹配后仍有 {} 个物品读取失败", id, failed, failure);
            }
        }
        Map<Item, String> formatted = new IdentityHashMap<>();
        names.forEach((item, ids) -> formatted.put(item, "[" + String.join(",", ids) + "]"));
        for (Target target : batch) {
            if (target.kind == Target.Kind.ITEM) target.tags = formatted.get(target.stack.getItem());
        }
    }
}
