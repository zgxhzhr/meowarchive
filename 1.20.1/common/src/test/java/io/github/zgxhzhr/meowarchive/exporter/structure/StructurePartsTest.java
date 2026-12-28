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
}
