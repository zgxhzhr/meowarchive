package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonObject;

/**
 * 类别画面上的一个槽位。坐标来自绘制拦截，不靠背景图反推。
 *
 * <p>槽位是**独立单元**：它自己带着"格子里是什么"（物品注册名、显示名、数量）。
 * 图标见 inputs/outputs 的 icon32。
 *
 * <p>1.18.2 用 record；1.16.5 是 Java 8，改成普通类，访问器名字保持一致。
 */
public final class RecipeSlot {
    public static final String ROLE_INPUT = "INPUT";
    public static final String ROLE_OUTPUT = "OUTPUT";
    public static final String ROLE_CATALYST = "CATALYST";
    public static final String ROLE_RENDER_ONLY = "RENDER_ONLY";

    private final String role;
    private final int index;
    private final int x;
    private final int y;
    private final int width;
    private final int height;
    private final String item;
    private final String name;
    private final int count;

    public RecipeSlot(String role, int index, int x, int y, int width, int height,
                      String item, String name, int count) {
        this.role = role;
        this.index = index;
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.item = item;
        this.name = name;
        this.count = count;
    }

    /** 兼容旧调用：只有几何信息，不含物品。 */
    public RecipeSlot(String role, int index, int x, int y, int width, int height) {
        this(role, index, x, y, width, height, null, null, 1);
    }

    public String role() {
        return role;
    }

    public int index() {
        return index;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public String item() {
        return item;
    }

    public String name() {
        return name;
    }

    public int count() {
        return count;
    }

    public boolean hasItem() {
        return item != null && !item.trim().isEmpty();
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
            if (name != null && !name.trim().isEmpty()) {
                o.addProperty("name", name);
            }
            if (count > 1) {
                o.addProperty("count", count);
            }
        }
        return o;
    }
}
