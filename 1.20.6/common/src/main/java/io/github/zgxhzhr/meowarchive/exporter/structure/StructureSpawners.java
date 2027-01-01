package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.LinkedHashMap;
import java.util.Map;

/** 笼体由方块模型绘制。仅展示生物按生成数据与旋转参数共享一份局部模型。 */
final class StructureSpawners {
    private StructureSpawners() {
    }

    record Key(BlockState state, CompoundTag spawnData, double speed, long delay) {
    }

    record Group(CompoundTag tag, JsonArray offsets) {
    }

    static boolean handles(BlockState state) {
        return state.is(Blocks.SPAWNER);
    }

    static Map<Key, Group> collect(StructureData data, long gameTime) {
        Map<Key, Group> groups = new LinkedHashMap<>();
        data.blockEntities.forEach((cell, tag) -> {
            if (cell < 0 || cell >= data.cellCount()) return;
            int stateIndex = data.cell(cell);
            if (stateIndex < 0) return;
            BlockState state = data.states.get(stateIndex);
            if (!handles(state)) return;
            CompoundTag spawn = tag.getCompound("SpawnData");
            if (spawn.isEmpty()) return;
            long delay = tag.getShort("Delay");
            Key key = new Key(state, spawn, 1000, Math.max(0L, delay));
            Group group = groups.computeIfAbsent(key, k -> new Group(tag, new JsonArray()));
            group.offsets.add(cell % data.sizeX);
            group.offsets.add(cell / data.sizeX / data.sizeZ);
            group.offsets.add(cell / data.sizeX % data.sizeZ);
        });
        return groups;
    }
}
