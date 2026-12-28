package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StructurePartsTest {
    private static JsonObject model(String part, float min, float max) {
        var model = new JsonObject();
        model.addProperty("id", "Block{demo:block}[facing=west,part=" + part + "]");
        var face = new JsonArray();
        for (int i = 0; i < 23; i++) {
            face.add(i == 0 || i == 2 ? min : i == 10 || i == 12 ? max : 0f);
        }
        model.add("q", face);
        return model;
    }

    /** 模型沿 z 延伸：q[12] 控制最大 z。 */
    private static JsonObject lateralZ(String role, String facing, int span) {
        var state = model(role, 0, 1);
        state.addProperty("id", "Block{demo:desk}[facing=" + facing + ",type=" + role + ",waterlogged=false]");
        state.getAsJsonArray("q").set(12, new JsonPrimitive(span));
        return state;
    }

    /** 模型沿 x 延伸：q[10] 控制最大 x。 */
    private static JsonObject lateralX(String role, String facing, int span) {
        var state = model(role, 0, 1);
        state.addProperty("id", "Block{demo:desk}[facing=" + facing + ",type=" + role + ",waterlogged=false]");
        var q = state.getAsJsonArray("q");
        q.set(10, new JsonPrimitive(span));
        q.set(12, new JsonPrimitive(1));
        return state;
    }

    private static Set<Integer> hide(JsonArray states, StructureData data) {
        var hidden = new HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        return hidden;
    }

    @Test
    void lateralTableKeepsBothCellsButDrawsOneCompleteModel() {
        var data = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 1, 1, 4);
        data.cells[0] = 0;
        data.cells[1] = data.cells[3] = 1;
        for (String facing : new String[]{"east", "north"}) {
            for (int span : new int[]{1, 2}) {
                var states = new JsonArray();
                for (String role : new String[]{"right", "left"}) {
                    var state = model(role, 0, 1);
                    state.addProperty("id", "Block{demo:desk}[facing=" + facing + ",type=" + role + ",waterlogged=false]");
                    state.getAsJsonArray("q").set(12, new com.google.gson.JsonPrimitive(span));
                    states.add(state);
                }
                var hidden = new java.util.HashSet<Integer>();
                new StructureParts(states).hideCopies(data, hidden);
                assertEquals(span == 2 && facing.equals("east") ? java.util.Set.of(1) : java.util.Set.of(), hidden);
                assertEquals(1, data.cells[1]);
            }
        }
    }

    @Test
    void lateralTableFollowsFacingAxisOnBothAxes() {
        for (String facing : new String[]{"east", "west", "north", "south"}) {
            for (int span : new int[]{1, 2}) {
                boolean alongZ = facing.equals("east") || facing.equals("west");
                // 模型沿 z 延伸：只有朝向为 east/west 且 span=2 时隐藏 +z 副本。
                var statesZ = new JsonArray();
                for (String role : new String[]{"right", "left"}) {
                    statesZ.add(lateralZ(role, facing, span));
                }
                var dataZ = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 1, 1, 4);
                dataZ.cells[0] = 0;
                dataZ.cells[1] = dataZ.cells[3] = 1;
                assertEquals(span == 2 && alongZ ? Set.of(1) : Set.of(), hide(statesZ, dataZ));
                assertEquals(1, dataZ.cells[1]);
                // 模型沿 x 延伸：只有朝向为 north/south 且 span=2 时隐藏 +x 副本。
                var statesX = new JsonArray();
                for (String role : new String[]{"right", "left"}) {
                    statesX.add(lateralX(role, facing, span));
                }
                var dataX = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 4, 1, 1);
                dataX.cells[0] = 0;
                dataX.cells[1] = dataX.cells[3] = 1;
                assertEquals(span == 2 && !alongZ ? Set.of(1) : Set.of(), hide(statesX, dataX));
                assertEquals(1, dataX.cells[1]);
            }
        }
    }

    @Test
    void adjacentIndependentTablesKeepOneCompleteModelEach() {
        var states = new JsonArray();
        states.add(lateralZ("right", "east", 2));
        states.add(lateralZ("left", "east", 2));
        // 同朝向的两张桌子首尾相邻：每对中右格覆盖左格，第二张桌子的主格不能被当成副本。
        var row = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 1, 1, 4);
        row.cells[0] = 0;
        row.cells[1] = 1;
        row.cells[2] = 0;
        row.cells[3] = 1;
        assertEquals(Set.of(1, 3), hide(states, row));
        assertEquals(0, row.cells[2]);
        // 并排的两张桌子各自配对，互不影响。
        var side = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 2, 1, 4);
        for (int x = 0; x < 2; x++) {
            side.cells[side.index(x, 0, 0)] = 0;
            side.cells[side.index(x, 0, 1)] = 1;
            side.cells[side.index(x, 0, 2)] = 0;
            side.cells[side.index(x, 0, 3)] = 1;
        }
        assertEquals(Set.of(side.index(0, 0, 1), side.index(0, 0, 3),
                side.index(1, 0, 1), side.index(1, 0, 3)), hide(states, side));
        // 垂直于模型延伸方向紧挨着的两张桌子只隐藏各自的副本。
        var pair = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 2, 1, 2);
        pair.cells[pair.index(0, 0, 0)] = 0;
        pair.cells[pair.index(1, 0, 0)] = 0;
        pair.cells[pair.index(0, 0, 1)] = 1;
        pair.cells[pair.index(1, 0, 1)] = 1;
        assertEquals(Set.of(pair.index(0, 0, 1), pair.index(1, 0, 1)), hide(states, pair));
    }

    @Test
    void lateralTableExtendingBackwardUsesTheOtherCellAsMain() {
        // 沿 -z 延伸：z 范围 -1..1，模型从本格向 -z 覆盖相邻格中心。
        var statesZ = new JsonArray();
        for (String role : new String[]{"right", "left"}) {
            var state = model(role, 0, 1);
            state.addProperty("id", "Block{demo:desk}[facing=east,type=" + role + ",waterlogged=false]");
            var q = state.getAsJsonArray("q");
            q.set(2, new JsonPrimitive(-1));
            q.set(12, new JsonPrimitive(1));
            statesZ.add(state);
        }
        var dataZ = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 1, 1, 4);
        dataZ.cells[0] = 1;
        dataZ.cells[1] = 0;
        dataZ.cells[2] = 1;
        dataZ.cells[3] = 0;
        assertEquals(Set.of(0, 2), hide(statesZ, dataZ));

        // 沿 -x 延伸：x 范围 -1..1，模型从本格向 -x 覆盖相邻格中心。
        var statesX = new JsonArray();
        for (String role : new String[]{"right", "left"}) {
            var state = model(role, 0, 1);
            state.addProperty("id", "Block{demo:desk}[facing=north,type=" + role + ",waterlogged=false]");
            var q = state.getAsJsonArray("q");
            q.set(0, new JsonPrimitive(-1));
            q.set(10, new JsonPrimitive(1));
            q.set(12, new JsonPrimitive(1));
            statesX.add(state);
        }
        var dataX = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 4, 1, 1);
        dataX.cells[0] = 1;
        dataX.cells[1] = 0;
        dataX.cells[2] = 1;
        dataX.cells[3] = 0;
        assertEquals(Set.of(0, 2), hide(statesX, dataX));
    }

    @Test
    void lateralHalvesWithDifferentStateOrTextureDoNotMerge() {
        // 含水等其余状态不同：right(false) 与 left(true) 不是同一份模型，不配对；
        // 另外放入一对完全一致的模型，确保走完整配对流程而不是提前返回。
        var differentState = new JsonArray();
        differentState.add(lateralZ("right", "east", 2));
        differentState.add(lateralZ("left", "east", 2));
        var wetLeft = lateralZ("left", "east", 2);
        wetLeft.addProperty("id", "Block{demo:desk}[facing=east,type=left,waterlogged=true]");
        differentState.add(wetLeft);
        var wetRight = lateralZ("right", "east", 2);
        wetRight.addProperty("id", "Block{demo:desk}[facing=east,type=right,waterlogged=true]");
        differentState.add(wetRight);
        var pair = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 1, 1, 2);
        pair.cells[0] = 0; // right waterlogged=false
        pair.cells[1] = 2; // left waterlogged=true
        assertEquals(Set.of(), hide(differentState, pair));

        // 贴图/颜色不同：完整面片内容不同，不配对。
        var differentTexture = new JsonArray();
        differentTexture.add(lateralZ("right", "east", 2));
        differentTexture.add(lateralZ("left", "east", 2));
        var otherLeft = lateralZ("left", "east", 2);
        otherLeft.getAsJsonArray("q").set(3, new JsonPrimitive(0.5));
        differentTexture.add(otherLeft);
        var texturePair = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 1, 1, 2);
        texturePair.cells[0] = 0; // right 原贴图
        texturePair.cells[1] = 2; // left 不同贴图
        assertEquals(Set.of(), hide(differentTexture, texturePair));
    }

    @Test
    void nonLateralTypeValuesAreNotTreatedAsParts() {
        var states = new JsonArray();
        for (String value : new String[]{"top", "bottom"}) {
            var state = model("unused", 0, 1);
            state.addProperty("id", "Block{demo:slab}[type=" + value + "]");
            state.getAsJsonArray("q").set(12, new JsonPrimitive(2));
            states.add(state);
        }
        var data = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "slab"), 1, 1, 2);
        data.cells[0] = 0;
        data.cells[1] = 1;
        assertEquals(Set.of(), hide(states, data));
    }

    @Test
    void lateralOrphanHalfAndSingleCellModelAreKept() {
        var states = new JsonArray();
        states.add(lateralZ("right", "east", 2));
        states.add(lateralZ("left", "east", 2));
        // 孤立半格：只有一格 left/right，没有互补邻格，不隐藏。
        var orphan = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 1, 1, 2);
        orphan.cells[1] = 1;
        assertEquals(Set.of(), hide(states, orphan));
        // 相邻但角色相同，不配对。
        var sameRole = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 1, 1, 2);
        sameRole.cells[0] = 1;
        sameRole.cells[1] = 1;
        assertEquals(Set.of(), hide(states, sameRole));
        // 单格模型（span=1）：只覆盖本格，不隐藏。
        var single = new JsonArray();
        single.add(lateralZ("right", "east", 1));
        single.add(lateralZ("left", "east", 1));
        var singleData = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "desk"), 1, 1, 2);
        singleData.cells[0] = 0;
        singleData.cells[1] = 1;
        assertEquals(Set.of(), hide(single, singleData));
        assertEquals(1, singleData.cells[1]);
    }

    @Test
    void boardHidesOnlyCopiesOverlappingItsCenter() {
        var states = new JsonArray();
        states.add(model("center", -1, 2));
        states.add(model("left_up", -1, 2));
        var parts = new StructureParts(states);
        var data = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "board"), 5, 1, 5);
        data.cells[data.index(1, 0, 1)] = 0;
        data.cells[0] = 1;
        data.cells[data.index(4, 0, 4)] = 1;
        var hidden = new java.util.HashSet<Integer>();
        parts.hideCopies(data, hidden);
        assertEquals(java.util.Set.of(0), hidden);
    }

    @Test
    void bedKeepsSeparateHalvesAndOrphans() {
        var data = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "bed"), 3, 1, 1);
        data.cells[0] = 0;
        for (float length : new float[]{1, 2}) {
            var states = new JsonArray();
            states.add(model("head", 0, length));
            states.add(model("foot", 0, length));
            var parts = new StructureParts(states);
            data.cells[1] = data.cells[2] = 1;
            var hidden = new java.util.HashSet<Integer>();
            parts.hideCopies(data, hidden);
            assertEquals(length == 2 ? java.util.Set.of(1) : java.util.Set.of(), hidden);
        }
    }

    @Test
    void largeFurnitureRespectsBoundsOtherOwnersAndDifferentTextures() {
        var states = new JsonArray();
        states.add(model("main", -2, 3));
        states.add(model("segment", -2, 3));
        var different = model("side", -2, 3);
        different.getAsJsonArray("q").set(3, new com.google.gson.JsonPrimitive(0.5));
        states.add(different);
        var data = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "table"), 6, 1, 1);
        data.cells[0] = 0;
        data.cells[1] = 2;
        data.cells[2] = 1;
        data.cells[3] = 1;
        data.cells[5] = 1;
        var hidden = new java.util.HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        assertEquals(java.util.Set.of(2), hidden);
    }

    @Test
    void verticalHalfOnlyHidesTheUpperSectionOfTheSameModel() {
        var states = new JsonArray();
        for (String value : new String[]{"lower", "upper"}) {
            var state = model(value, 0, 1);
            state.getAsJsonArray("q").set(11, new com.google.gson.JsonPrimitive(2));
            states.add(state);
        }
        var data = new StructureData(ResourceLocation.fromNamespaceAndPath("demo", "tall"), 1, 3, 1);
        data.cells[0] = 0;
        data.cells[1] = 1;
        data.cells[2] = 0;
        var hidden = new java.util.HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        assertEquals(java.util.Set.of(1), hidden);
    }
}
