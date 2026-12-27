package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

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
 * 仅检查搜索页补充的候选。保留原有注册表、分类页中可能同图但用途不同的物品。
 * 旧版没有数据包/合并来源，因此只按物品分组比较真实图标编码。
 */
final class ItemVariantFilter {
    private final Map<Item, Set<String>> visuals = new HashMap<>();
    private final Set<Target> skipped = new HashSet<>();
    private final List<Integer> sizes;
    private final boolean singleIcon;

    ItemVariantFilter(List<Target> targets, ExportRequest request) {
        singleIcon = request.mode == ExportMode.SINGLE_ICON;
        List<Integer> requested = new ArrayList<>();
        for (int size : new int[]{32, 128}) {
            if (request.needsIcon(size)) {
                requested.add(size);
            }
        }
        sizes = requested;
        for (Target t : targets) {
            if (candidate(t) && !visuals.containsKey(t.stack.getItem())) {
                visuals.put(t.stack.getItem(), new HashSet<String>());
            }
        }
    }

    boolean candidate(Target t) {
        return !singleIcon && t.searchVariant && t.kind == Target.Kind.ITEM;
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
        // 只保留带真实 NBT、且所有请求尺寸的完整编码都与同组已有图标不同的候选。
        if (icon != null && !seen.isEmpty() && !seen.contains(icon) && hasVariantTag(t.stack)) {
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

    /** 变体编码可用的判断：1.7.10–1.12.2 用 NBT 标记，空 NBT 不算变体。 */
    private static boolean hasVariantTag(ItemStack stack) {
        if (stack == null) return false;
        NBTTagCompound tag = stack.getTagCompound();
        return tag != null && !tag.hasNoTags();
    }

    private String fingerprint(Target t) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (int i = 0; i < sizes.size(); i++) {
                int size = sizes.get(i);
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

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
