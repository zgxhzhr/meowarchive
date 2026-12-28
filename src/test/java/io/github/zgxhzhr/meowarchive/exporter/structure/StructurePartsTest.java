package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.util.ResourceLocation;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class StructurePartsTest {
    private static JsonObject model(String part, float min, float max) {
        JsonObject model = new JsonObject();
        model.addProperty("id", "Block{demo:block}[facing=west,part=" + part + "]");
        JsonArray face = new JsonArray();
        for (int i = 0; i < 23; i++) {
            face.add(new JsonPrimitive(i == 0 || i == 2 ? min : i == 10 || i == 12 ? max : 0f));
        }
        model.add("q", face);
        return model;
    }

    /** 模型沿 z 延伸：q[12] 控制最大 z。 */
    private static JsonObject lateralZ(String role, String facing, int span) {
        JsonObject state = model(role, 0, 1);
        state.addProperty("id", "Block{demo:desk}[facing=" + facing + ",type=" + role + ",waterlogged=false]");
        state.getAsJsonArray("q").set(12, new JsonPrimitive(span));
        return state;
    }

    /** 模型沿 x 延伸：q[10] 控制最大 x。 */
    private static JsonObject lateralX(String role, String facing, int span) {
        JsonObject state = model(role, 0, 1);
        state.addProperty("id", "Block{demo:desk}[facing=" + facing + ",type=" + role + ",waterlogged=false]");
        JsonArray q = state.getAsJsonArray("q");
        q.set(10, new JsonPrimitive(span));
        q.set(12, new JsonPrimitive(1));
        return state;
    }

    private static Set<Integer> set(Integer... values) {
        return new HashSet<Integer>(Arrays.asList(values));
    }

    @Test
    public void lateralTableKeepsBothCellsButDrawsOneCompleteModel() {
        StructureData data = new StructureData(new ResourceLocation("demo", "desk"), 1, 1, 4);
        data.cells[0] = 0;
        data.cells[1] = data.cells[3] = 1;
        for (String facing : new String[]{"east", "west", "north", "south"}) {
            for (int span : new int[]{1, 2}) {
                JsonArray states = new JsonArray();
                for (String role : new String[]{"right", "left"}) {
                    states.add(lateralZ(role, facing, span));
                }
                Set<Integer> hidden = new HashSet<Integer>();
                new StructureParts(states).hideCopies(data, hidden);
                boolean lateral = span == 2 && ("east".equals(facing) || "west".equals(facing));
                assertEquals(lateral ? set(1) : set(), hidden);
                assertEquals(1, data.cells[1]);
            }
        }
    }

    @Test
    public void lateralTableAlongXFollowsFacingAxis() {
        StructureData data = new StructureData(new ResourceLocation("demo", "desk"), 4, 1, 1);
        data.cells[0] = 0;
        data.cells[1] = data.cells[3] = 1;
        for (String facing : new String[]{"north", "south", "east", "west"}) {
            for (int span : new int[]{1, 2}) {
                JsonArray states = new JsonArray();
                for (String role : new String[]{"right", "left"}) {
                    states.add(lateralX(role, facing, span));
                }
                Set<Integer> hidden = new HashSet<Integer>();
                new StructureParts(states).hideCopies(data, hidden);
                boolean lateral = span == 2 && ("north".equals(facing) || "south".equals(facing));
                assertEquals(lateral ? set(1) : set(), hidden);
            }
        }
    }

    @Test
    public void adjacentIndependentTablesKeepOneCompleteModelEach() {
        JsonArray states = new JsonArray();
        states.add(lateralZ("right", "east", 2));
        states.add(lateralZ("left", "east", 2));
        // 同朝向的两张桌子首尾相邻：每对中右格覆盖左格，第二张桌子的主格不能被当成副本。
        StructureData row = new StructureData(new ResourceLocation("demo", "desk"), 1, 1, 4);
        row.cells[0] = 0;
        row.cells[1] = 1;
        row.cells[2] = 0;
        row.cells[3] = 1;
        Set<Integer> hidden = new HashSet<Integer>();
        new StructureParts(states).hideCopies(row, hidden);
        assertEquals(set(1, 3), hidden);
        // 并排的两张桌子各自配对，互不影响。
        StructureData side = new StructureData(new ResourceLocation("demo", "desk"), 2, 1, 4);
        for (int x = 0; x < 2; x++) {
            side.cells[side.index(x, 0, 0)] = 0;
            side.cells[side.index(x, 0, 1)] = 1;
            side.cells[side.index(x, 0, 2)] = 0;
            side.cells[side.index(x, 0, 3)] = 1;
        }
        hidden.clear();
        new StructureParts(states).hideCopies(side, hidden);
        assertEquals(set(side.index(0, 0, 1), side.index(0, 0, 3),
                side.index(1, 0, 1), side.index(1, 0, 3)), hidden);
    }

    @Test
    public void lateralTableExtendingBackwardUsesTheOtherCellAsMain() {
        JsonArray states = new JsonArray();
        for (String role : new String[]{"right", "left"}) {
            JsonObject state = model(role, 0, 1);
            state.addProperty("id", "Block{demo:desk}[facing=east,type=" + role + ",waterlogged=false]");
            JsonArray q = state.getAsJsonArray("q");
            // z 范围 -1..1：模型从本格向 -z 覆盖相邻格中心。
            q.set(2, new JsonPrimitive(-1));
            q.set(12, new JsonPrimitive(1));
            states.add(state);
        }
        StructureData data = new StructureData(new ResourceLocation("demo", "desk"), 1, 1, 4);
        data.cells[0] = 1;
        data.cells[1] = 0;
        data.cells[2] = 1;
        data.cells[3] = 0;
        Set<Integer> hidden = new HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        assertEquals(set(0, 2), hidden);
    }

    @Test
    public void lateralHalvesWithDifferentTexturesDoNotMerge() {
        JsonArray states = new JsonArray();
        JsonObject right = lateralZ("right", "east", 2);
        JsonObject left = lateralZ("left", "east", 2);
        left.getAsJsonArray("q").set(3, new JsonPrimitive(0.5));
        states.add(right);
        states.add(left);
        StructureData data = new StructureData(new ResourceLocation("demo", "desk"), 1, 1, 4);
        data.cells[0] = 0;
        data.cells[1] = 1;
        Set<Integer> hidden = new HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        assertTrue(hidden.isEmpty());
    }

    @Test
    public void nonLateralTypeValuesAreNotTreatedAsParts() {
        JsonArray states = new JsonArray();
        for (String value : new String[]{"top", "bottom"}) {
            JsonObject state = model("unused", 0, 1);
            state.addProperty("id", "Block{demo:slab}[type=" + value + "]");
            state.getAsJsonArray("q").set(12, new JsonPrimitive(2));
            states.add(state);
        }
        StructureData data = new StructureData(new ResourceLocation("demo", "slab"), 1, 1, 2);
        data.cells[0] = 0;
        data.cells[1] = 1;
        Set<Integer> hidden = new HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        assertTrue(hidden.isEmpty());
    }

    @Test
    public void boardHidesOnlyCopiesOverlappingItsCenter() {
        JsonArray states = new JsonArray();
        states.add(model("center", -1, 2));
        states.add(model("left_up", -1, 2));
        StructureParts parts = new StructureParts(states);
        StructureData data = new StructureData(new ResourceLocation("demo", "board"), 5, 1, 5);
        data.cells[data.index(1, 0, 1)] = 0;
        data.cells[0] = 1;
        data.cells[data.index(4, 0, 4)] = 1;
        Set<Integer> hidden = new HashSet<Integer>();
        parts.hideCopies(data, hidden);
        assertEquals(set(0), hidden);
    }

    @Test
    public void bedKeepsSeparateHalvesAndOrphans() {
        StructureData data = new StructureData(new ResourceLocation("demo", "bed"), 3, 1, 1);
        data.cells[0] = 0;
        for (float length : new float[]{1, 2}) {
            JsonArray states = new JsonArray();
            states.add(model("head", 0, length));
            states.add(model("foot", 0, length));
            StructureParts parts = new StructureParts(states);
            data.cells[1] = data.cells[2] = 1;
            Set<Integer> hidden = new HashSet<Integer>();
            parts.hideCopies(data, hidden);
            assertEquals(length == 2 ? set(1) : set(), hidden);
        }
    }

    @Test
    public void largeFurnitureRespectsBoundsOtherOwnersAndDifferentTextures() {
        JsonArray states = new JsonArray();
        states.add(model("main", -2, 3));
        states.add(model("segment", -2, 3));
        JsonObject different = model("side", -2, 3);
        different.getAsJsonArray("q").set(3, new JsonPrimitive(0.5));
        states.add(different);
        StructureData data = new StructureData(new ResourceLocation("demo", "table"), 6, 1, 1);
        data.cells[0] = 0;
        data.cells[1] = 2;
        data.cells[2] = 1;
        data.cells[3] = 1;
        data.cells[5] = 1;
        Set<Integer> hidden = new HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        assertEquals(set(2), hidden);
    }

    @Test
    public void verticalHalfOnlyHidesTheUpperSectionOfTheSameModel() {
        JsonArray states = new JsonArray();
        for (String value : new String[]{"lower", "upper"}) {
            JsonObject state = model(value, 0, 1);
            state.getAsJsonArray("q").set(11, new JsonPrimitive(2));
            states.add(state);
        }
        StructureData data = new StructureData(new ResourceLocation("demo", "tall"), 1, 3, 1);
        data.cells[0] = 0;
        data.cells[1] = 1;
        data.cells[2] = 0;
        Set<Integer> hidden = new HashSet<Integer>();
        new StructureParts(states).hideCopies(data, hidden);
        assertEquals(set(1), hidden);
    }
}
