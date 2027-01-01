package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.github.zgxhzhr.meowarchive.exporter.structure.StructureModelBuilder.Quad;

/** 仅在烘焙阶段按液面形状拆分状态，快照和拾取用的方块 ID 保持不变。 */
final class StructureLiquids {
    final List<StructureData.StateRef> states;
    final Map<Integer, Surface> surfaces = new HashMap<>();
    /** 与快照同尺寸的烘焙体素表（稀疏安全）。 */
    final StructureData cells;

    StructureLiquids(StructureData data, World world, int ox, int oy, int oz) {
        states = new ArrayList<>(data.states);
        Map<Integer, Map<Long, Integer>> variants = new HashMap<>();
        for (int i = 0; i < states.size(); i++) {
            Block block = states.get(i).block;
            if (block instanceof BlockLiquid && (block.getMaterial() == Material.water
                    || block.getMaterial() == Material.lava)) variants.put(i, new HashMap<>());
        }
        if (variants.isEmpty()) {
            cells = data;
            return;
        }
        cells = new StructureData(data.id, data.sizeX, data.sizeY, data.sizeZ);
        cells.copyCellsFrom(data);
        Access access = new Access(data, world, ox, oy, oz);
        try {
            for (int cell : data.nonAirCells()) {
                int id = data.cell(cell);
                if (id < 0) continue;
                Map<Long, Integer> cache = variants.get(id);
                if (cache == null) continue;
                int x = cell % data.sizeX, y = cell / data.sizeX / data.sizeZ, z = cell / data.sizeX % data.sizeZ;
                Material material = states.get(id).block.getMaterial();
                int faces = 0;
                for (int side = 0; side < 6; side++) {
                    ForgeDirection d = ForgeDirection.getOrientation(side);
                    // 选区切面必须保留，即使选区外仍是水。
                    StructureData.StateRef neighbor = access.local(x + d.offsetX, y + d.offsetY, z + d.offsetZ);
                    if (neighbor == null || neighbor.block.getMaterial() != material) faces |= 1 << side;
                }
                Surface surface = new Surface(faces);
                if ((faces & ~1) != 0) {
                    for (int i = 0; i < 4; i++) {
                        surface.height[i] = cornerHeight(access, x + (i & 1), y, z + (i >> 1), material);
                    }
                    if ((faces & 2) != 0) surface.angle = BlockLiquid.getFlowDirection(access, x, y, z, material);
                }
                long key = surface.key();
                Integer index = cache.get(key);
                if (index == null) {
                    index = cache.isEmpty() ? id : states.size();
                    if (index == states.size()) states.add(states.get(id));
                    cache.put(key, index);
                    surfaces.put(index, surface);
                }
                cells.setCell(cell, index);
            }
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.warn("液面采样失败，未处理的格子使用原方块模型", e);
        }
    }

    // 按 RenderBlocks.getLiquidHeight 的权重取四格平均，无需实例化依赖图形环境的渲染器。
    private static float cornerHeight(IBlockAccess access, int x, int y, int z, Material material) {
        float depth = 0;
        int weight = 0;
        for (int i = 0; i < 4; i++) {
            int px = x - (i & 1), pz = z - (i >> 1);
            if (access.getBlock(px, y + 1, pz).getMaterial() == material) return 1;
            Material neighbor = access.getBlock(px, y, pz).getMaterial();
            if (neighbor == material) {
                int level = access.getBlockMetadata(px, y, pz);
                int w = level == 0 || level >= 8 ? 11 : 1;
                weight += w;
                depth += BlockLiquid.getLiquidHeightPercent(level) * w;
            } else if (!neighbor.isSolid()) {
                weight++;
                depth++;
            }
        }
        return 1 - depth / weight;
    }

    static final class Surface {
        final int faces;
        final float[] height = new float[4];
        double angle = -1000;

        Surface(int faces) { this.faces = faces; }

