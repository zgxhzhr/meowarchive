package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 配方稳定键：与注册顺序无关的配方身份。
 *
 * <p>{@code recipeId}（如 {@code create:automatic_shaped#8efad0fc}）里的后缀来自注册顺序，
 * 同一条配方在不同加载顺序下会变；本键只由「配方类型 + 规范化内容 + 产出」派生，
 * 因此跨导出稳定，可用于增量比对与百科侧匹配。
 */
public final class RecipeStableKey {

    private RecipeStableKey() {
    }

    public static String of(RecipeRecord record) {
        StringBuilder sb = new StringBuilder();
        sb.append(record.type == null ? "" : record.type).append('|');

        // 产出：注册名 + 数量，按字典序
        List<String> outs = new ArrayList<>();
        for (RecipeOutput out : record.outputs) {
            String id = out.registerName == null ? "" : out.registerName;
            outs.add(id + "x" + out.count);
        }
        Collections.sort(outs);
        sb.append(String.join(",", outs)).append('|');

        // 输入：种类 + 注册名/标签 + 数量，按字典序（与槽位顺序无关）
        List<String> ins = new ArrayList<>();
        for (RecipeInput in : record.inputs) {
            String id = in.registerName != null && !in.registerName.isBlank()
                    ? in.registerName
                    : (in.tag != null ? in.tag : "");
            ins.add(in.kind + ":" + id + "x" + in.count);
        }
        Collections.sort(ins);
        sb.append(String.join(",", ins)).append('|');

        // 原始定义：键排序后参与，能区分 pattern/key 不同但输入集合相同的配方
        if (record.raw != null) {
            sb.append(canonical(record.raw));
        }

        return "rk:" + sha256Hex(sb.toString()).substring(0, 12);
    }

    /** JSON 规范化：对象键排序、数组保持顺序，输出紧凑串。 */
    private static JsonElement canonical(JsonElement element) {
        if (element.isJsonObject()) {
            JsonObject src = element.getAsJsonObject();
            // 1.17 自带的 gson 还没有 JsonObject#keySet，用 entrySet 取键
            List<String> keys = new ArrayList<>();
            for (java.util.Map.Entry<String, JsonElement> entry : src.entrySet()) {
                keys.add(entry.getKey());
            }
            Collections.sort(keys);
            JsonObject out = new JsonObject();
            for (String key : keys) {
                out.add(key, canonical(src.get(key)));
            }
            return out;
        }
        if (element.isJsonArray()) {
            JsonArray src = element.getAsJsonArray();
            JsonArray out = new JsonArray();
            for (JsonElement child : src) {
                out.add(canonical(child));
            }
            return out;
        }
        return element;
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
