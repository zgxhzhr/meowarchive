package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.world.item.Item;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 仅检查搜索页补充的候选。保留原有注册表、分类页和数据包中可能同图但用途不同的物品。 */
final class ItemVariantFilter {
    private final Map<Item, Set<String>> visuals = new HashMap<>();
    private final Set<Target> skipped = new HashSet<>();
    private final List<Integer> sizes;
    private final boolean singleIcon;

    ItemVariantFilter(List<Target> targets, ExportRequest request) {
        singleIcon = request.mode == ExportMode.SINGLE_ICON;
        sizes = List.of(32, 128).stream().filter(request::needsIcon).toList();
        for (Target t : targets) {
            if (candidate(t)) visuals.computeIfAbsent(t.stack.getItem(), ignored -> new HashSet<>());
        }
    }

    /** 手动指定的单图导出没有同组基准，直接保留用户选择。 */
    boolean candidate(Target t) {
        return !singleIcon && t.searchVariant && t.kind == Target.Kind.ITEM
                && t.itemSource == Target.ItemSource.REGISTRY;
    }

    boolean compares(Target t) {
        return t.kind == Target.Kind.ITEM && visuals.containsKey(t.stack.getItem());
    }

    // 扫描器按物品先给出基础栈和分类页条目，最后才给出搜索页候选。
    boolean accept(Target t) {
        if (!compares(t)) return true;
        var seen = visuals.get(t.stack.getItem());
        var icon = fingerprint(t);
        if (!candidate(t)) {
            if (icon != null) seen.add(icon);
            return true;
        }
        if (icon != null && !seen.isEmpty() && !seen.contains(icon)
                && PreviewWriter.giveName(t.stack).contains("[")) {
            seen.add(icon);
            return true;
        }
        skipped.add(t);
        return false;
    }

    List<Target> retained(List<Target> targets) {
        return skipped.isEmpty() ? targets : targets.stream().filter(t -> !skipped.contains(t)).toList();
    }

    private String fingerprint(Target t) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (int size : sizes) {
                byte[] icon = t.iconBytes(size);
                if (icon == null || icon.length == 0) return null;
                digest.update((byte) size);
                digest.update((byte) (t.hasAnimation(size) ? 1 : 0));
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(icon.length).array());
                digest.update(icon);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
