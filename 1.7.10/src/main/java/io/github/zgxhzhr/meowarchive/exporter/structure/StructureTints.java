package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 按位置采样方块颜色，只替换模型四边形的 RGB，纹理、UV、方向明暗与透明通道保持原样。
 * 1.7.10 没有 tintIndex，一个方块只有一种颜色；同一原状态的相同颜色复用同一份状态。
 */
final class StructureTints {
    interface TintProvider {
        int color(StructureData.StateRef state, int x, int y, int z);
    }

    private static final class Face {
        final int offset;
        final float shade;

        Face(int offset, float shade) {
            this.offset = offset;
            this.shade = shade;
        }
    }

    private final TintProvider provider;
    private final StructureData.StateRef state;
    private final int index;
    private final JsonArray states;
    private final List<Face> faces = new ArrayList<Face>();
    private final Map<Integer, Integer> variants = new HashMap<Integer, Integer>();
    private boolean failed;

    StructureTints(StructureData.StateRef state, int index, JsonArray states, TintProvider provider) {
        this.provider = provider;
        this.state = state;
        this.index = index;
        this.states = states;
    }

    /** @param offset 该四边形 RGB 三个数在 q 数组中的起始位置；@param shade 方向明暗系数 */
    void add(int tintIndex, int offset, float shade) {
        faces.add(new Face(offset, shade));
    }

    int at(int x, int y, int z) {
        if (failed || faces.isEmpty()) {
            return index;
        }
        int rgb;
        try {
            rgb = provider.color(state, x, y, z) & 0xFFFFFF;
        } catch (RuntimeException | LinkageError ex) {
            failed = true;
            ExporterLog.LOG.debug("无法按位置采样 {} 染色，沿用已有颜色", state, ex);
            return index;
        }
        Integer cached = variants.get(rgb);
        if (cached != null) {
            return cached;
        }
        // 防止按随机 RGB 染色的模组为每一个方块复制整份模型。
        if (variants.size() >= 512 || states.size() >= 16383) {
            return index;
        }
        JsonObject original = states.get(index).getAsJsonObject();
        // 第一组颜色直接写回原状态（与 1.21.1 的 StructureTints 一致），后续颜色才复制新状态。
        JsonObject variant = variants.isEmpty() ? original : copy(original);
        variant.add("q", tintedQ(original.getAsJsonArray("q"), rgb));
        int result = variant == original ? index : states.size();
        if (variant != original) {
            states.add(variant);
        }
        variants.put(rgb, result);
        return result;
    }

    private JsonArray tintedQ(JsonArray source, int rgb) {
        Map<Integer, Float> override = new HashMap<Integer, Float>();
        for (Face face : faces) {
            override.put(face.offset, round(((rgb >> 16) & 0xFF) / 255.0F * face.shade));
            override.put(face.offset + 1, round(((rgb >> 8) & 0xFF) / 255.0F * face.shade));
            override.put(face.offset + 2, round((rgb & 0xFF) / 255.0F * face.shade));
        }
        JsonArray q = new JsonArray();
        for (int i = 0; i < source.size(); i++) {
            Float value = override.get(i);
            q.add(value != null ? new JsonPrimitive(value) : source.get(i));
        }
        return q;
    }

    /** 旧版 Gson 没有 JsonObject.deepCopy()，手动复制状态外层字段与 q。 */
    private static JsonObject copy(JsonObject original) {
        JsonObject out = new JsonObject();
        for (Map.Entry<String, com.google.gson.JsonElement> entry : original.entrySet()) {
            out.add(entry.getKey(), entry.getValue());
        }
        return out;
    }

    private static float round(float v) {
        return Math.round(v * 1000.0F) / 1000.0F;
    }
}
