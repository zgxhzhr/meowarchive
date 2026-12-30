package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.block.BlockDynamicLiquid;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import org.junit.Test;

import static org.junit.Assert.*;

public class StructureLiquidPlanTest {
    private static class TestLiquid extends BlockDynamicLiquid {
        TestLiquid(Material material) { super(material); }
    }

    @Test
    public void sharesSurfacesAndKeepsDifferentFluidsAndSelectionEdges() {
        net.minecraft.init.Bootstrap.register();
        BlockDynamicLiquid water = new TestLiquid(Material.WATER);
        BlockDynamicLiquid lava = new TestLiquid(Material.LAVA);
        IBlockState source = water.getDefaultState().withProperty(BlockLiquid.LEVEL, 0);
        IBlockState flowing = water.getDefaultState().withProperty(BlockLiquid.LEVEL, 3);
        StructureData data = new StructureData(new ResourceLocation("demo", "liquid"), 4, 1, 1);
        data.cells[0] = data.stateId(source);
        data.cells[1] = data.stateId(flowing);
        data.cells[2] = data.stateId(lava.getDefaultState().withProperty(BlockLiquid.LEVEL, 0));
        data.nonAirCount = 3;
        StructureLiquidPlan plan = new StructureLiquidPlan(data);
        StructureLiquidPlan.Surface first = plan.surfaces.get(plan.data.cells[0]);
        StructureLiquidPlan.Surface second = plan.surfaces.get(plan.data.cells[1]);
        StructureLiquidPlan.Surface third = plan.surfaces.get(plan.data.cells[2]);
        assertNotNull(first);
        assertNotNull(second);
        assertNotNull(third);
        assertEquals(0, first.faces & (1 << EnumFacing.EAST.getIndex()));
        assertEquals(0, second.faces & (1 << EnumFacing.WEST.getIndex()));
        assertTrue((second.faces & (1 << EnumFacing.EAST.getIndex())) != 0);
        assertTrue((third.faces & (1 << EnumFacing.WEST.getIndex())) != 0);
        assertTrue((first.faces & (1 << EnumFacing.WEST.getIndex())) != 0);
        assertTrue(first.height[0] > 0 && first.height[0] <= 1);
        assertEquals(3, data.nonAirCount);
        assertEquals(0, data.cells[0]);
        assertEquals(1, data.cells[1]);
    }
}
