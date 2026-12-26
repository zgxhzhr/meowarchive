package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** 每面 4 个 xyzuv 顶点及 RGB。独立 JSON 保留原始精度，HTML 沿用四位小数编码。 */
final class StructureUv {
    static final String[] EXTRA_KEYS = {"extra", "extraAlpha", "entityExtra", "entityAlpha"};
    private static final int STRIDE = 23;
    private static final double INSET = 0.02;

    private StructureUv() {
    }

    static boolean isUv(int index) {
        int field = index % STRIDE;
        return field < 20 && field % 5 >= 3;
    }

    /** 已量化的数值沿用原表示，避免已导出的 JSON 重打包时同一个值占两个字典项。 */
    static JsonElement compact(JsonElement value, int index) {
        if (!isUv(index)) {
            return value;
        }
        float uv = value.getAsFloat();
        float packed = Math.round(uv * 10000.0F) / 10000.0F;
        return packed == uv ? value : new JsonPrimitive(packed);
    }

    static JsonArray compactCopy(JsonArray source) {
        JsonArray result = new JsonArray(source.size());
        for (int i = 0; i < source.size(); i++) {
            result.add(compact(source.get(i), i));
        }
        return result;
    }

    /** HTML 已打包，余下的 JSON 文件和 JSONL 汇总共用这份修正过的模型。 */
    static void insetEdges(JsonObject model, int width, int height) {
        for (JsonElement state : model.getAsJsonArray("states")) {
            inset(state.getAsJsonObject().getAsJsonArray("q"), width, height);
            inset(state.getAsJsonObject().getAsJsonArray("qAlpha"), width, height);
        }
        JsonObject motion = model.getAsJsonObject("motion");
        if (motion != null && motion.has("spawners")) {
            for (JsonElement display : motion.getAsJsonArray("spawners")) {
                inset(display.getAsJsonObject().getAsJsonArray("q"), width, height);
                inset(display.getAsJsonObject().getAsJsonArray("qAlpha"), width, height);
            }
        }
        for (String key : EXTRA_KEYS) {
            inset(model.getAsJsonArray(key), width, height);
        }
    }

    private static void inset(JsonArray faces, int width, int height) {
        if (faces == null) {
            return;
        }
        for (int i = 0; i < faces.size(); i += STRIDE) {
            insetAxis(faces, i + 3, width);
            insetAxis(faces, i + 4, height);
        }
    }

    private static void insetAxis(JsonArray faces, int start, int scale) {
        double middle = 0;
        for (int i = start; i < start + 20; i += 5) {
            middle += faces.get(i).getAsDouble() * 0.25;
        }
        for (int i = start; i < start + 20; i += 5) {
            double uv = faces.get(i).getAsDouble();
            double edge = Math.round(uv * scale);
            double direction = middle * scale - edge;
            // 兼容旧版四位小数带来的半个量化单位误差。向面中心内收，兼容旋转和镜像。
            if (Math.abs(uv - edge / scale) <= 0.0000501 && Math.abs(direction) > INSET) {
                faces.set(i, new JsonPrimitive((float) ((edge + Math.copySign(INSET, direction)) / scale)));
            }
        }
    }
}
