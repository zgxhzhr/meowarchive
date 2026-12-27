package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.item.Item;
import net.minecraft.tags.Tag;
import net.minecraft.tags.TagCollection;
import net.minecraft.util.ResourceLocation;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 注册表扫描和数据包物品合并完成后，按本批次的真实物品栈反查世界物品标签。
 * 同一物品的不同 NBT 变体（含数据包条目）共享同一组排序后的完整标签 ID。
 */
final class ItemTagIndex {
    private ItemTagIndex() {}

    static void populate(List<Target> batch, TagCollection<Item> tags) {
        Map<Item, Set<String>> names = new IdentityHashMap<>();
        for (Target target : batch) {
            if (target.kind == Target.Kind.ITEM && target.stack != null && !target.stack.isEmpty()) {
                names.computeIfAbsent(target.stack.getItem(), ignored -> new TreeSet<>());
            }
        }
        if (names.isEmpty()) {
            return;
        }
        if (tags == null) {
            // 标签表尚未同步时保留条目原值，不把未知状态写成错误标签。
            ExporterLog.LOG.warn("当前世界的物品标签表尚未加载，跳过物品标签读取");
            return;
        }
        Map<ResourceLocation, Tag<Item>> all;
        try {
            all = tags.getTagMap();
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.warn("读取物品标签表失败，OredictList 保持原值", e);
            return;
        }
        if (all == null || all.isEmpty()) {
            ExporterLog.LOG.warn("当前世界的物品标签表为空，请检查数据包和标签同步状态");
            for (Target target : batch) {
                if (target.kind == Target.Kind.ITEM && target.stack != null && !target.stack.isEmpty()) {
                    target.tags = "[]";
                }
            }
            return;
        }
        for (Map.Entry<ResourceLocation, Tag<Item>> entry : all.entrySet()) {
            ResourceLocation location = entry.getKey();
            Tag<Item> tag = entry.getValue();
            if (location == null || tag == null) {
                continue;
            }
            String id = location.toString();
            try {
                for (Item item : tag.getAllElements()) {
                    Set<String> found = names.get(item);
                    if (found != null) {
                        found.add(id);
                    }
                }
            } catch (RuntimeException | LinkageError failure) {
                // 部分自定义标签只支持 contains。一个损坏的标签不能清空其余标签。
                int failed = 0;
                for (Map.Entry<Item, Set<String>> item : names.entrySet()) {
                    try {
                        if (tag.contains(item.getKey())) {
                            item.getValue().add(id);
                        }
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
            if (target.kind == Target.Kind.ITEM && target.stack != null && !target.stack.isEmpty()) {
                target.tags = formatted.get(target.stack.getItem());
            }
        }
    }
}
