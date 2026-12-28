package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

/** 结构染色查询仅访问本次快照和匹配维度的群系源，不加载玩家所在世界的区块。 */
final class StructureTintView implements BlockAndTintGetter {
    private final StructureData data;

    StructureTintView(StructureData data) {
        this.data = data;
    }

    @Override
    public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        return resolver.getColor(data.tintBiomes.getBiome(pos), pos.getX(), pos.getZ());
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        int x = pos.getX() - data.tintOrigin.getX();
        int y = pos.getY() - data.tintOrigin.getY();
        int z = pos.getZ() - data.tintOrigin.getZ();
        if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) {
            return Blocks.AIR.defaultBlockState();
        }
        int i = data.cells[data.index(x, y, z)];
        return i < 0 ? Blocks.AIR.defaultBlockState() : data.states.get(i);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    // 1.16.5 的 LevelLightEngine 没有 EMPTY。两种光照引擎都关闭，绝不查询玩家存档。
    private static final LevelLightEngine EMPTY_LIGHT = new LevelLightEngine(new LightChunkGetter() {
        @Override
        public BlockGetter getChunkForLighting(int x, int z) {
            return null;
        }

        @Override
        public BlockGetter getLevel() {
            return EmptyBlockGetter.INSTANCE;
        }
    }, false, false);

    @Override
    public float getShade(Direction direction, boolean shade) {
        if (!shade) {
            return 1f;
        }
        switch (direction) {
            case UP:
                return 1f;
            case DOWN:
                return 0.5f;
            case NORTH:
            case SOUTH:
                return 0.8f;
            case EAST:
            case WEST:
            default:
                return 0.6f;
        }
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return EMPTY_LIGHT;
    }
}
