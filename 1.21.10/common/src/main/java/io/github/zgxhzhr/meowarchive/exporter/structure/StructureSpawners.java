package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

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
        return state.is(Blocks.SPAWNER) || state.is(Blocks.TRIAL_SPAWNER);
    }

    static Map<Key, Group> collect(StructureData data, long gameTime) {
        Map<Key, Group> groups = new LinkedHashMap<>();
        data.blockEntities.forEach((cell, tag) -> {
            if (cell < 0 || cell >= data.cellCount()) return;
            int stateIndex = data.cell(cell);
            if (stateIndex < 0) return;
            BlockState state = data.states.get(stateIndex);
            if (!handles(state)) return;
            boolean trial = state.is(Blocks.TRIAL_SPAWNER);
            CompoundTag spawn = tag.getCompound(trial ? "spawn_data" : "SpawnData")
                    .orElseGet(CompoundTag::new);
            if (spawn.isEmpty()) return;
            double speed = trial ? state.getValue(BlockStateProperties.TRIAL_SPAWNER_STATE).spinningMobSpeed() : 1000;
            if (speed < 0) return;
            long delay = trial ? tag.getLong("next_mob_spawns_at").orElse(0L) - gameTime
                    : tag.getShort("Delay").orElse((short) 0);
            Key key = new Key(state, spawn, speed, Math.max(0L, delay));
            Group group = groups.computeIfAbsent(key, k -> new Group(tag, new JsonArray()));
            group.offsets.add(cell % data.sizeX);
            group.offsets.add(cell / data.sizeX / data.sizeZ);
            group.offsets.add(cell / data.sizeX % data.sizeZ);
        });
        return groups;
    }
}
