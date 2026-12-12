package io.github.zgxhzhr.meowarchive.exporter.recipe;

/**
 * 资产键的构造规则。背景与物品图用两种不同的键，见 docs/recipe-export.md §4.5：
 * 背景按捕获字节的哈希，物品图按物品身份 + 尺寸。
 */
public final class AssetKeys {
    private AssetKeys() {
    }

    /**
     * 背景键：{@code bg:<sha256 前 16 位>}。
     * 同一个哈希代表字节完全一致的同一张图，因此可以安全去重。
     */
    public static String background(String sha256Hex) {
        String h = sha256Hex == null ? "" : sha256Hex;
        if (h.length() > 16) {
            h = h.substring(0, 16);
        }
        return "bg:" + h.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 物品图键：{@code icon:<内容 sha256 前 16 位>}。
     *
     * <p>按渲染出来的 PNG 字节定键，而不是按物品身份。实测同一物品因运行时
     * NBT 差异会算出大量不同的身份键，却渲染出完全相同的图；内容哈希天然
     * 去重，也与背景图保持一致。
     */
    public static String iconContent(String sha256Hex) {
        String h = sha256Hex == null ? "" : sha256Hex;
        if (h.length() > 16) {
            h = h.substring(0, 16);
        }
        return "icon:" + h.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 物品图键：{@code icon:<ns:path>@<size>}。
     * 带 NBT 时追加变体哈希：{@code icon:<ns:path>#<hash>@<size>}。
     */
    public static String icon(String itemId, int size) {
        return "icon:" + itemId + "@" + size;
    }

    public static String icon(String itemId, String componentHash, int size) {
        if (componentHash == null || componentHash.isBlank()) {
            return icon(itemId, size);
        }
        return "icon:" + itemId + "#" + componentHash + "@" + size;
    }

    /** 从键里取尺寸，取不到返回 0。 */
    public static int sizeOf(String key) {
        if (key == null) {
            return 0;
        }
        int at = key.lastIndexOf('@');
        if (at < 0 || at == key.length() - 1) {
            return 0;
        }
        try {
            return Integer.parseInt(key.substring(at + 1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
