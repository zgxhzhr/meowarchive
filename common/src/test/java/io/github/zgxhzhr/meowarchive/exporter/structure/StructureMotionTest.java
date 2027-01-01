package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StructureMotionTest {
    @Test
    void aliasesTolerateSkippedVariantIndices() {
        var motion = new StructureMotion();
        motion.fluid("water", 0, 0, 0, 0);
        motion.fluid("water", 1, -1, 0, 0);
        motion.shapes.add(4159);
        motion.shapes.add(63);
        // 变体跳号（上下文模型或染色在初始状态之后追加），不应抛异常且按索引补齐
        motion.alias(0, 4);
        motion.alias(1, 5);
        var model = new JsonObject();
        motion.write(model, i -> new JsonArray());
        var json = model.getAsJsonObject("motion");
        var shapes = json.getAsJsonArray("shapes");
        assertEquals(6, shapes.size());
        assertEquals(4159, shapes.get(4).getAsInt());
        assertEquals(63, shapes.get(5).getAsInt());
        var levels = json.getAsJsonObject("fluids").getAsJsonObject("water").getAsJsonObject("levels");
        assertEquals(levels.get("0"), levels.get("4"));
        assertEquals(levels.get("1"), levels.get("5"));
    }
}
