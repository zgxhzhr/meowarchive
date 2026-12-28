package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.core.BlockPos;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 使用原模型的纹理、UV 和明暗，仅在实际坐标的染色不同的时候复用一份新状态。 */
final class StructureTints {
    private record Face(int source, boolean alpha, int offset, float shade) {}
    private final List<BlockTintSource> sources = new ArrayList<>();
    private final List<Face> faces = new ArrayList<>();
    private final Map<List<Integer>, Integer> variants = new HashMap<>();
    private final BlockState state;
    private final int index;
    private final JsonArray states;
    private boolean failed;

    StructureTints(BlockState state, int index, JsonArray states) {
        this.state = state;
        this.index = index;
        this.states = states;
    }

    void add(BlockTintSource source, boolean alpha, int offset, float shade) {
        int slot = sources.indexOf(source);
        if (slot < 0) {
            slot = sources.size();
            sources.add(source);
        }
        faces.add(new Face(slot, alpha, offset, shade));
    }

    int at(BlockAndTintGetter level, BlockPos pos) {
        if (failed) return index;
        List<Integer> colors = new ArrayList<>(sources.size());
        try {
            for (var source : sources) colors.add(source.colorInWorld(state, level, pos) & 0xffffff);
        } catch (RuntimeException | LinkageError ex) {
            failed = true;
            ExporterLog.LOG.debug("无法按位置采样 {} 染色，沿用已有颜色", state, ex);
            return index;
        }
        var cached = variants.get(colors);
        if (cached != null) return cached;
        // 防止按随机 RGB 染色的模组为每一个方块复制整份模型。
        if (variants.size() >= 512 || states.size() >= 16383) return index;
        var original = states.get(index).getAsJsonObject();
        var variant = variants.isEmpty() ? original : original.deepCopy();
        for (var face : faces) {
            int rgb = colors.get(face.source);
            var array = variant.getAsJsonArray(face.alpha ? "qAlpha" : "q");
            for (int c = 0; c < 3; c++) {
                float channel = ((rgb >> (16 - c * 8)) & 255) / 255f * face.shade;
                array.set(face.offset + c, new JsonPrimitive(Math.round(channel * 10000f) / 10000f));
            }
        }
        int result = variant == original ? index : states.size();
        if (variant != original) states.add(variant);
        variants.put(colors, result);
        return result;
    }
}
