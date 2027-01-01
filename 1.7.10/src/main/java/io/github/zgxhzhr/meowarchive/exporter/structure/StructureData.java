package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一份待导出的结构快照：尺寸、方块状态格、方块实体与实体。
 * 1.7.10 没有 IBlockState，方块状态退化为「方块 + 元数据」组合。
 */
public final class StructureData {
    /** 1.7.10 的方块状态：方块 + 元数据。 */
    public static final class StateRef {
        public final Block block;
        public final int meta;
        // 双格植物的上半截只记录朝向，品种参与模型去重，但不改变原始方块 ID。
        final int lowerPlantMeta;

        public StateRef(Block block, int meta) {
            this(block, meta, -1);
        }

        StateRef(Block block, int meta, int lowerPlantMeta) {
            this.lowerPlantMeta = lowerPlantMeta;
            this.block = block;
            this.meta = meta;
        }

        public String id() {
            String name = Block.blockRegistry.getNameForObject(block);
            if (name == null) {
                name = block.getUnlocalizedName();
            }
            return meta == 0 ? name : name + "@" + meta;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof StateRef)) {
                return false;
            }
            StateRef other = (StateRef) o;
            return block == other.block && meta == other.meta && lowerPlantMeta == other.lowerPlantMeta;
        }

        @Override
        public int hashCode() {
            return (System.identityHashCode(block) * 31 + meta) * 31 + lowerPlantMeta;
        }

        @Override
        public String toString() {
            return id();
        }
    }

    public static final class EntitySnap {
        public final ResourceLocation type;
        public final double x;
        public final double y;
        public final double z;
        public final String nbt;

        public EntitySnap(ResourceLocation type, double x, double y, double z, String nbt) {
            this.type = type;
            this.x = x;
            this.y = y;
            this.z = z;
            this.nbt = nbt == null ? "" : nbt;
        }
    }

    public final ResourceLocation id;
    public final int sizeX;
    public final int sizeY;
    public final int sizeZ;
    /** 每格的状态序号，-1 表示空气。索引见 {@link #index(int, int, int)}。 */
    public int[] cells;
    /** 超过这个体积就改用区段稀疏存储；超过 4 亿格仍 refuse，避免索引溢出。 */
    static final long DENSE_LIMIT = 32_000_000L;
    static final long MAX_STRUCTURE_VOLUME = 400_000_000L;
    private final int secX, secY, secZ;
    private final int[][] sections;
    private int[] nonAirCache;

    public final List<StateRef> states = new ArrayList<>();
    private final Map<StateRef, Integer> stateIds = new HashMap<>();
    /** 有方块实体的格子 → 方块实体 NBT。 */
    public final Map<Integer, NBTTagCompound> blockEntities = new LinkedHashMap<>();
    public final List<EntitySnap> entities = new ArrayList<>();
    public JsonObject meta;
    /** 来源维度与代表群系的天空/昼夜采样，缺省保持旧预览预设。 */
    public JsonObject skyProfile;
    /** 模板来源信息；单模板缺失方块记录在 {@code missingBlocks} 中。 */
    public JsonObject templateSource;
    public JsonObject colors;
    public boolean terrainMissing;
    public int nonAirCount;
    /** 选区六个面外紧贴选区的非空气方块统计。 */
    public int borderCount;
    public final List<StateRef> borderStates = new ArrayList<>();
    public final List<Integer> borderFaces = new ArrayList<>();
    /** 裁剪后相对原始选区的偏移。 */
    public int offsetX;
    public int offsetY;
    public int offsetZ;

    public StructureData(ResourceLocation id, int sizeX, int sizeY, int sizeZ) {
        this.id = id;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        long total = (long) sizeX * sizeY * sizeZ;
        if (total > MAX_STRUCTURE_VOLUME) {
            throw new IllegalArgumentException("结构体积过大（" + sizeX + "x" + sizeY + "x" + sizeZ + "）");
        }
        if (total <= DENSE_LIMIT) {
            this.cells = new int[(int) total];
            java.util.Arrays.fill(this.cells, -1);
            this.secX = this.secY = this.secZ = 0;
            this.sections = null;
        } else {
            this.cells = null;
            this.secX = (sizeX + 15) >> 4;
            this.secY = (sizeY + 15) >> 4;
            this.secZ = (sizeZ + 15) >> 4;
            this.sections = new int[secX * secY * secZ][];
        }
    }

    public int index(int x, int y, int z) {
        return (y * sizeZ + z) * sizeX + x;
    }

    /** 总格数，稀疏存储时与 sizeX*sizeY*sizeZ 相同。 */
    public int cellCount() {
        return cells != null ? cells.length : sizeX * sizeY * sizeZ;
    }

    /** 读取体素状态下标（-1 为空气）。 */
    public int cell(int index) {
        if (cells != null) return cells[index];
        int x = index % sizeX;
        int rest = index / sizeX;
        int z = rest % sizeZ;
        int y = rest / sizeZ;
        return cellAt(x, y, z);
    }

    /** 按坐标读取体素状态下标（-1 为空气）。 */
    public int cellAt(int x, int y, int z) {
        if (cells != null) return cells[(y * sizeZ + z) * sizeX + x];
        int section = ((y >> 4) * secZ + (z >> 4)) * secX + (x >> 4);
        int[] data = sections[section];
        if (data == null) return -1;
        return data[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)];
    }

    /** 写入体素状态下标；null 区段在首次写入非空气时分配。 */
    public void setCell(int index, int value) {
        if (cells != null) {
            cells[index] = value;
            nonAirCache = null;
            return;
        }
        int x = index % sizeX;
        int rest = index / sizeX;
        int z = rest % sizeZ;
        int y = rest / sizeZ;
        setCellAt(x, y, z, value);
    }

    /** 按坐标写入体素状态下标。 */
    public void setCellAt(int x, int y, int z, int value) {
        if (cells != null) {
            cells[(y * sizeZ + z) * sizeX + x] = value;
            nonAirCache = null;
            return;
        }
        int section = ((y >> 4) * secZ + (z >> 4)) * secX + (x >> 4);
        int local = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
        int[] data = sections[section];
        if (value < 0) {
            if (data != null) data[local] = -1;
        } else {
            if (data == null) {
                data = new int[4096];
                java.util.Arrays.fill(data, -1);
                sections[section] = data;
            }
            data[local] = value;
        }
        nonAirCache = null;
    }

    /**
     * 全部非空气格下标，按 global index（y、z、x）升序。缓存到下次写入失效。
     * 避免遍历上百兆体积里的空白区。
     */
    public int[] nonAirCells() {
        if (cells != null) {
            int count = 0;
            for (int value : cells) if (value >= 0) count++;
            int[] result = new int[count];
            int n = 0;
            for (int i = 0; i < cells.length; i++) if (cells[i] >= 0) result[n++] = i;
            return result;
        }
        int[] cached = nonAirCache;
        if (cached != null) return cached;
        int count = 0;
        for (int[] data : sections) {
            if (data == null) continue;
            for (int value : data) if (value >= 0) count++;
        }
        int[] result = new int[count];
        int n = 0;
        for (int sy = 0; sy < secY; sy++) {
            int yBase = sy << 4;
            for (int ly = 0; ly < 16 && yBase + ly < sizeY; ly++) {
                int y = yBase + ly;
                for (int sz = 0; sz < secZ; sz++) {
                    int zBase = sz << 4;
                    for (int sx = 0; sx < secX; sx++) {
                        int[] data = sections[(sy * secZ + sz) * secX + sx];
                        if (data == null) continue;
                        int xBase = sx << 4;
                        for (int lz = 0; lz < 16 && zBase + lz < sizeZ; lz++) {
                            int z = zBase + lz;
                            int row = (ly << 8) | (lz << 4);
                            int prefix = (y * sizeZ + z) * sizeX + xBase;
                            for (int lx = 0; lx < 16 && xBase + lx < sizeX; lx++) {
                                if (data[row | lx] >= 0) result[n++] = prefix + lx;
                            }
                        }
                    }
                }
            }
        }
        java.util.Arrays.sort(result);
        return nonAirCache = result;
    }

    /** 将另一份快照的体素表复制到本对象，保留密集/稀疏存储形态。 */
    void copyCellsFrom(StructureData src) {
        if (src.cells != null) {
            for (int i : src.nonAirCells()) setCell(i, src.cells[i]);
        } else {
            for (int i : src.nonAirCells()) setCell(i, src.cell(i));
        }
    }

    public int stateId(StateRef state) {
        Integer existing = stateIds.get(state);
        if (existing != null) {
            return existing;
        }
        int id = states.size();
        states.add(state);
        stateIds.put(state, id);
        return id;
    }

    public void set(int x, int y, int z, Block block, int meta) {
        int cell = index(x, y, z);
        if (block == null || block == Blocks.air) {
            setCell(cell, -1);
            return;
        }
        setCell(cell, stateId(new StateRef(block, meta)));
        nonAirCount++;
    }

    public void set(int x, int y, int z, StateRef state) {
        int cell = index(x, y, z);
        if (state == null || state.block == null || state.block == Blocks.air) {
            setCell(cell, -1);
            return;
        }
        setCell(cell, stateId(state));
        nonAirCount++;
    }

    public static StructureData empty(ResourceLocation id) {
        return new StructureData(id, 1, 1, 1);
    }
}
