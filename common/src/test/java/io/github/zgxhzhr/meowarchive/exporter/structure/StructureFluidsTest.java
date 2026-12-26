package io.github.zgxhzhr.meowarchive.exporter.structure;


import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructureFluidsTest {
    @BeforeAll
    static void bootstrap() {

        Bootstrap.bootStrap();
    }

    @Test
    void bothBubbleDirectionsUseWaterGeometryOnly() {
        for (boolean drag : new boolean[]{true, false}) {
            net.minecraft.world.level.block.state.BlockState state = Blocks.BUBBLE_COLUMN.defaultBlockState().setValue(BlockStateProperties.DRAG, drag);
            assertTrue(StructureFluids.fluidOnly(state));
            assertTrue(state.getFluidState().getType().isSame(Fluids.WATER));
            assertEquals(0xFF3F76E4, StructureFluids.tint(state.getFluidState().getType(), -1));
        }
        assertTrue(StructureFluids.fluidOnly(Blocks.WATER.defaultBlockState()));
        assertTrue(StructureFluids.fluidOnly(Blocks.LAVA.defaultBlockState()));
    }

    @Test
    void waterloggedAndUnderwaterModelsRemainVisible() {
        net.minecraft.world.level.block.state.BlockState stairs = Blocks.OAK_STAIRS.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
        assertFalse(stairs.getFluidState().isEmpty());
        assertFalse(StructureFluids.fluidOnly(stairs));
        assertFalse(StructureFluids.fluidOnly(Blocks.SEAGRASS.defaultBlockState()));
        assertFalse(StructureFluids.fluidOnly(Blocks.KELP.defaultBlockState()));
    }

    @Test
    void flowingVariantsShareStillTexturesAndRespectArgb() {
        assertEquals("minecraft:block/water_still", StructureFluids.stillTexture(Fluids.FLOWING_WATER).toString());
        assertEquals("minecraft:block/lava_still", StructureFluids.stillTexture(Fluids.FLOWING_LAVA).toString());
        assertEquals(0xFF256687, StructureFluids.tint(Fluids.FLOWING_WATER, 0xFF256687));
        assertEquals(-1, StructureFluids.tint(Fluids.LAVA, -1));
    }

    @Test
    void grayWaterTexturesOnlyMatchVanillaWater() {
        assertTrue(StructureFluids.waterTexture(new ResourceLocation("minecraft:block/water_still")));
        assertTrue(StructureFluids.waterTexture(new ResourceLocation("minecraft:block/water_flow")));
        assertFalse(StructureFluids.waterTexture(new ResourceLocation("mod:block/water_flow")));
        assertFalse(StructureFluids.waterTexture(new ResourceLocation("minecraft:block/stone")));
        assertEquals(0xFF3F76E4, StructureFluids.tint(Fluids.WATER, 0xFFFFFF));
        assertEquals(0xFF123456, StructureFluids.tint(Fluids.WATER, 0x123456));
    }

    @Test
    void snapshotUsesVanillaFlowAndFaceOcclusion() {
        StructureData data = new StructureData(new ResourceLocation("test:water"), 3, 2, 1);
        data.states.add(Blocks.WATER.defaultBlockState());
        data.states.add(Blocks.WATER.defaultBlockState().setValue(BlockStateProperties.LEVEL, 3));
        data.states.add(Blocks.STONE.defaultBlockState());
        data.states.add(Blocks.GLASS.defaultBlockState());
        data.cells[1] = 0;
        data.cells[2] = 1;
        FluidView view = new FluidView(data);
        BlockPos pos = new BlockPos(1, 0, 0);
        assertTrue(view.getFluidState(pos).getFlow(view, pos).x > 0);
        data.cells[0] = 2;
        assertFalse(view.visible(pos, Direction.WEST, 0.85F));
        assertFalse(StructureFluids.waterOverlay(view.getBlockState(pos.west())));
        data.cells[0] = 3;
        assertTrue(StructureFluids.waterOverlay(view.getBlockState(pos.west())));
        assertTrue(view.visible(pos, Direction.WEST, 0.85F));
        assertTrue(view.getBlockState(pos.below()).isAir());
    }
}
