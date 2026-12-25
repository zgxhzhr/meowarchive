package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * 把记录序列化成 JSONL 的一行。键顺序固定，便于人工抽查与 diff。
 */
public final class RecipeJson {
    private RecipeJson() {
    }

    /**
     * 写一个资产引用。空引用整个字段省略；{@link Layout#INLINE} 时额外跟一个
     * {@code <field>Data} 承载 base64。
     */
    public static void putRef(JsonObject o, String field, String key, Layout layout,
                              AssetTable assets) {
        if (key == null || key.trim().isEmpty()) {
            return;
        }
        o.addProperty(field, key);
        if (layout == Layout.INLINE) {
            RecipeAsset asset = assets == null ? null : assets.get(key);
            o.addProperty(field + "Data",
                    asset == null || asset.base64() == null ? "" : asset.base64());
        }
    }

    public static JsonObject recipe(RecipeRecord r, Layout layout, AssetTable assets) {
        JsonObject o = new JsonObject();
        o.addProperty("kind", "recipe");

        JsonArray targets = new JsonArray();
        r.targets.stream().sorted().distinct().forEach(targets::add);
        o.add("targets", targets);

        o.addProperty("recipeId", r.recipeId);
        // 稳定键：不含注册顺序后缀，跨导出可比对（字段名避开 shaped 的 key 映射）
        o.addProperty("stableKey", RecipeStableKey.of(r));
        if (r.type != null && !r.type.trim().isEmpty()) {
            o.addProperty("type", r.type);
        }

        if (r.shapeless != null) {
            o.addProperty("shapeless", r.shapeless);
        }
        if (r.machine != null) {
            o.add("machine", r.machine.toJson(layout, assets));
        }

        JsonArray outputs = new JsonArray();
        r.outputs.forEach(out -> outputs.add(out.toJson(layout, assets)));
        o.add("outputs", outputs);

        JsonArray inputs = new JsonArray();
        r.inputs.forEach(in -> inputs.add(in.toJson(layout, assets)));
        o.add("inputs", inputs);

        if (r.gui != null && !r.gui.trim().isEmpty()) {
            // 几何在 GUI 记录里，配方只引用
            o.addProperty("gui", r.gui);
        } else {
            JsonArray slots = new JsonArray();
            r.slots.forEach(slot -> slots.add(slot.toJson()));
            o.add("slots", slots);
        }

        JsonArray texts = new JsonArray();
        r.texts.forEach(text -> texts.add(text.toJson()));
        o.add("texts", texts);

        // 底图单独成 GUI 导出物（<ns>_guis.json），行内只留唯一 id
        if (r.background != null && !r.background.trim().isEmpty()) {
            o.addProperty("background", r.background);
        }
        if (r.hasExtras) {
            if (r.processingTime > 0) {
                o.addProperty("processingTime", r.processingTime);
            }
            if (r.cookingTime > 0) {
                o.addProperty("cookingTime", r.cookingTime);
            }
            if (r.experience > 0) {
                o.addProperty("experience", r.experience);
            }
            if (r.group != null && !r.group.trim().isEmpty()) {
                o.addProperty("group", r.group);
            }
            if (r.category != null && !r.category.trim().isEmpty()) {
                o.addProperty("category", r.category);
            }
            if (!r.conditions.isEmpty()) {
                JsonArray arr = new JsonArray();
                r.conditions.forEach(arr::add);
                o.add("conditions", arr);
            }
            if (r.pattern != null && !r.pattern.isEmpty()) {
                JsonArray arr = new JsonArray();
                r.pattern.forEach(arr::add);
                o.add("pattern", arr);
            }
            if (r.keyMap != null && !r.keyMap.isEmpty()) {
                JsonObject obj = new JsonObject();
                for (java.util.Map.Entry<String, java.util.List<String>> entry
                        : r.keyMap.entrySet()) {
                    JsonArray arr = new JsonArray();
                    entry.getValue().forEach(arr::add);
                    obj.add(entry.getKey(), arr);
                }
                o.add("key", obj);
            }
            if (r.keepHeldItem) {
                o.addProperty("keepHeldItem", true);
            }
            if (!r.ammo.isEmpty()) {
                JsonArray arr = new JsonArray();
                r.ammo.forEach(arr::add);
                o.add("ammo", arr);
            }
        }
        // 文字层与图标一样作为独立资产：inline 时带 base64，sidecar 时是独立 PNG 文件
        putRef(o, "textLayer", r.textsLayer, layout, assets);
        if (r.backgroundAnim != null && !r.backgroundAnim.trim().isEmpty()) {
            // 只写引用：动图体积大，实体在 <ns>_guis.json 里
            o.addProperty("backgroundAnim", r.backgroundAnim);
            o.addProperty("backgroundFrames", r.backgroundFrames);
        }
        if (r.raw != null) {
            o.add("raw", r.raw);
        }

        o.addProperty("hidden", r.hidden);
        o.addProperty("displayedBy", r.displayedBy);

        if (!r.alsoDisplayedBy.isEmpty()) {
            JsonArray also = new JsonArray();
            r.alsoDisplayedBy.stream().sorted().distinct().forEach(also::add);
            o.add("alsoDisplayedBy", also);
        }

        JsonObject source = new JsonObject();
        source.addProperty("provider", r.provider);
        source.addProperty("providerVersion", r.providerVersion);
        o.add("source", source);
        return o;
    }

    public static String line(JsonObject o) {
        return o.toString();
    }
}
