package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndBiomeGetter;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 使用原模型的纹理、UV 和明暗，仅在实际坐标的染色不同的时候复用一份新状态。 */
final class StructureTints {
    /** 1.14.4 的染色入口为 {@code BlockColors#getColor(state, BlockAndBiomeGetter, pos, index)}。 */
    interface Sampler {
        int getColor(BlockState state, BlockAndBiomeGetter view, BlockPos pos, int tintIndex);
    }

    private static final class Face {
        final int source;
        final boolean alpha;
        final int offset;
        final float shade;
        final int whiteFallback;

        Face(int source, boolean alpha, int offset, float shade, int whiteFallback) {
            this.source = source;
            this.alpha = alpha;
            this.offset = offset;
            this.shade = shade;
            this.whiteFallback = whiteFallback;
        }
    }

    private final Sampler provider;
    private final List<Integer> slots = new ArrayList<Integer>();
    private final List<Face> faces = new ArrayList<Face>();
    private final Map<List<Integer>, Integer> variants = new HashMap<List<Integer>, Integer>();
    private final BlockState state;
    private final int index;
    private final JsonArray states;
    private boolean failed;

    StructureTints(BlockState state, int index, JsonArray states, Sampler provider) {
        this.provider = provider;
        this.state = state;
        this.index = index;
        this.states = states;
    }

    void add(int tintIndex, boolean alpha, int offset, float shade, int whiteFallback) {
        int slot = slots.indexOf(tintIndex);
        if (slot < 0) {
            slot = slots.size();
            slots.add(tintIndex);
        }
        faces.add(new Face(slot, alpha, offset, shade, whiteFallback));
    }

    int at(BlockAndBiomeGetter level, BlockPos pos) {
        if (failed) {
            return index;
        }
        List<Integer> colors = new ArrayList<Integer>(slots.size());
        try {
            for (int slot : slots) {
                colors.add(provider.getColor(state, level, pos, slot) & 0xffffff);
            }
        } catch (RuntimeException | LinkageError failure) {
            failed = true;
            ExporterLog.LOG.debug("无法按位置采样 {} 染色，沿用已有颜色", state, failure);
            return index;
        }
        Integer cached = variants.get(colors);
        if (cached != null) {
            return cached;
        }
        // 防止按随机 RGB 染色的模组为每一个方块复制整份模型。
        if (variants.size() >= 512 || states.size() >= 16383) {
            return index;
        }
        com.google.gson.JsonObject original = states.get(index).getAsJsonObject();
        com.google.gson.JsonObject variant = variants.isEmpty() ? original : copy(original);
        for (Face face : faces) {
            int rgb = colors.get(face.source);
            if (rgb == 0xffffff) {
                rgb = face.whiteFallback;
            }
            JsonArray array = variant.getAsJsonArray(face.alpha ? "qAlpha" : "q");
            for (int c = 0; c < 3; c++) {
                float channel = ((rgb >> (16 - c * 8)) & 255) / 255f * face.shade;
                array.set(face.offset + c, new JsonPrimitive(Math.round(channel * 10000f) / 10000f));
            }
        }
        int result = variant == original ? index : states.size();
        if (variant != original) {
            states.add(variant);
        }
        variants.put(colors, result);
        return result;
    }

    /** 旧版 Gson 的 JsonObject#deepCopy 不是公共方法；逐项复制并对四边形数组做浅拷贝（元素为不可变数值）。 */
    private static com.google.gson.JsonObject copy(com.google.gson.JsonObject source) {
        com.google.gson.JsonObject out = new com.google.gson.JsonObject();
        for (java.util.Map.Entry<String, com.google.gson.JsonElement> entry : source.entrySet()) {
            com.google.gson.JsonElement value = entry.getValue();
            if (value.isJsonArray()) {
                JsonArray array = new JsonArray();
                JsonArray original = value.getAsJsonArray();
                for (int i = 0; i < original.size(); i++) {
                    array.add(original.get(i));
                }
                out.add(entry.getKey(), array);
            } else {
                out.add(entry.getKey(), value);
            }
        }
        return out;
    }
}
