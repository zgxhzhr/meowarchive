package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MissingTemplateBlocksTest {
    @Test
    void unknownBlocksAreOnlyPickableWhereTemplateLeftAir() throws Exception {
        TemplateSnapshotTest.bootstrap();
        var data = new StructureData(ResourceLocation.parse("demo:cabin"), 3, 1, 1);
        data.templateSource = new JsonObject();
        data.cells[2] = 0;
        var raw = TagParser.parseCompoundFully("""
                {size:[3,1,1],palette:[{Name:"minecraft:air"},{Name:"no_mod:cabinet",Properties:{facing:"south"}}],
                blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1},{pos:[2,0,0],state:1},{pos:[3,0,0],state:1}]}
                """);
        MissingTemplateBlocks.collect(raw, data);
        var missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertEquals(1, missing.size());
        assertEquals("no_mod:cabinet[facing=south]", missing.get("1").getAsString());
        assertArrayEquals(new int[]{-1, -1, 0}, data.cells);
    }
}
