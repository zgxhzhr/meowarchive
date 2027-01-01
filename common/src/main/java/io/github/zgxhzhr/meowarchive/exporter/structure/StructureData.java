package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一个结构被放置进虚空维度后读回来的快照。
 *
 * <p>方块状态不序列化成字符串：结构放置与读取都在同一个 JVM 里，
 * 客户端可以直接拿 {@link BlockState} 去烘焙模型。
 */
public final class StructureData {
    public final ResourceLocation id;
    public final int sizeX;
    public final int sizeY;
    public final int sizeZ;
    /** 去重后的方块状态表，cells 里存的就是它的下标。 */
    public final List<BlockState> states = new ArrayList<>();
    /**
     * 小体积结构的密集体素表：下标 = (y * sizeZ + z) * sizeX + x，-1 表示空气。
     * 体积超过 {@link #DENSE_LIMIT} 的超大结构保持 null，改用 16×16×16 区段按需分配，
     * 避免像跨上百区块的城堡用一整块上百 MB 的数组装下大段空白。
     * 生产代码请走 {@link #cellAt}/{@link #setCellAt}/{@link #nonAirCells()}。
     */
    public final int[] cells;
    /** 超过这个体积就改用区段稀疏存储。 */
    static final long DENSE_LIMIT = 32_000_000L;
    /** 稀疏存储：每个区段 4096 格，未写入的区段保持 null。 */
    private final int secX, secY, secZ;
    private final int[][] sections;
    /** 非空气格下标缓存，按 (y, z, x) 升序。 */
    private int[] nonAirCache;
    /** 方块实体 NBT，key 与 cells 的下标相同。 */
    public final Map<Integer, CompoundTag> blockEntities = new LinkedHashMap<>();
    /** 结构自带的实体。 */
    public final List<EntitySnap> entities = new ArrayList<>();
    public int nonAirCount;
    /** 仅用于按位置采样颜色，不可用作客户端世界的方块实体读取坐标。 */
    net.minecraft.core.BlockPos tintOrigin = net.minecraft.core.BlockPos.ZERO;
    net.minecraft.world.level.biome.BiomeManager tintBiomes;
    com.google.gson.JsonObject generation;
    com.google.gson.JsonObject skyProfile;
    /** 直接由模板布局合成时的来源信息；游戏内放置生成的结构为 null。 */
    public com.google.gson.JsonObject templateSource;
    /** 群系/维度的定义 JSON，普通结构为 null。 */
    public com.google.gson.JsonObject meta;
    /** 群系色卡（名称 → #RRGGBB），普通结构为 null。 */
    public com.google.gson.JsonObject colors;
    /** true = 没取到地形切片，只有元数据。 */
    public boolean terrainMissing;
    boolean terrainRegion;
    TerrainBiomes terrainBiomes;

    /**
     * 选区六个面紧邻外侧的非空气方块，去重后最多留几项就够提示用了。
     *
     * <p>多方块机器常常比肉眼选的框大一圈：顶盖、管道、贴墙的接口都在选框外面。
     * 这些方块的位置只要不是空气，导出的外观就必然和游戏里不一样，
     * 所以读选区时顺手记一下，导出结束时直接告诉用户该往哪个方向扩。
     */
    public final java.util.List<BlockState> borderStates = new java.util.ArrayList<>();
    /** 六个面外侧的非空气方块总数。 */
    public int borderCount;
    /** 哪些面贴着方块：0..5 对应 {@code Direction.values()} 的顺序。 */
    public final java.util.Set<Integer> borderFaces = new java.util.LinkedHashSet<>();

    public StructureData(ResourceLocation id, int sizeX, int sizeY, int sizeZ) {
        this.id = id;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        long total = (long) sizeX * sizeY * sizeZ;
        if (total > Integer.MAX_VALUE) {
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
     * 全部非空气格的下标，按 global index（y、z、x）升序。缓存到下次写入失效。
     * 用它可以避免遍历上百兆体积里的空白区。
     */
    public int[] nonAirCells() {
        if (cells != null) {
            // 密集数组可能被测试或旧代码直接写入，不能长期缓存，每次按当前内容重扫。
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
        // 上面的循环顺序是 y、z 区段、x 区段，跨区段时 x 不连续；排一次保证升序。
        java.util.Arrays.sort(result);
        return nonAirCache = result;
    }

    /** 结构里的一个实体：类型、相对结构原点的位置、SNBT。 */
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
            this.nbt = nbt;
        }
    }
}
