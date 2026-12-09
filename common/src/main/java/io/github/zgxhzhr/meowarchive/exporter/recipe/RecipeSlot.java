package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonObject;

/**
 * 类别画面上的一个槽位。坐标来自绘制拦截，不靠背景图反推。
 *
 * <p>槽位是**独立单元**：它自己带着"格子里是什么"（物品注册名、显示名、数量、图标）。
 * 预览页按槽位逐格贴图，因此对齐是构造出来的，不依赖按 index 再去别的列表里关联。
 */
public record RecipeSlot(String role, int index, int x, int y, int width, int height,
                         String item, String name, int count, String icon) {

    public static final String ROLE_INPUT = "INPUT";
    public static final String ROLE_OUTPUT = "OUTPUT";
    public static final String ROLE_CATALYST = "CATALYST";
    public static final String ROLE_RENDER_ONLY = "RENDER_ONLY";

    /** 兼容旧调用：只有几何信息，不含物品。 */
    public RecipeSlot(String role, int index, int x, int y, int width, int height) {
        this(role, index, x, y, width, height, null, null, 1, null);
    }

    public boolean hasItem() {
        return item != null && !item.isBlank();
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("role", role);
        o.addProperty("index", index);
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("w", width);
        o.addProperty("h", height);
        if (hasItem()) {
            o.addProperty("item", item);
            if (name != null && !name.isBlank()) {
                o.addProperty("name", name);
            }
            if (count > 1) {
                o.addProperty("count", count);
            }
        }
        if (icon != null && !icon.isBlank()) {
            o.addProperty("icon", icon);
        }
        return o;
    }
}