        // 六个面、四角高度（与输出相同的千分位精度）、流向分别占 6、40、16 位。
        long key() {
            long key = faces;
            for (float h : height) key = (key << 10) | Math.round(h * 1000);
            return (key << 16) | (angle < -999 ? 0 : 1 + Math.round((angle + 5) * 8000));
        }

        void append(List<Quad> out, int still, int flow) {
            boolean moving = angle > -999;
            for (int side = 0; side < 6; side++) {
                if ((faces & (1 << side)) == 0) continue;
                Quad q = StructureModelBuilder.cubeFace(side);
                q.sprite = side >= 2 || (side == 1 && moving) ? flow : still;
                q.tintIndex = 0;
                q.r = q.g = q.b = side == 0 ? 0.5F : side == 1 ? 1F : side < 4 ? 0.8F : 0.6F;
                for (int i = 0; i < 4; i++) {
                    int p = i * 3, t = i * 2;
                    int x = (int) q.xyz[p], z = (int) q.xyz[p + 2];
                    float h = q.xyz[p + 1] == 0 ? 0 : height[x + 2 * z];
                    q.xyz[p + 1] = h;
                    if (side >= 2) {
                        q.uv[t] = (1 - q.uv[t]) * 0.5F;
                        q.uv[t + 1] = (1 - h) * 0.5F;
                    } else if (side == 1 && moving) {
                        double u = (x - 0.5) / 2, v = (z - 0.5) / 2;
                        q.uv[t] = (float) (0.5 + u * Math.cos(angle) + v * Math.sin(angle));
                        q.uv[t + 1] = (float) (0.5 + v * Math.cos(angle) - u * Math.sin(angle));
                    }
                }
                out.add(q);
            }
        }
    }

    /** 原版液面和流向算法读取快照，只有选区边界外的高度采样才借用已加载的世界。 */
    private static final class Access implements IBlockAccess {
        final StructureData data;
        final World world;
        final int ox, oy, oz;

        Access(StructureData data, World world, int ox, int oy, int oz) {
            this.data = data;
            this.world = world;
            this.ox = ox;
            this.oy = oy;
            this.oz = oz;
        }

        boolean inside(int x, int y, int z) {
            return x >= 0 && x < data.sizeX && y >= 0 && y < data.sizeY && z >= 0 && z < data.sizeZ;
        }

        StructureData.StateRef local(int x, int y, int z) {
            int id = inside(x, y, z) ? data.cellAt(x, y, z) : -1;
            return id < 0 ? null : data.states.get(id);
        }

        public Block getBlock(int x, int y, int z) {
            if (world != null && !inside(x, y, z) && world.blockExists(ox+x, oy+y, oz+z))
                return world.getBlock(ox+x, oy+y, oz+z);
            StructureData.StateRef state = local(x, y, z);
            return state == null ? Blocks.air : state.block;
        }

        public int getBlockMetadata(int x, int y, int z) {
            if (world != null && !inside(x, y, z) && world.blockExists(ox+x, oy+y, oz+z))
                return world.getBlockMetadata(ox+x, oy+y, oz+z);
            StructureData.StateRef state = local(x, y, z);
            return state == null ? 0 : state.meta;
        }

        public boolean isAirBlock(int x, int y, int z) { return getBlock(x,y,z) == Blocks.air; }
        public boolean isSideSolid(int x, int y, int z, ForgeDirection side, boolean fallback) {
            return getBlock(x,y,z).isSideSolid(this, x,y,z,side);
        }
        public int getHeight() { return data.sizeY; }
        public TileEntity getTileEntity(int x, int y, int z) { return null; }
        public int getLightBrightnessForSkyBlocks(int x, int y, int z, int light) { return 0; }
        public int isBlockProvidingPowerTo(int x, int y, int z, int direction) { return 0; }
        public BiomeGenBase getBiomeGenForCoords(int x, int z) { return BiomeGenBase.plains; }
        public boolean extendedLevelsInChunkCache() { return false; }
    }
}
