package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StructurePartsTest {
    private static JsonObject model(String part, float min, float max) {
        JsonObject model = new JsonObject();
        model.addProperty("id", "Block{demo:block}[facing=west,part=" + part + "]");
        JsonArray face = new JsonArray();
        for (int i = 0; i < 23; i++) {
            face.add(i == 0 || i == 2 ? min : i == 10 || i == 12 ? max : 0f);
        }
        model.add("q", face);
        return model;
    }

    @Test
    void boardHidesOnlyCopiesOverlappingItsCenter() {
        JsonArray states = new JsonArray();
        states.add(model("center", -1, 2));
        states.add(model("left_up", -1, 2));
        StructureParts parts = new StructureParts(states);
        StructureData data = new StructureData(new ResourceLocation("demo:board"), 5, 1, 5);
        data.cells[data.index(1, 0, 1)] = 0;
        data.cells[0] = 1;
        data.cells[data.index(4, 0, 4)] = 1;
        Set<Integer> hidden = new HashSet<>();
        parts.hideCopies(data, hidden);
        assertEquals(Collections.singleton(0), hidden);
    }

    @Test
    void bedKeepsSeparateHalvesAndOrphans() {
        StructureData data = new StructureData(new ResourceLocation("demo:bed"), 3, 1, 1);
        data.cells[0] = 0;
        for (float length : new float[]{1, 2}) {
            JsonArray states = new JsonArray();
            states.add(model("head", 0, length));
            states.add(model("foot", 0, length));
            StructureParts parts = new StructureParts(states);
            data.cells[1] = data.cells[2] = 1;
            Set<Integer> hidden = new HashSet<>();
            parts.hideCopies(data, hidden);
            assertEquals(length == 2 ? Collections.singleton(1) : Collections.<Integer>emptySet(), hidden);
        }
    }

    @Test
    void largeFurnitureRespectsBoundsOtherOwnersAndDifferentTextures() {
        JsonArray states = new JsonArray();
        states.add(model("main", -2, 3));
        states.add(model("segment", -2, 3));
        JsonObject different = model("side", -2, 3);
        different.getAsJsonArray("q").set(3, new JsonPrimitive(0.5));
        states.add(different);
        StructureData data = new StructureData(new ResourceLocation("demo:table"), 6, 1, 1);
        data.cells[0] = 0;
        data.cells[1] = 2;
        data.cells[2] = 1;
        data.cells[3] = 1;
        data.cells[5] = 1;
        Set<Integer> hidden = new HashSet<>();
        new StructureParts(states).hideCopies(data, hidden);
        assertEquals(Collections.singleton(2), hidden);
    }

    @Test
    void verticalHalfOnlyHidesTheUpperSectionOfTheSameModel() {
        JsonArray states = new JsonArray();
        for (String value : new String[]{"lower", "upper"}) {
            JsonObject state = model(value, 0, 1);
            state.getAsJsonArray("q").set(11, new JsonPrimitive(2));
            states.add(state);
        }
        StructureData data = new StructureData(new ResourceLocation("demo:tall"), 1, 3, 1);
        data.cells[0] = 0;
        data.cells[1] = 1;
        data.cells[2] = 0;
        Set<Integer> hidden = new HashSet<>();
        new StructureParts(states).hideCopies(data, hidden);
        assertEquals(Collections.singleton(1), hidden);
    }
}
