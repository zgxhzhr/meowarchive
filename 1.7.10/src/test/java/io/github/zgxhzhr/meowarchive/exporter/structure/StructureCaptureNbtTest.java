package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.nbt.NBTTagInt;
import net.minecraft.nbt.NBTTagList;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class StructureCaptureNbtTest {
    /** 模拟生产环境：运行时只有 SRG 编号字段。 */
    static final class SrgHolder {
        @SuppressWarnings("unused")
        private final int field_74747_a = 7;
    }

    @Test
    void readsIntItemsFromNbtTagList() {
        NBTTagList list = new NBTTagList();
        list.appendTag(new NBTTagInt(3));
        list.appendTag(new NBTTagInt(42));
        assertEquals(3, StructureCapture.intAt(list, 0));
        assertEquals(42, StructureCapture.intAt(list, 1));
        assertEquals(0, StructureCapture.intAt(list, 5));
    }

    @Test
    void resolvesProductionSrgFieldName() throws Exception {
        Field field = StructureCapture.findField(SrgHolder.class, "tagList", "field_74747_a");
        assertNotNull(field);
        assertEquals(7, field.getInt(new SrgHolder()));
    }
}
