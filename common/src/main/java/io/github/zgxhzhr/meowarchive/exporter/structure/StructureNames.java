package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;

/** 结构预览的方块与实体本地化名称：优先中文，同时保留英文，供统计面板显示与搜索。 */
final class StructureNames {
    private static final java.util.Map<String, String[]> CACHE = new java.util.HashMap<>();

    private StructureNames() {
    }

    static void apply(JsonObject stateJson, net.minecraft.world.level.block.state.BlockState state) {
        put(stateJson, names(state.getBlock().getDescriptionId()));
    }

    static void applyEntity(JsonObject entity, String type) {
        put(entity, entityNames(type));
    }

    private static String[] entityNames(String type) {
        int colon = type.indexOf(':');
        String key = colon > 0
                ? "entity." + type.substring(0, colon) + "." + type.substring(colon + 1)
                : "entity.minecraft." + type;
        return names(key);
    }

    private static void put(JsonObject target, String[] names) {
        if (!names[0].isEmpty()) target.addProperty("name", names[0]);
        if (!names[1].isEmpty()) target.addProperty("englishName", names[1]);
    }

    private static String[] names(String key) {
        String[] cached = CACHE.get(key);
        if (cached != null) return cached;
        String[] result = {"", ""};
        try {
            String[] found = RegistryScanner.localizedKey(key);
            if (found != null) {
                for (int i = 0; i < result.length && i < found.length; i++) {
                    String value = found[i] == null ? "" : found[i].trim();
                    if (!value.isEmpty() && value.indexOf('%') < 0) result[i] = value;
                }
            }
        } catch (Throwable ignored) {
            // 语言表缺失时退回注册名显示
        }
        CACHE.put(key, result);
        return result;
    }
}
