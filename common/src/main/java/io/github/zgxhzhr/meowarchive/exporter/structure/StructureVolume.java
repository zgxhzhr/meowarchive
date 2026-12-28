package io.github.zgxhzhr.meowarchive.exporter.structure;

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import net.minecraft.world.level.block.LiquidBlock;

/** 结构快照的空间裁剪与边界清理，无需访问游戏世界。 */
final class StructureVolume {
    private StructureVolume() {
    }

    /** 读回区域带放置余量，裁到真正有方块的范围，输出尺寸才是结构本身的尺寸。 */
    static StructureData compact(StructureData src) {
        int sx = src.sizeX;
        int sy = src.sizeY;
        int sz = src.sizeZ;
        int minX = sx;
        int minY = sy;
        int minZ = sz;
        int maxX = -1;
        int maxY = -1;
        int maxZ = -1;
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    if (src.cells[src.index(x, y, z)] < 0) {
                        continue;
                    }
                    if (x < minX) {
                        minX = x;
                    }
                    if (x > maxX) {
                        maxX = x;
                    }
                    if (y < minY) {
                        minY = y;
                    }
                    if (y > maxY) {
                        maxY = y;
                    }
                    if (z < minZ) {
                        minZ = z;
                    }
                    if (z > maxZ) {
                        maxZ = z;
                    }
                }
            }
        }
        if (maxX < 0) {
            return src;
        }
        int nx = maxX - minX + 1;
        int ny = maxY - minY + 1;
        int nz = maxZ - minZ + 1;
        if (nx == sx && ny == sy && nz == sz) {
            return src;
        }
        StructureData dst = new StructureData(src.id, nx, ny, nz);
        dst.tintOrigin = src.tintOrigin.offset(minX, minY, minZ);
        dst.tintBiomes = src.tintBiomes;
        dst.generation = src.generation;
        dst.states.addAll(src.states);
        dst.meta = src.meta;
        dst.colors = src.colors;
        dst.terrainMissing = src.terrainMissing;
        dst.templateSource = src.templateSource;
        for (StructureData.EntitySnap entity : src.entities) {
            double ex = entity.x - minX;
            double ey = entity.y - minY;
            double ez = entity.z - minZ;
            if (ex < -0.5 || ey < -0.5 || ez < -0.5
                    || ex > nx + 0.5 || ey > ny + 1.5 || ez > nz + 0.5) {
                continue;
            }
            dst.entities.add(new StructureData.EntitySnap(entity.type, ex, ey, ez, entity.nbt));
        }
        for (int y = 0; y < ny; y++) {
            for (int z = 0; z < nz; z++) {
                System.arraycopy(src.cells, src.index(minX, y + minY, z + minZ),
                        dst.cells, dst.index(0, y, z), nx);
            }
        }
        for (java.util.Map.Entry<Integer, net.minecraft.nbt.CompoundTag> entry : src.blockEntities.entrySet()) {
            int cell = entry.getKey();
            int x = cell % sx;
            int z = (cell / sx) % sz;
            int y = cell / (sx * sz);
            if (x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ) continue;
            dst.blockEntities.put(dst.index(x - minX, y - minY, z - minZ), entry.getValue());
        }
        dst.nonAirCount = src.nonAirCount;
        return dst;
    }

    /** 只移除从六个面可达的液体方块。入队即标为空气，避免分配整份体素访问表。 */
    static void trimOpenFluid(StructureData data) {
        int sx = data.sizeX, sy = data.sizeY, sz = data.sizeZ;
        if (data.cells.length == 0) return;
        boolean[] liquid = new boolean[data.states.size()];
        boolean any = false;
        for (int i = 0; i < liquid.length; i++) {
            liquid[i] = data.states.get(i).getBlock() instanceof LiquidBlock;
            any |= liquid[i];
        }
        if (!any) return;
        IntArrayFIFOQueue queue = new IntArrayFIFOQueue();
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                int step = y == 0 || y == sy - 1 || z == 0 || z == sz - 1 ? 1 : Math.max(1, sx - 1);
                for (int x = 0; x < sx; x += step) {
                    enqueue(data, liquid, queue, data.index(x, y, z));
                }
            }
        }
        int plane = sx * sz;
        while (!queue.isEmpty()) {
            int i = queue.dequeueInt();
            int x = i % sx, z = i / sx % sz;
            if (x > 0) enqueue(data, liquid, queue, i - 1);
            if (x + 1 < sx) enqueue(data, liquid, queue, i + 1);
            if (z > 0) enqueue(data, liquid, queue, i - sx);
            if (z + 1 < sz) enqueue(data, liquid, queue, i + sx);
            if (i >= plane) enqueue(data, liquid, queue, i - plane);
            if (i + plane < data.cells.length) enqueue(data, liquid, queue, i + plane);
        }
    }

    private static void enqueue(StructureData data, boolean[] liquid, IntArrayFIFOQueue queue, int i) {
        int state = data.cells[i];
        if (state < 0 || state >= liquid.length || !liquid[state]) return;
        data.cells[i] = -1;
        if (data.nonAirCount > 0) data.nonAirCount--;
        queue.enqueue(i);
    }
}
