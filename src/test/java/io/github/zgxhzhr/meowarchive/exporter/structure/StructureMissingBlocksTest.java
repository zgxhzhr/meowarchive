package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructureMissingBlocksTest {
    private static NBTTagCompound props(String... pairs) {
        NBTTagCompound tag = new NBTTagCompound();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            tag.setString(pairs[i], pairs[i + 1]);
        }
        return tag;
    }

    private static NBTTagCompound block(int x, int y, int z, int state) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("state", state);
        tag.setTag("pos", new NBTTagIntArray(new int[]{x, y, z}));
        return tag;
    }

    private static NBTTagList blockList(NBTTagCompound... blocks) {
        NBTTagList list = new NBTTagList();
        for (NBTTagCompound block : blocks) {
            list.appendTag(block);
        }
        return list;
    }

    @Test
    void describeNormalizesIdAndSortsProperties() {
        // 无命名空间补 minecraft:；属性按 key 排序，逗号后带空格
        assertEquals("minecraft:stone", MissingTemplateBlocks.describe("stone", null));
        assertEquals("demo:cabinet[facing=south, open=false]",
                MissingTemplateBlocks.describe("demo:cabinet",
                        props("open", "false", "facing", "south")));
        assertEquals("demo:block", MissingTemplateBlocks.describe("demo:block", new NBTTagCompound()));
        assertNull(MissingTemplateBlocks.describe("bad name", null));
        assertNull(MissingTemplateBlocks.describe("demo:", null));
        assertNull(MissingTemplateBlocks.describe("", null));
        assertNull(MissingTemplateBlocks.describe(null, null));
    }

    @Test
    void collectOnlyUnknownValidEmptyCoordinates() {
        StructureData data = new StructureData(new ResourceLocation("demo", "probe"), 3, 2, 2);
        // (1,1,1) 最终格不空：被已注册方块占据
        data.cells[data.index(1, 1, 1)] = 0;
        String[] paletteMissing = {
                null,                                                    // 已注册
                "demo:missing_cabinet[facing=south, open=false]",       // 未注册
                null                                                     // 已注册（如空气）
        };
        NBTTagList blocks = blockList(
                block(0, 0, 0, 1),     // 未注册 + 合法 + 空 → 记录，key = 0
                block(2, 0, 1, 1),     // key = (0*2+1)*3+2 = 5
                block(1, 1, 1, 1),     // 最终格已占 → 不记录
                block(2, 1, 0, 0),     // 已注册 → 不记录
                block(3, 0, 0, 1),     // 越界 → 不记录
                block(-1, 0, 0, 1),    // 越界 → 不记录
                block(0, 0, 1, 2)      // 已注册（空气）→ 不记录
        );
        MissingTemplateBlocks.collect(data, blocks, paletteMissing, new int[]{3, 2, 2});
        assertNotNull(data.templateSource);
        JsonObject missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertEquals(2, missing.entrySet().size());
        assertEquals("demo:missing_cabinet[facing=south, open=false]", missing.get("0").getAsString());
        assertEquals("demo:missing_cabinet[facing=south, open=false]", missing.get("5").getAsString());
        // 只拾取，不改方块数与占位状态
        assertEquals(0, data.nonAirCount);
        assertEquals(-1, data.cells[data.index(0, 0, 0)]);
        assertEquals(0, data.cells[data.index(1, 1, 1)]);
        assertEquals(-1, data.cells[data.index(2, 0, 1)]);
    }

    @Test
    void collectRequiresMatchingSizeAndKeepsExistingSource() {
        StructureData data = new StructureData(new ResourceLocation("demo", "probe"), 3, 2, 2);
        String[] paletteMissing = {null, "demo:missing"};
        NBTTagList blocks = blockList(block(0, 0, 0, 1));
        // 尺寸不一致（解码尺寸被裁剪或 NBT 缺失）：不记录
        MissingTemplateBlocks.collect(data, blocks, paletteMissing, new int[]{4, 2, 2});
        MissingTemplateBlocks.collect(data, blocks, paletteMissing, null);
        assertNull(data.templateSource);
        assertFalse(data.templateSource != null && data.templateSource.has("missingBlocks"));

        // 已有模板来源信息时只追加 missingBlocks
        data.templateSource = new JsonObject();
        data.templateSource.addProperty("mode", "template");
        data.templateSource.addProperty("templates", 1);
        MissingTemplateBlocks.collect(data, blocks, paletteMissing, new int[]{3, 2, 2});
        assertEquals("template", data.templateSource.get("mode").getAsString());
        assertEquals(1, data.templateSource.getAsJsonObject("missingBlocks").entrySet().size());
    }

    @Test
    void collectSkipsWhenNoUnknownBlocks() {
        StructureData data = new StructureData(new ResourceLocation("demo", "probe"), 2, 1, 1);
        MissingTemplateBlocks.collect(data, blockList(block(0, 0, 0, 0)),
                new String[]{null}, new int[]{2, 1, 1});
        assertNull(data.templateSource);
        assertTrue(data.templateSource == null);
    }
}
