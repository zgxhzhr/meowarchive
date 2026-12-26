package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.Shapes;

/** 让原版流向和面遮挡查询读取结构快照，不访问或修改玩家世界。 */
final class FluidView implements BlockGetter {
    final StructureData data;

    FluidView(StructureData data) {
        this.data = data;
    }
    StructureData data() { return data; }
    public int getHeight() { return data.sizeY; }
    public int getMinBuildHeight() { return 0; }
    @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
    @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        if (x >= 0 && x < data.sizeX && y >= 0 && y < data.sizeY && z >= 0 && z < data.sizeZ) {
            int state = data.cells[data.index(x, y, z)];
            if (state >= 0) return data.states.get(state);
        }
        return Blocks.AIR.defaultBlockState();
    }

    boolean visible(BlockPos pos, Direction face, float height) {
        return !occluded(pos, face.getOpposite(), 1) && !occluded(pos.relative(face), face, height);
    }

    boolean occluded(BlockPos pos, Direction face, float height) {
        BlockState state = getBlockState(pos);
        return state.canOcclude() && Shapes.blockOccudes(Shapes.box(0, 0, 0, 1, height, 1),
                state.getOcclusionShape(this, pos), face);
    }
}
