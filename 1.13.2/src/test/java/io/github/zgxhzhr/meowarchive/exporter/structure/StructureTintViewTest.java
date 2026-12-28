package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.util.ResourceLocation;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class StructureTintViewTest {
    @Test
    public void mapsWorldCoordinatesThroughOriginAndLimitsToSnapshot() {
        StructureData data = new StructureData(new ResourceLocation("demo", "probe"), 2, 2, 2);
        data.cells[data.index(1, 1, 1)] = 0;
        StructureTintView view = new StructureTintView(data, 10, 20, 30, null);
        // 结构坐标 (1,1,1) 对应快照格子；空位/越界不访问真实世界
        assertEquals(0, view.snapshotIndex(1, 1, 1));
        assertEquals(-1, view.snapshotIndex(0, 0, 0));
        assertEquals(-1, view.snapshotIndex(2, 0, 0));
        assertEquals(-1, view.snapshotIndex(0, 2, 0));
        assertEquals(-1, view.snapshotIndex(0, 0, 2));
        assertEquals(-1, view.snapshotIndex(-1, 0, 0));
        assertNull(view.stateAt(0, 0, 0));
        assertNull(view.stateAt(2, 0, 0));
    }
}
