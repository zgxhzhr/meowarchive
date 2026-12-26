package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructureSpawnersTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static CompoundTag tag(String mob, int delay) {
        CompoundTag entity = new CompoundTag();
        entity.putString("id", mob);
        CompoundTag data = new CompoundTag();
        data.put("entity", entity);
        CompoundTag tag = new CompoundTag();
        tag.put("SpawnData", data);
        tag.putShort("Delay", (short) delay);
        return tag;
    }

    @Test
    void identicalCagesShareOnlyMatchingDisplays() {
        var data = new StructureData(ResourceLocation.parse("test:spawners"), 3, 2, 2);
        data.states.add(Blocks.SPAWNER.defaultBlockState());
        for (int cell : new int[]{0, 1, 2, 8, 11}) data.cells[cell] = 0;
        data.blockEntities.put(0, tag("minecraft:skeleton", 20));
        data.blockEntities.put(1, tag("minecraft:slime", 20));
        data.blockEntities.put(2, tag("minecraft:skeleton", 60));
        data.blockEntities.put(8, new CompoundTag());
        var other = tag("minecraft:skeleton", 20);
        other.putInt("x", 100);
        data.blockEntities.put(11, other);
        var groups = StructureSpawners.collect(data, 1000);
        assertEquals(3, groups.size());
        assertEquals("[0,0,0,2,1,1]", groups.values().iterator().next().offsets().toString());
        assertFalse(StructureSpawners.handles(Blocks.CHEST.defaultBlockState()));
    }

    @Test
    void trialSpawnerUsesRemainingTimeAndHonorsInactiveState() {
        var data = new StructureData(ResourceLocation.parse("test:trial"), 2, 1, 1);
        var trial = Blocks.TRIAL_SPAWNER.defaultBlockState();
        data.states.add(trial.setValue(BlockStateProperties.TRIAL_SPAWNER_STATE, TrialSpawnerState.ACTIVE));
        data.states.add(trial.setValue(BlockStateProperties.TRIAL_SPAWNER_STATE, TrialSpawnerState.INACTIVE));
        var tag = new CompoundTag();
        tag.put("spawn_data", tag("minecraft:slime", 0).getCompound("SpawnData").orElseThrow());
        tag.putLong("next_mob_spawns_at", 2070);
        for (int cell = 0; cell < 2; cell++) {
            data.cells[cell] = cell;
            data.blockEntities.put(cell, tag);
        }
        var groups = StructureSpawners.collect(data, 2000);
        assertEquals(1, groups.size());
        assertEquals(70, groups.keySet().iterator().next().delay());
        assertEquals("[0,0,0]", groups.values().iterator().next().offsets().toString());
    }

    @Test
    void displayAloneEnablesAnimation() {
        StructureMotion motion = new StructureMotion();
        JsonObject json = new JsonObject();
        JsonArray offsets = JsonParser.parseString("[2,1,0]").getAsJsonArray();
        JsonArray faces = new JsonArray();
        for (int i = 0; i < 23; i++) faces.add(0);
        motion.spawner(offsets, 1000, 20, faces, new JsonArray());
        motion.write(json, index -> fail("No texture animation expected"));
        var record = json.getAsJsonObject("motion").getAsJsonArray("spawners").get(0).getAsJsonObject();
        assertEquals(offsets, record.get("offsets"));
        assertEquals(20, record.get("delay").getAsInt());
        assertEquals(23, record.getAsJsonArray("q").size());
    }
}
