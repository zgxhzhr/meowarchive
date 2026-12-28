package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.Biome;

/**
 * 模板染色查询只访问本次结构快照和固定默认群系，不读取玩家所在世界的区块或群系。
 * 选区导出直接以真实世界为 {@link IBlockAccess} 并按真实世界原点取色，不经过此视图。
 */
final class StructureTintView implements IBlockAccess {
    private final StructureData data;
    private final int originX;
    private final int originY;
    private final int originZ;
    /** 仅用于世界类型等非方块/群系查询；可为 null。 */
    private final IBlockAccess parent;
    private Biome defaultBiome;

    StructureTintView(StructureData data, int originX, int originY, int originZ, IBlockAccess parent) {
        this.data = data;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.parent = parent;
    }

    private boolean inside(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < data.sizeX && y < data.sizeY && z < data.sizeZ;
    }

    /** 结构坐标系内的状态；越界或空气返回 null。 */
    IBlockState stateAt(int x, int y, int z) {
        if (!inside(x, y, z)) {
            return null;
        }
        int index = data.cells[data.index(x, y, z)];
        return index < 0 ? null : data.states.get(index);
    }

    @Override
    public IBlockState getBlockState(BlockPos pos) {
        IBlockState state = stateAt(pos.getX() - originX, pos.getY() - originY, pos.getZ() - originZ);
        return state == null ? Blocks.AIR.getDefaultState() : state;
    }

    @Override
    public boolean isAirBlock(BlockPos pos) {
        IBlockState state = stateAt(pos.getX() - originX, pos.getY() - originY, pos.getZ() - originZ);
        return state == null || state.getBlock() == Blocks.AIR;
    }

    @Override
    public Biome getBiome(BlockPos pos) {
        // 旧版裸模板没有源维度群系快照：固定平原，保证同一模板在不同位置取色一致。
        if (defaultBiome == null) {
            defaultBiome = Biomes.PLAINS;
        }
        return defaultBiome;
    }

    @Override
    public TileEntity getTileEntity(BlockPos pos) {
        // 快照不持有真实方块实体实例。
        return null;
    }

    @Override
    public int getCombinedLight(BlockPos pos, int lightValue) {
        return parent != null ? parent.getCombinedLight(pos, lightValue) : lightValue;
    }

    @Override
    public int getStrongPower(BlockPos pos, EnumFacing direction) {
        return 0;
    }

    @Override
    public WorldType getWorldType() {
        return parent != null ? parent.getWorldType() : WorldType.DEFAULT;
    }

    @Override
    public boolean isSideSolid(BlockPos pos, EnumFacing side, boolean defaultValue) {
        return parent != null ? parent.isSideSolid(pos, side, defaultValue) : defaultValue;
    }
}
