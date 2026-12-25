package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonObject;

/**
 * 资产表里的一行：一张背景图或一张物品图。字段见 docs/recipe-export.md §4.5。
 */
public record RecipeAsset(String key, String type, int width, int height, String base64,
        String file) {

    /** 内存版本（未落盘）。 */
    public RecipeAsset(String key, String type, int width, int height, String base64) {
        this(key, type, width, height, base64, null);
    }
    public static final String TYPE_BACKGROUND = "background";
    public static final String TYPE_ICON = "icon";
    public static final String FORMAT_PNG = "png";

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
