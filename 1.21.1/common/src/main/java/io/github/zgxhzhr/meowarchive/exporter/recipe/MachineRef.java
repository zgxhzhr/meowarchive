package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 机器（= 配方类别的催化物）。机器所属模组**可能不等于**被导模组，
 * 见 docs/recipe-export.md §4.3。
 */
public final class MachineRef {
    public static final String SOURCE_VANILLA = "vanilla";
    public static final String SOURCE_MOD = "mod";

    public String categoryId = "";
    public String name = "";
    public String englishName = "";
    public String namespace = "";
    public String modName = "";
    public String source = SOURCE_MOD;
    public String icon = "";

    /** 该机器是否来自“联动模组”（导出确认页勾选放行）。 */
    public boolean linked;
    public final List<String> catalysts = new ArrayList<>();

    /** 命名空间是 {@code minecraft} 即原版；不看中文名，站点改译名也不会崩。 */
    public static String sourceOf(String namespace) {
        return "minecraft".equals(namespace) ? SOURCE_VANILLA : SOURCE_MOD;
    }

    public JsonObject toJson(Layout layout, AssetTable assets) {
        JsonObject o = new JsonObject();
        o.addProperty("categoryId", categoryId);
        o.addProperty("name", name);
        o.addProperty("englishName", englishName);
        o.addProperty("namespace", namespace);
        o.addProperty("modName", modName);
        o.addProperty("source", source);
        if (linked) {
            o.addProperty("linked", true);
        }
        RecipeJson.putRef(o, "icon", icon, layout, assets);
        JsonArray arr = new JsonArray();
        catalysts.stream().sorted().forEach(arr::add);
        o.add("catalysts", arr);
        return o;
    }
}
