package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.fluid.IFluidState;
import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.shapes.VoxelShape;
import net.minecraft.world.EnumLightType;
import net.minecraft.world.IWorldReaderBase;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.border.WorldBorder;
import net.minecraft.world.dimension.Dimension;
import net.minecraft.world.gen.Heightmap;

import java.util.function.Predicate;

/**
 * 模板染色查询只访问本次结构快照和固定默认群系，不读取玩家所在世界的区块或群系。
 * 选区导出直接以真实世界为 {@link IWorldReaderBase} 并按真实世界原点取色，不经过此视图。
 */
final class StructureTintView implements IWorldReaderBase {
    private final StructureData data;
    private final int originX;
    private final int originY;
    private final int originZ;
    /** 仅用于光照/维度等非方块、非群系查询的上下文；可为 null。 */
    private final IWorldReaderBase parent;
    private Biome defaultBiome;

    StructureTintView(StructureData data, int originX, int originY, int originZ, IWorldReaderBase parent) {
        this.data = data;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.parent = parent;
    }

    private boolean inside(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < data.sizeX && y < data.sizeY && z < data.sizeZ;
    }

    /** 结构坐标 → 快照格子序号；越界或空气返回 -1。 */
    int snapshotIndex(int x, int y, int z) {
        if (!inside(x, y, z)) {
            return -1;
        }
        return data.cells[data.index(x, y, z)];
    }

    /** 结构坐标系内的状态；越界或空气返回 null。 */
    IBlockState stateAt(int x, int y, int z) {
        int index = snapshotIndex(x, y, z);
        return index < 0 ? null : data.states.get(index);
    }

    @Override
    public IBlockState getBlockState(BlockPos pos) {
        IBlockState state = stateAt(pos.getX() - originX, pos.getY() - originY, pos.getZ() - originZ);
        return state == null ? Blocks.AIR.getDefaultState() : state;
    }

    @Override
    public IFluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public boolean isAirBlock(BlockPos pos) {
        IBlockState state = stateAt(pos.getX() - originX, pos.getY() - originY, pos.getZ() - originZ);
        return state == null || state.isAir();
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
    public int getLightFor(EnumLightType type, BlockPos pos) {
        return parent != null ? parent.getLightFor(type, pos) : 0;
    }

    @Override
    public int getLightSubtracted(BlockPos pos, int amount) {
        return parent != null ? parent.getLightSubtracted(pos, amount) : 0;
    }

    @Override
    public boolean isChunkLoaded(int x, int z, boolean allowEmpty) {
        return true;
    }

    @Override
    public boolean canSeeSky(BlockPos pos) {
        return parent != null && parent.canSeeSky(pos);
    }

    @Override
    public int getHeight(Heightmap.Type type, int x, int z) {
        return parent != null ? parent.getHeight(type, x, z) : originY + data.sizeY;
    }

    @Override
    public EntityPlayer getClosestPlayer(double x, double y, double z, double distance,
                                         Predicate<Entity> predicate) {
        return null;
    }

    @Override
    public int getSkylightSubtracted() {
        return parent != null ? parent.getSkylightSubtracted() : 0;
    }

    @Override
    public WorldBorder getWorldBorder() {
        return parent != null ? parent.getWorldBorder() : null;
    }

    @Override
    public int getStrongPower(BlockPos pos, EnumFacing direction) {
        return 0;
    }

    @Override
    public boolean checkNoEntityCollision(Entity entity, VoxelShape shape) {
        // 快照视图没有实体，全部视为无碰撞。
        return true;
    }

    @Override
    public boolean isRemote() {
        return true;
    }

    @Override
    public int getSeaLevel() {
        return parent != null ? parent.getSeaLevel() : 63;
    }

    @Override
    public Dimension getDimension() {
        return parent != null ? parent.getDimension() : null;
    }
}
