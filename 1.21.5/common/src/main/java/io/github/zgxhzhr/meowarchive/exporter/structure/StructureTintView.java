package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

/** 结构染色查询仅访问本次快照和匹配维度的群系源，不加载玩家所在世界的区块。 */
record StructureTintView(StructureData data) implements BlockAndTintGetter {
    @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        return resolver.getColor(data.tintBiomes.getBiome(pos).value(), pos.getX(), pos.getZ());
    }

    @Override public BlockState getBlockState(BlockPos pos) {
        int x = pos.getX() - data.tintOrigin.getX();
        int y = pos.getY() - data.tintOrigin.getY();
        int z = pos.getZ() - data.tintOrigin.getZ();
        if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) {
            return Blocks.AIR.defaultBlockState();
        }
        int i = data.cells[data.index(x, y, z)];
        return i < 0 ? Blocks.AIR.defaultBlockState() : data.states.get(i);
    }

    @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
    @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
    @Override public int getHeight() { return data.sizeY; }
    @Override public int getMinY() { return data.tintOrigin.getY(); }

    @Override public float getShade(Direction direction, boolean shade) {
        if (!shade) return 1f;
        return switch (direction) {
            case UP -> 1f;
            case DOWN -> 0.5f;
            case NORTH, SOUTH -> 0.8f;
            case EAST, WEST -> 0.6f;
        };
    }

    // 1.21.2 提供关闭全部光照引擎的 EMPTY，不查询玩家存档。
    @Override public LevelLightEngine getLightEngine() { return LevelLightEngine.EMPTY; }
}
