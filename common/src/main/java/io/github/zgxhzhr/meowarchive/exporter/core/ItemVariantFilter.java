package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.world.item.Item;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 仅检查搜索页补充的候选。保留原有注册表、分类页和数据包中可能同图但用途不同的物品。
 *
 * <p>1.14.4～1.16.5 的 Java 8 兼容实现：不依赖 {@code HexFormat}/{@code Stream.toList}。
 */
final class ItemVariantFilter {
    private final Map<Item, Set<String>> visuals = new HashMap<>();
    private final Set<Target> skipped = new HashSet<>();
    private final List<Integer> sizes;
    private final boolean singleIcon;

    ItemVariantFilter(List<Target> targets, ExportRequest request) {
        singleIcon = request.mode == ExportMode.SINGLE_ICON;
        sizes = new ArrayList<>();
        for (int size : new int[]{32, 128}) {
            if (request.needsIcon(size)) sizes.add(size);
        }
        for (Target t : targets) {
            if (candidate(t)) visuals.computeIfAbsent(t.stack.getItem(), ignored -> new HashSet<>());
        }
    }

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
        Set<String> seen = visuals.get(t.stack.getItem());
        String icon = fingerprint(t);
        if (!candidate(t)) {
            if (icon != null) seen.add(icon);
            return true;
        }
        if (icon != null && !seen.isEmpty() && !seen.contains(icon) && t.stack.hasTag()) {
            seen.add(icon);
            return true;
        }
        skipped.add(t);
        return false;
    }

    List<Target> retained(List<Target> targets) {
        if (skipped.isEmpty()) return targets;
        List<Target> out = new ArrayList<>(targets.size());
        for (Target t : targets) {
            if (!skipped.contains(t)) out.add(t);
        }
        return out;
    }

    private String fingerprint(Target t) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (int size : sizes) {
                byte[] icon = t.iconBytes(size);
                if (icon == null || icon.length == 0) return null;
                digest.update((byte) size);
                digest.update((byte) (t.hasAnimation(size) ? 1 : 0));
                digest.update(ByteBuffer.allocate(4).putInt(icon.length).array());
                digest.update(icon);
            }
            return hex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** 与 {@code HexFormat.of().formatHex} 一致的小写十六进制编码。 */
    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
