package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndBiomeGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * 结构染色查询仅访问本次快照与匹配维度的群系源，不加载玩家所在世界的区块。
 *
 * <p>1.14.4 的方块染色回调接收 {@link BlockAndBiomeGetter}，群系由 {@code getBiome(pos)}
 * 提供；着色器查询的亮度/光照全部返回空值，不读取真实光照引擎。
 */
final class StructureTintView implements BlockAndBiomeGetter {
    private final StructureData data;

    StructureTintView(StructureData data) {
        this.data = data;
    }

    @Override
    public Biome getBiome(BlockPos pos) {
        return data.tintBiomes == null ? null : data.tintBiomes.getBiome(pos);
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

    @Override
    public int getBrightness(LightLayer layer, BlockPos pos) {
        return 0;
    }

    @Override
    public int getLightColor(BlockPos pos, int amount) {
        return 0;
    }

    @Override
    public boolean canSeeSky(BlockPos pos) {
        return false;
    }

    @Override
    public int getMaxBuildHeight() {
        return data.tintOrigin.getY() + data.sizeY;
    }

    @Override
    public int getMaxLightLevel() {
        return 15;
    }
}
