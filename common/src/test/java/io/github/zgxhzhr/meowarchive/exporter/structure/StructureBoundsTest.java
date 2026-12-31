package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StructureBoundsTest {
    @Test void oversizedStructureFocusesOnTheDensePieceClusterWithoutExceedingBudget() {
        // 复现 twilightforest:final_castle 原维度布局：2238x233x278，整座体积远超 32M。
        var huge = new BoundingBox(16000,0,16000,18237,232,16277);
        var pieces = new java.util.ArrayList<BoundingBox>();
        for (int i=0;i<20;i++) pieces.add(new BoundingBox(17000+i,10,16100,17010+i,60,16110));
        pieces.add(new BoundingBox(18200,10,16200,18230,60,16230));
        var window = StructureBounds.focusWindow(huge,32_000_000L,pieces);
        assertNotNull(window);
        assertTrue(StructureBounds.area(window)<=40_000);
        assertTrue(StructureBounds.area(window)*window.getYSpan()<=32_000_000L);
        assertEquals(huge.minY(),window.minY());
        assertEquals(huge.maxY(),window.maxY());
        assertTrue(window.isInside(new BlockPos(17005,30,16105)));
        assertFalse(window.isInside(new BlockPos(18215,30,16215)));
        assertNull(StructureBounds.focusWindow(huge,1000L,pieces));

        // 聚焦后的窗口仍要能取到地形预算窗口，才能重建原维度地貌（含地下部分）。
        var padded = new BoundingBox(window.minX()-16,-32,window.minZ()-16,
                window.maxX()+16,264,window.maxZ()+16);
        var terrain = StructureBounds.terrainWindow(window,padded,12_000_000L);
        assertNotNull(terrain);
        assertTrue(StructureBounds.area(terrain)<=40_000);
        assertTrue(StructureBounds.area(terrain)*terrain.getYSpan()<=12_000_000L);
    }
}
