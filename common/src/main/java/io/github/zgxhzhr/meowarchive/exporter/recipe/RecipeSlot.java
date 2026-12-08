package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonObject;

/**
 * 类别画面上的一个槽位。坐标来自绘制拦截，不靠背景图反推。
 */
public record RecipeSlot(String role, int index, int x, int y, int width, int height) {
    public static final String ROLE_INPUT = "INPUT";
    public static final String ROLE_OUTPUT = "OUTPUT";
    public static final String ROLE_CATALYST = "CATALYST";
    public static final String ROLE_RENDER_ONLY = "RENDER_ONLY";

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("role", role);
        o.addProperty("index", index);
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("w", width);
        o.addProperty("h", height);
        return o;
    }
}
