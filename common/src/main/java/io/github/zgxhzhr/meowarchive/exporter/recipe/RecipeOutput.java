package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonObject;

/**
 * 一条产出。**只写具体注册名，不接受矿物词典**；标签输出由上游展开成多条并标
 * {@code expandedFromTag}，见 docs/recipe-export.md §4.6。
 */
public final class RecipeOutput {
    public String registerName = "";
    public String name = "";
    public String englishName = "";
    public int count = 1;
    /** 流体产出：流体 id 与数量（mB）；非流体产出时为空。 */
    public String fluid = "";
    public int amount;
    public String chanceText = "";
    /** 产出概率 0-1；1 表示必然产出。 */
    public double chance = 1.0;
    /** 权重（与 chance 配合，0 表示未设置）。 */
    public double weight = 0;
    public String expandedFromTag = "";
    public String icon32 = "";

    /** 流体变体标识：数据组件 SNBT（药水即 potion_contents）。 */
    public String variant = "";

    public JsonObject toJson(Layout layout, AssetTable assets) {
        JsonObject o = new JsonObject();
        o.addProperty("registerName", registerName);
        o.addProperty("name", name);
        o.addProperty("englishName", englishName);
        o.addProperty("count", count);
        if (fluid != null && !fluid.isBlank()) {
            o.addProperty("fluid", fluid);
            o.addProperty("amount", amount);
        }
        if (chance != 1.0) {
            o.addProperty("chance", chance);
        }
        if (weight > 0) {
            o.addProperty("weight", weight);
        }
        if (chanceText != null && !chanceText.isBlank()) {
            o.addProperty("chanceText", chanceText);
        }
        if (expandedFromTag != null && !expandedFromTag.isBlank()) {
            o.addProperty("expandedFromTag", expandedFromTag);
        }
        RecipeJson.putRef(o, "icon32", icon32, layout, assets);
        if (variant != null && !variant.isBlank()) {
            o.addProperty("variant", variant);
        }
        return o;
    }
}

