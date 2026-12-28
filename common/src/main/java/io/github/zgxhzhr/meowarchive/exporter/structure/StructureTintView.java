package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

/**
 * 结构染色查询仅访问本次快照与匹配维度的群系源，不加载玩家所在世界的区块。
 *
 * <p>1.15.2 的方块染色回调接收 {@link BlockAndTintGetter}：群系不再由视图直接暴露，而是经
 * {@code getBlockTint(pos, resolver)} 用本次快照匹配的群系源按坐标解出群系再交给解析器；
 * 着色器查询的亮度/光照全部返回空值，不读取真实光照引擎。
 */
final class StructureTintView implements BlockAndTintGetter {
    private final StructureData data;

    StructureTintView(StructureData data) {
        this.data = data;
    }

    /** 按传入坐标从匹配维度的群系源取群系；越界也照常解析，与真实世界的群系查询一致。 */
    private Biome biomeAt(BlockPos pos) {
        return data.tintBiomes == null ? null
                : data.tintBiomes.getNoiseBiome(pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2);
    }

    @Override
    public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        Biome biome = biomeAt(pos);
        return biome == null ? 0xffffff : resolver.getColor(biome, pos.getX(), pos.getZ());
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

    /** 快照视图不提供真实光照引擎：亮度相关入口全部返回空值，避免读取玩家存档。 */
    @Override
    public LevelLightEngine getLightEngine() {
        return null;
    }

    @Override
    public int getBrightness(LightLayer layer, BlockPos pos) {
        return 0;
    }

    @Override
    public int getRawBrightness(BlockPos pos, int amount) {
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
