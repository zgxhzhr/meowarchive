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
    public final int[] cells;
    public final List<StateRef> states = new ArrayList<>();
    private final Map<StateRef, Integer> stateIds = new HashMap<>();
    /** 有方块实体的格子 → 方块实体 NBT。 */
    public final Map<Integer, NBTTagCompound> blockEntities = new LinkedHashMap<>();
    public final List<EntitySnap> entities = new ArrayList<>();
    public JsonObject meta;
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
        this.cells = new int[sizeX * sizeY * sizeZ];
        java.util.Arrays.fill(this.cells, -1);
    }

    public int index(int x, int y, int z) {
        return (y * sizeZ + z) * sizeX + x;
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
            cells[cell] = -1;
            return;
        }
        cells[cell] = stateId(new StateRef(block, meta));
        nonAirCount++;
    }

    public void set(int x, int y, int z, StateRef state) {
        int cell = index(x, y, z);
        if (state == null || state.block == null || state.block == Blocks.air) {
            cells[cell] = -1;
            return;
        }
        cells[cell] = stateId(state);
        nonAirCount++;
    }

    public static StructureData empty(ResourceLocation id) {
        return new StructureData(id, 1, 1, 1);
    }
}
