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
    /** 体素：下标 = (y * sizeZ + z) * sizeX + x，-1 表示空气。 */
    public final int[] cells;
    /** 方块实体 NBT，key 与 cells 的下标相同。 */
    public final Map<Integer, CompoundTag> blockEntities = new LinkedHashMap<>();
    /** 结构自带的实体。 */
    public final List<EntitySnap> entities = new ArrayList<>();
    public int nonAirCount;
    /** 仅用于按位置采样颜色，不可用作客户端世界的方块实体读取坐标。 */
    net.minecraft.core.BlockPos tintOrigin = net.minecraft.core.BlockPos.ZERO;
    net.minecraft.world.level.biome.BiomeManager tintBiomes;
    com.google.gson.JsonObject generation;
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
        this.cells = new int[sizeX * sizeY * sizeZ];
        java.util.Arrays.fill(this.cells, -1);
    }

    public int index(int x, int y, int z) {
        return (y * sizeZ + z) * sizeX + x;
    }

    public int cellCount() {
        return cells.length;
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
