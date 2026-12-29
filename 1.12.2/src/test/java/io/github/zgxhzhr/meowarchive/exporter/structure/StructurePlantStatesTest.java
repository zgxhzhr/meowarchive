package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.block.BlockDoublePlant;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import static org.junit.Assert.*;

public class StructurePlantStatesTest {
    @Test
    public void resolvesOnlyMatchingLowerHalvesFromSnapshot() {
        net.minecraft.init.Bootstrap.register();
        IBlockState base = Blocks.DOUBLE_PLANT.getDefaultState();
        IBlockState top = base.withProperty(BlockDoublePlant.HALF, BlockDoublePlant.EnumBlockHalf.UPPER);
        IBlockState fern = base.withProperty(BlockDoublePlant.VARIANT, BlockDoublePlant.EnumPlantType.FERN);
        IBlockState grass = base.withProperty(BlockDoublePlant.VARIANT, BlockDoublePlant.EnumPlantType.GRASS);
        StructureData data = new StructureData(new ResourceLocation("demo", "plants"), 3, 2, 1);
        data.set(0, 1, 0, top);
        data.set(1, 1, 0, top);
        data.set(2, 1, 0, top);
        data.set(0, 0, 0, fern);
        data.set(1, 0, 0, grass);
        StructureTintView view = new StructureTintView(data, 0, 0, 0, null);
        IBlockState a = StructureCapture.actualState(top, view, new BlockPos(0, 1, 0));
        IBlockState b = StructureCapture.actualState(top, view, new BlockPos(1, 1, 0));
        assertEquals(BlockDoublePlant.EnumPlantType.FERN, a.getValue(BlockDoublePlant.VARIANT));
        assertEquals(BlockDoublePlant.EnumPlantType.GRASS, b.getValue(BlockDoublePlant.VARIANT));
        assertNotEquals(a, b);
        assertSame(top, StructureCapture.actualState(top, view, new BlockPos(2, 1, 0)));
    }

    @Test
    public void cocoaRetainsEveryAgeAndDirection() {
        net.minecraft.init.Bootstrap.register();
        net.minecraft.block.BlockCocoa cocoa = (net.minecraft.block.BlockCocoa) Blocks.COCOA;
        java.util.Set<IBlockState> states = new java.util.HashSet<>();
        for (net.minecraft.util.EnumFacing facing : net.minecraft.util.EnumFacing.HORIZONTALS) {
            for (int age = 0; age < 3; age++) {
                IBlockState state = cocoa.getDefaultState()
                        .withProperty(net.minecraft.block.BlockCocoa.FACING, facing)
                        .withProperty(net.minecraft.block.BlockCocoa.AGE, age);
                IBlockState restored = cocoa.getStateFromMeta(cocoa.getMetaFromState(state));
                assertEquals(facing, restored.getValue(net.minecraft.block.BlockCocoa.FACING));
                assertEquals(Integer.valueOf(age), restored.getValue(net.minecraft.block.BlockCocoa.AGE));
                states.add(restored);
            }
        }
        assertEquals(12, states.size());
    }
}
