package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.util.ResourceLocation;
import org.junit.Test;

import static org.junit.Assert.*;

/** 稀疏体素存储的跨区段读写、删除、边界索引与体积上限回归。 */
public class StructureDataTest {
    /** 2048 * 64 * 272 = 35,651,584，超过 32M 密集上限。 */
    private static StructureData huge() {
        return new StructureData(new ResourceLocation("meowarchive", "huge"), 2048, 64, 272);
    }

    @Test
    public void oversizedVolumeUsesSparseSectionsAndKeepsCellIndexOrder() {
        StructureData data = huge();
        assertNull(data.cells);
        assertEquals(2048 * 64 * 272, data.cellCount());
        data.setCellAt(5, 2, 7, 0);
        data.setCellAt(2000, 30, 260, 1);
        data.setCellAt(16, 16, 16, 2);
        data.setCellAt(2000, 30, 260, -1);
        data.setCellAt(5, 2, 7, 3);
        assertEquals(3, data.cellAt(5, 2, 7));
        assertEquals(-1, data.cellAt(2000, 30, 260));
        assertEquals(2, data.cellAt(16, 16, 16));
        assertArrayEquals(new int[]{data.index(5, 2, 7), data.index(16, 16, 16)}, data.nonAirCells());
        data.setCell(0, 1);
        assertEquals(1, data.cell(0));
        assertEquals(3, data.nonAirCells().length);
        // 边缘索引：最大 x/y/z 落在最后一个区段的最后一格。
        int last = data.cellCount() - 1;
        data.setCell(last, 7);
        assertEquals(7, data.cell(last));
        assertEquals(7, data.cellAt(2047, 63, 271));
    }

    @Test
    public void sparseCopyAndDenseReuseLeaveNoResidue() {
        StructureData src = huge();
        src.setCellAt(100, 5, 100, 0);
        src.setCellAt(102, 7, 104, 1);
        StructureData dst = new StructureData(src.id, src.sizeX, src.sizeY, src.sizeZ);
        dst.copyCellsFrom(src);
        assertNull(dst.cells);
        assertEquals(0, dst.cellAt(100, 5, 100));
        assertEquals(1, dst.cellAt(102, 7, 104));
        assertEquals(2, dst.nonAirCells().length);
        dst.setCellAt(100, 5, 100, -1);
        assertEquals(1, dst.nonAirCells().length);

        // 大结构后接小结构：密集数组全部为 -1，没有上次残留。
        StructureData small = new StructureData(new ResourceLocation("meowarchive", "small"), 4, 4, 4);
        assertNotNull(small.cells);
        assertEquals(64, small.cellCount());
        for (int i : small.nonAirCells()) fail("新结构不应含非空气格");
        small.setCellAt(1, 2, 3, 2);
        assertEquals(2, small.cellAt(1, 2, 3));
        assertEquals(-1, small.cellAt(0, 0, 0));
    }

    @Test
    public void sparseDataCompactsAndCopiesAcrossBlocks() {
        StructureData src = huge();
        src.setCellAt(100, 5, 100, 0);
        src.setCellAt(102, 7, 104, 1);
        src.nonAirCount = 2;
        StructureData dst = StructureCapture.compact(src);
        assertEquals(3, dst.sizeX);
        assertEquals(3, dst.sizeY);
        assertEquals(5, dst.sizeZ);
        assertEquals(0, dst.cellAt(0, 0, 0));
        assertEquals(1, dst.cellAt(2, 2, 4));
        assertEquals(2, dst.nonAirCount);
    }

    @Test
    public void volumeBeyondSafetyLimitIsRejected() {
        try {
            new StructureData(new ResourceLocation("meowarchive", "too_big"), 800, 801, 626);
            fail("超过 4 亿格应拒绝");
        } catch (IllegalArgumentException expected) {
            // 预期行为
        }
    }
}
