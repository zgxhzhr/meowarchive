package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructureDataTest {
    @Test
    void oversizedVolumeUsesSparseSectionsAndKeepsCellIndexOrder() {
        // 体积 34M 超过密集上限；实际只有少量方块，不应分配 34M 的 int[]。
        StructureData data = new StructureData(
                new ResourceLocation("meowarchive", "huge"), 2048, 64, 272);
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
    }

    @Test
    void sparseDataCompactsAndCopiesAcrossBlocks() {
        StructureData src = new StructureData(
                new ResourceLocation("meowarchive", "huge"), 2048, 64, 272);
        src.setCellAt(100, 5, 100, 0);
        src.setCellAt(102, 7, 104, 1);
        src.nonAirCount = 2;
        StructureData dst = StructureVolume.compact(src);
        assertEquals(3, dst.sizeX);
        assertEquals(3, dst.sizeY);
        assertEquals(5, dst.sizeZ);
        assertEquals(0, dst.cellAt(0, 0, 0));
        assertEquals(1, dst.cellAt(2, 2, 4));
        assertEquals(2, dst.nonAirCount);
    }
}
