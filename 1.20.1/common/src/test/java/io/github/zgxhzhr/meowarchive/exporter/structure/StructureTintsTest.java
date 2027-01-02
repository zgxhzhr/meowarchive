package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 方块注册了 BlockColor、但模型 quad 没有 tintIndex 时（自定义模型加载器、资源兜底立方体），
 * 导出器改用 slot 0 按真实坐标采样染色；这里验证该路径确实能产出带颜色的状态变体。
 */
class StructureTintsTest {
    private static JsonArray whiteStates() {
        JsonArray states = new JsonArray();
        JsonObject original = new JsonObject();
        JsonArray q = new JsonArray();
        // 一个 quad = 4 顶点 × 5 个数 + r,g,b
        for (int i = 0; i < 23; i++) {
            q.add(0);
        }
        q.set(20, new JsonPrimitive(1));
        q.set(21, new JsonPrimitive(1));
        q.set(22, new JsonPrimitive(1));
        original.add("q", q);
        states.add(original);
        return states;
    }

    @Test
    void slotZeroBakesTintIntoGeometryWithoutTintIndex() {
        JsonArray states = whiteStates();
        int[] sampledSlot = {-1};
        int[] color = {0x339933};
        StructureTints tints = new StructureTints(null, 0, states, (state, view, pos, slot) -> {
            sampledSlot[0] = slot;
            return color[0];
        });
        // 无 tintIndex 的几何按状态注册被归到 slot 0
        tints.add(0, false, 20, 1.0f, 0xffffff);

        // 第一处颜色直接改写原状态，灰色/白色顶点色由此被染上
        assertEquals(0, tints.at(null, new BlockPos(1, 2, 3)));
        assertEquals(0, sampledSlot[0]);
        assertEquals(1, states.size());
        JsonArray q = states.get(0).getAsJsonObject().getAsJsonArray("q");
        assertEquals(0.2f, q.get(20).getAsFloat(), 1.0E-4f);
        assertEquals(0.6f, q.get(21).getAsFloat(), 1.0E-4f);
        assertEquals(0.2f, q.get(22).getAsFloat(), 1.0E-4f);

        // 另一处群系颜色不同时才复制成调色板变体
        color[0] = 0x556b2f;
        assertEquals(1, tints.at(null, new BlockPos(9, 2, 3)));
        assertEquals(2, states.size());
        JsonArray vq = states.get(1).getAsJsonObject().getAsJsonArray("q");
        assertEquals(0.3333f, vq.get(20).getAsFloat(), 1.0E-3f);
    }

    @Test
    void whiteColorFallsBackToOriginalState() {
        JsonArray states = whiteStates();
        StructureTints tints = new StructureTints(null, 0, states, (state, view, pos, slot) -> -1);
        tints.add(0, false, 20, 1.0f, 0xffffff);

        // 采不到染色时白色回退与原几何一致，不应制造无意义的变体
        assertEquals(0, tints.at(null, new BlockPos(4, 5, 6)));
        assertEquals(1, states.size());
    }
}
