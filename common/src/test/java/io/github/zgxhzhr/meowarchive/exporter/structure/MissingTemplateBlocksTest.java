package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.server.packs.resources.SimpleResource;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;

import static org.junit.jupiter.api.Assertions.*;

class MissingTemplateBlocksTest {
    @Test
    void unknownBlocksAreOnlyPickableWhereTemplateLeftAir() throws Exception {
        TemplateSnapshotTest.bootstrap();
        var data = new StructureData(new ResourceLocation("demo", "cabin"), 3, 1, 1);
        data.templateSource = new JsonObject();
        data.cells[2] = 0;
        var raw = TagParser.parseTag("""
                {size:[3,1,1],palette:[{Name:"minecraft:air"},{Name:"no_mod:cabinet",Properties:{facing:"south"}}],
                blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1},{pos:[2,0,0],state:1},{pos:[3,0,0],state:1}]}
                """);
        MissingTemplateBlocks.collect(raw, data);
        var missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertEquals(1, missing.size());
        assertEquals("no_mod:cabinet[facing=south]", missing.get("1").getAsString());
        assertArrayEquals(new int[]{-1, -1, 0}, data.cells);
    }

    @Test
    void annotateReadsRawTemplateFromStructuresDirectory() throws Exception {
        TemplateSnapshotTest.bootstrap();
        var data = new StructureData(new ResourceLocation("demo", "cabin"), 2, 1, 1);
        data.templateSource = new JsonObject();
        var raw = TagParser.parseTag("""
                {size:[2,1,1],palette:[{Name:"minecraft:air"},{Name:"no_mod:cabinet",Properties:{facing:"south",open:"false"}}],
                blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1}]}
                """);
        var bytes = new ByteArrayOutputStream();
        NbtIo.writeCompressed(raw, bytes);
        // 1.18.2 的模板资源目录是复数 structures/；只提供该路径，写错目录就读不到。
        var expected = new ResourceLocation("demo", "structures/cabin.nbt");
        var requested = new java.util.ArrayList<ResourceLocation>();
        ResourceProvider provider = id -> {
            requested.add(id);
            if (!id.equals(expected)) throw new FileNotFoundException(id.toString());
            return new SimpleResource("test", id, new ByteArrayInputStream(bytes.toByteArray()), null);
        };
        MissingTemplateBlocks.annotate(provider, new ResourceLocation("demo", "cabin"), data);
        assertEquals(java.util.List.of(expected), requested);
        var missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertEquals(1, missing.size());
        assertEquals("no_mod:cabinet[facing=south, open=false]", missing.get("1").getAsString());
        assertArrayEquals(new int[]{-1, -1}, data.cells);
    }
}
