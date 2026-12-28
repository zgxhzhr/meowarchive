package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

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
        state.getAsJsonArray("q").set(12, new com.google.gson.JsonPrimitive(span));
        return state;
    }

    /** 模型沿 x 延伸：q[10] 控制最大 x。 */
    private static JsonObject lateralX(String role, String facing, int span) {
        var state = model(role, 0, 1);
        state.addProperty("id", "Block{demo:desk}[facing=" + facing + ",type=" + role + ",waterlogged=false]");
        var q = state.getAsJsonArray("q");
        q.set(10, new com.google.gson.JsonPrimitive(span));
        q.set(12, new com.google.gson.JsonPrimitive(1));
        return state;
    }

    @Test
    void lateralTableKeepsBothCellsButDrawsOneCompleteModel() {
        var data = new StructureData(new ResourceLocation("demo:desk"), 1, 1, 4);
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
    void boardHidesOnlyCopiesOverlappingItsCenter() {
        var states = new JsonArray();
        states.add(model("center", -1, 2));
        states.add(model("left_up", -1, 2));
        var parts = new StructureParts(states);
        var data = new StructureData(new ResourceLocation("demo:board"), 5, 1, 5);
        data.cells[data.index(1, 0, 1)] = 0;
        data.cells[0] = 1;
        data.cells[data.index(4, 0, 4)] = 1;
        var hidden = new java.util.HashSet<Integer>();
        parts.hideCopies(data, hidden);
        assertEquals(java.util.Set.of(0), hidden);
    }

    @Test
    void bedKeepsSeparateHalvesAndOrphans() {
        var data = new StructureData(new ResourceLocation("demo:bed"), 3, 1, 1);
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
        var data = new StructureData(new ResourceLocation("demo:table"), 6, 1, 1);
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
        var data = new StructureData(new ResourceLocation("demo:tall"), 1, 3, 1);
        data.cells[0] = 0;
        data.cells[1] = 1;
        data.cells[2] = 0;
        var hidden = new java.util.HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        assertEquals(java.util.Set.of(1), hidden);
    }

    @Test
    void lateralTableAlongXFollowsFacingAxis() {
        var data = new StructureData(new ResourceLocation("demo:desk"), 4, 1, 1);
        data.cells[0] = 0;
        data.cells[1] = data.cells[3] = 1;
        for (String facing : new String[]{"north", "south", "east", "west"}) {
            for (int span : new int[]{1, 2}) {
                var states = new JsonArray();
                for (String role : new String[]{"right", "left"}) {
                    states.add(lateralX(role, facing, span));
                }
                var hidden = new java.util.HashSet<Integer>();
                new StructureParts(states).hideCopies(data, hidden);
                boolean lateral = span == 2 && ("north".equals(facing) || "south".equals(facing));
                assertEquals(lateral ? java.util.Set.of(1) : java.util.Set.of(), hidden);
            }
        }
    }

    @Test
    void lateralTableAlongZFollowsAllFacingAxes() {
        var data = new StructureData(new ResourceLocation("demo:desk"), 1, 1, 4);
        data.cells[0] = 0;
        data.cells[1] = data.cells[3] = 1;
        for (String facing : new String[]{"east", "west", "north", "south"}) {
            for (int span : new int[]{1, 2}) {
                var states = new JsonArray();
                for (String role : new String[]{"right", "left"}) {
                    states.add(lateralZ(role, facing, span));
                }
                var hidden = new java.util.HashSet<Integer>();
                new StructureParts(states).hideCopies(data, hidden);
                boolean lateral = span == 2 && ("east".equals(facing) || "west".equals(facing));
                assertEquals(lateral ? java.util.Set.of(1) : java.util.Set.of(), hidden);
                assertEquals(1, data.cells[1]);
                assertEquals(1, data.cells[3]);
            }
        }
    }

    @Test
    void adjacentIndependentTablesKeepOneCompleteModelEach() {
        var states = new JsonArray();
        states.add(lateralZ("right", "east", 2));
        states.add(lateralZ("left", "east", 2));
        // 同朝向的两张桌子首尾相邻：每对中右格覆盖左格，第二张桌子的主格不能被当成副本。
        var row = new StructureData(new ResourceLocation("demo:desk"), 1, 1, 4);
        row.cells[0] = 0;
        row.cells[1] = 1;
        row.cells[2] = 0;
        row.cells[3] = 1;
        var hidden = new java.util.HashSet<Integer>();
        new StructureParts(states).hideCopies(row, hidden);
        assertEquals(java.util.Set.of(1, 3), hidden);
        assertEquals(0, row.cells[2]);
        // 并排的两张桌子各自配对，互不影响。
        var side = new StructureData(new ResourceLocation("demo:desk"), 2, 1, 4);
        for (int x = 0; x < 2; x++) {
            side.cells[side.index(x, 0, 0)] = 0;
            side.cells[side.index(x, 0, 1)] = 1;
            side.cells[side.index(x, 0, 2)] = 0;
            side.cells[side.index(x, 0, 3)] = 1;
        }
        hidden.clear();
        new StructureParts(states).hideCopies(side, hidden);
        assertEquals(java.util.Set.of(
                side.index(0, 0, 1), side.index(0, 0, 3),
                side.index(1, 0, 1), side.index(1, 0, 3)), hidden);
    }

    @Test
    void lateralTableExtendingBackwardUsesTheOtherCellAsMain() {
        var states = new JsonArray();
        for (String role : new String[]{"right", "left"}) {
            var state = model(role, 0, 1);
            state.addProperty("id", "Block{demo:desk}[facing=east,type=" + role + ",waterlogged=false]");
            var q = state.getAsJsonArray("q");
            // z 范围 -1..1：模型从本格向 -z 覆盖相邻格中心。
            q.set(2, new com.google.gson.JsonPrimitive(-1));
            q.set(12, new com.google.gson.JsonPrimitive(1));
            states.add(state);
        }
        var data = new StructureData(new ResourceLocation("demo:desk"), 1, 1, 4);
        data.cells[0] = 1;
        data.cells[1] = 0;
        data.cells[2] = 1;
        data.cells[3] = 0;
        var hidden = new java.util.HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        assertEquals(java.util.Set.of(0, 2), hidden);
        assertEquals(0, data.cells[1]);
        assertEquals(0, data.cells[3]);
    }

    @Test
    void lateralHalvesWithDifferentTexturesOrStateDoNotMerge() {
        var differentTexture = new JsonArray();
        var right = lateralZ("right", "east", 2);
        var left = lateralZ("left", "east", 2);
        left.getAsJsonArray("q").set(3, new com.google.gson.JsonPrimitive(0.5));
        differentTexture.add(right);
        differentTexture.add(left);
        var data = new StructureData(new ResourceLocation("demo:desk"), 1, 1, 2);
        data.cells[0] = 0;
        data.cells[1] = 1;
        var hidden = new java.util.HashSet<Integer>();
        new StructureParts(differentTexture).hideCopies(data, hidden);
        assertTrue(hidden.isEmpty());

        var differentState = new JsonArray();
        differentState.add(lateralZ("right", "east", 2));
        var wet = lateralZ("left", "east", 2);
        wet.addProperty("id", "Block{demo:desk}[facing=east,type=left,waterlogged=true]");
        differentState.add(wet);
        hidden.clear();
        new StructureParts(differentState).hideCopies(data, hidden);
        assertTrue(hidden.isEmpty());
    }

    @Test
    void isolatedLateralHalfAndSingleCellModelAreNotHidden() {
        var states = new JsonArray();
        states.add(lateralZ("right", "east", 2));
        states.add(lateralZ("left", "east", 2));
        var orphan = new StructureData(new ResourceLocation("demo:desk"), 1, 1, 1);
        orphan.cells[0] = 1;
        var hidden = new java.util.HashSet<Integer>();
        new StructureParts(states).hideCopies(orphan, hidden);
        assertTrue(hidden.isEmpty());
        assertEquals(1, orphan.cells[0]);

        var single = new JsonArray();
        single.add(lateralZ("right", "east", 1));
        single.add(lateralZ("left", "east", 1));
        var pair = new StructureData(new ResourceLocation("demo:desk"), 1, 1, 2);
        pair.cells[0] = 0;
        pair.cells[1] = 1;
        hidden.clear();
        new StructureParts(single).hideCopies(pair, hidden);
        assertTrue(hidden.isEmpty());
        assertEquals(0, pair.cells[0]);
        assertEquals(1, pair.cells[1]);
    }

    @Test
    void nonLateralTypeValuesAreNotTreatedAsParts() {
        var states = new JsonArray();
        for (String value : new String[]{"top", "bottom"}) {
            var state = model("unused", 0, 1);
            state.addProperty("id", "Block{demo:slab}[type=" + value + "]");
            state.getAsJsonArray("q").set(12, new com.google.gson.JsonPrimitive(2));
            states.add(state);
        }
        var data = new StructureData(new ResourceLocation("demo:slab"), 1, 1, 2);
        data.cells[0] = 0;
        data.cells[1] = 1;
        var hidden = new java.util.HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        assertTrue(hidden.isEmpty());
    }
}
