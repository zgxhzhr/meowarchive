package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonObject;

/**
 * 资产表里的一行：一张背景图或一张物品图。字段见 docs/recipe-export.md §4.5。
 *
 * <p>1.18.2 用 record；1.16.5 是 Java 8，改成普通类，访问器名字保持一致。
 */
public final class RecipeAsset {
    public static final String TYPE_BACKGROUND = "background";
    public static final String TYPE_ICON = "icon";
    public static final String FORMAT_PNG = "png";

    private final String key;
    private final String type;
    private final int width;
    private final int height;
    private final String base64;
    private final String file;

    public RecipeAsset(String key, String type, int width, int height, String base64, String file) {
        this.key = key;
        this.type = type;
        this.width = width;
        this.height = height;
        this.base64 = base64;
        this.file = file;
    }

    /** 内存版本（未落盘）。 */
    public RecipeAsset(String key, String type, int width, int height, String base64) {
        this(key, type, width, height, base64, null);
    }

    public String key() {
        return key;
    }

    public String type() {
        return type;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public String base64() {
        return base64;
    }

    public String file() {
        return file;
    }

    public boolean samePayload(RecipeAsset other) {
        return other != null
                && width == other.width
                && height == other.height
                && java.util.Objects.equals(base64, other.base64);
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("kind", "asset");
        o.addProperty("key", key);
        o.addProperty("type", type);
        o.addProperty("format", FORMAT_PNG);
        o.addProperty("w", width);
        o.addProperty("h", height);
        o.addProperty("image", base64 == null ? "" : base64);
        return o;
    }
}
