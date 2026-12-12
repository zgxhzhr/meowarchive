package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonObject;

/**
 * 类别自己画上去的一段文字（「20%」「EU/t」「温度」）。只有绘制拦截才拿得到。
 */
public final class RecipeText {
    private final String text;
    private final int x;
    private final int y;

    public RecipeText(String text, int x, int y) {
        this.text = text;
        this.x = x;
        this.y = y;
    }

    public String text() {
        return text;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("text", text);
        o.addProperty("x", x);
        o.addProperty("y", y);
        return o;
    }
}
