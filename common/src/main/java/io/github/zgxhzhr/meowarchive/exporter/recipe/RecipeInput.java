package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条输入。字段按 {@code kind} 分型，见 docs/recipe-export.md §4.6。
 *
 * <p>注意 {@code itemTags} 与 {@code tag} 是两个不同的东西：
 * 前者是「这个物品自身带哪些标签」，后者是「这个槽位接受整个标签」。
 */
public final class RecipeInput {
    public static final String KIND_ITEM = "item";
    public static final String KIND_TAG = "tag";
    public static final String KIND_ANY = "any";
    public static final String KIND_FLUID = "fluid";
    public static final String KIND_ENERGY = "energy";

    /** 指向 {@link RecipeSlot#index}；-1 表示未定位（会从输出里省略）。 */
    public int slot = -1;
    public String kind = KIND_ITEM;

    public String registerName = "";
    public String name = "";
    public String englishName = "";
    public int count = 1;
    /** 该物品自身携带的标签，纯元数据。 */
    public final List<String> itemTags = new ArrayList<>();

    /** 仅 {@code tag}/{@code any}：标签名或候选列表。 */
    public String tag = "";
    public final List<String> candidates = new ArrayList<>();

    /** 仅 {@code fluid}：流体 id 与数量（mB）。 */
    public String fluid = "";
    public int amount;

    /** 仅 {@code energy}：量纲与原值；单位不猜，空串表示未知。 */
    public String unit = "";

    public String icon32 = "";

    /** 流体变体标识：数据组件的 SNBT（如药水的 potion_contents）。 */
    public String variant = "";

    public JsonObject toJson(Layout layout, AssetTable assets) {
        JsonObject o = new JsonObject();
        if (slot >= 0) {
            o.addProperty("slot", slot);
        }
        o.addProperty("kind", kind);
        switch (kind) {
            case KIND_TAG -> {
                o.addProperty("tag", tag);
                o.addProperty("count", count);
                putCandidates(o);
            }
            case KIND_ANY -> {
                o.addProperty("count", count);
                putCandidates(o);
            }
            case KIND_FLUID -> {
                o.addProperty("fluid", fluid);
                o.addProperty("amount", amount);
            }
            case KIND_ENERGY -> {
                o.addProperty("amount", amount);
                o.addProperty("unit", unit == null ? "" : unit);
            }
            default -> {
                o.addProperty("registerName", registerName);
                o.addProperty("name", name);
                o.addProperty("englishName", englishName);
                o.addProperty("count", count);
                JsonArray tags = new JsonArray();
                itemTags.stream().sorted().forEach(tags::add);
                o.add("itemTags", tags);
            }
        }
        RecipeJson.putRef(o, "icon32", icon32, layout, assets);
        if (variant != null && !variant.isBlank()) {
            o.addProperty("variant", variant);
        }
        return o;
    }

    private void putCandidates(JsonObject o) {
        JsonArray arr = new JsonArray();
        candidates.forEach(arr::add);
        o.add("candidates", arr);
    }
}
