package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.block.BlockLiquid;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.BlockPos;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 液面几何按状态和形状共享，原始快照与拾取信息保持不变。 */
final class StructureLiquidPlan {
    final StructureData data;
    final Map<Integer, Surface> surfaces = new HashMap<>();

    StructureLiquidPlan(StructureData source) {
        boolean found = false;
        for (IBlockState state : source.states) if (liquid(state)) found = true;
        if (!found) { data = source; return; }
        data = new StructureData(source.id, source.sizeX, source.sizeY, source.sizeZ);
        data.states.addAll(source.states);
        System.arraycopy(source.cells, 0, data.cells, 0, source.cells.length);
        data.blockEntities.putAll(source.blockEntities);
        data.entities.addAll(source.entities);
        data.meta = source.meta;
        data.templateSource = source.templateSource;
        data.colors = source.colors;
        data.terrainMissing = source.terrainMissing;
        data.nonAirCount = source.nonAirCount;
        data.offsetX = source.offsetX;
        data.offsetY = source.offsetY;
        data.offsetZ = source.offsetZ;
        data.borderCount = source.borderCount;
        data.borderStates.addAll(source.borderStates);
        data.borderFaces.addAll(source.borderFaces);
        Snapshot view = new Snapshot(source);
        Map<String, Integer> cache = new HashMap<>();
        for (int cell = 0; cell < source.cells.length; cell++) {
            int id = source.cells[cell];
            if (id < 0 || !liquid(source.states.get(id))) continue;
            int x = cell % source.sizeX, y = cell / source.sizeX / source.sizeZ;
            int z = cell / source.sizeX % source.sizeZ;
            BlockPos pos = new BlockPos(x, y, z);
            Material material = source.states.get(id).getBlock().getMaterial();
            Surface surface = new Surface();
            for (int side = 0; side < 6; side++) {
                BlockPos next = pos.offset(net.minecraft.util.EnumFacing.getFront(side));
                IBlockState neighbor = view.getBlockState(next);
                if (neighbor == null || !(neighbor.getBlock() instanceof BlockLiquid)
                        || material(neighbor) != material) surface.faces |= 1 << side;
            }
            if ((surface.faces & ~1) != 0) {
                for (int i = 0; i < 4; i++) {
                    surface.height[i] = corner(view, x + (i & 1), y, z + (i >> 1), material);
                }
                surface.angle = flowAngle(view, pos, material);
            }
            String key = id + ":" + surface.key();
            Integer index = cache.get(key);
            if (index == null) {
                index = data.states.size();
                data.states.add(source.states.get(id));
                cache.put(key, index);
                surfaces.put(index, surface);
            }
            data.cells[cell] = index;
        }
    }

    private static final class Snapshot {
        final StructureData data;
        Snapshot(StructureData data) { this.data = data; }
        IBlockState getBlockState(BlockPos pos) {
            int x = pos.getX(), y = pos.getY(), z = pos.getZ();
            if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) return null;
            int id = data.cells[data.index(x, y, z)];
            return id < 0 ? null : data.states.get(id);
        }
    }

    private static Material material(IBlockState state) {
        return state == null ? Material.air : state.getBlock().getMaterial();
    }

    private static boolean liquid(IBlockState state) {
        return state.getBlock() instanceof BlockLiquid
                && (state.getBlock().getMaterial() == Material.water || state.getBlock().getMaterial() == Material.lava);
    }

    private static float corner(Snapshot view, int x, int y, int z, Material material) {
        float depth = 0;
        int weight = 0;
        for (int i = 0; i < 4; i++) {
            BlockPos pos = new BlockPos(x - (i & 1), y, z - (i >> 1));
            IBlockState above = view.getBlockState(pos.up());
            if (above != null && above.getBlock() instanceof BlockLiquid && material(above) == material) return 1;
            IBlockState state = view.getBlockState(pos);
            if (state != null && material(state) == material && state.getBlock() instanceof BlockLiquid) {
                int level = state.getBlock().getMetaFromState(state);
                int w = level == 0 || level >= 8 ? 11 : 1;
                weight += w;
                depth += BlockLiquid.getLiquidHeightPercent(level) * w;
            } else if (!material(state).isSolid()) {
                weight++;
                depth++;
            }
        }
        return weight == 0 ? 0 : 1 - depth / weight;
    }

    private static int depth(Snapshot view, BlockPos pos, Material material) {
        IBlockState state = view.getBlockState(pos);
        if (state == null || material(state) != material || !(state.getBlock() instanceof BlockLiquid)) return -1;
        int level = state.getBlock().getMetaFromState(state);
        return level >= 8 ? 0 : level;
    }

    private static double flowAngle(Snapshot view, BlockPos pos, Material material) {
        int own = depth(view, pos, material);
        double dx = 0, dz = 0;
        for (net.minecraft.util.EnumFacing dir : net.minecraft.util.EnumFacing.Plane.HORIZONTAL) {
            BlockPos next = pos.offset(dir);
            int neighbor = depth(view, next, material);
            int delta;
            if (neighbor < 0) {
                if (material(view.getBlockState(next)).isSolid()) continue;
                int below = depth(view, next.down(), material);
                if (below < 0) continue;
                delta = below - (own - 8);
            } else {
                delta = neighbor - own;
            }
            dx += dir.getFrontOffsetX() * delta;
            dz += dir.getFrontOffsetZ() * delta;
        }
        return dx == 0 && dz == 0 ? -1000 : Math.atan2(dz, dx) - Math.PI / 2;
    }

    static final class Surface {
        int faces;
        double angle;
        final float[] height = new float[4];

        String key() {
            StringBuilder key = new StringBuilder().append(faces);
            for (float h : height) key.append(':').append(Math.round(h * 1000));
            return key.append(':').append(Math.round(angle * 8000)).toString();
        }

        void shape(List<StructureModelBuilder.Quad> quads, int flowingSprite) {
            if (quads.size() != 6) return;
            for (int side = 5; side >= 0; side--) {
                StructureModelBuilder.Quad q = quads.get(side);
                if ((faces & (1 << side)) == 0) { quads.remove(side); continue; }
                if (flowingSprite >= 0 && (side >= 2 || (side == 1 && angle > -999))) q.sprite = flowingSprite;
                for (int v = 0; v < 4; v++) {
                    int p = v * 3, t = v * 2;
                    int x = (int) q.xyz[p], z = (int) q.xyz[p + 2];
                    float h = q.xyz[p + 1] == 0 ? 0 : height[x + 2 * z];
                    q.xyz[p + 1] = h;
                    if (side >= 2) {
                        q.uv[t] = (1 - q.uv[t]) * 0.5F;
                        q.uv[t + 1] = (1 - h) * 0.5F;
                    } else if (side == 1 && angle > -999) {
                        double u = (x - 0.5) / 2, w = (z - 0.5) / 2;
                        q.uv[t] = (float) (0.5 + u * Math.cos(angle) + w * Math.sin(angle));
                        q.uv[t + 1] = (float) (0.5 + w * Math.cos(angle) - u * Math.sin(angle));
                    }
                }
            }
        }
    }
}
