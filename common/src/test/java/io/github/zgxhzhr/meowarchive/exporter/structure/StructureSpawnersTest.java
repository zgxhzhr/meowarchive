package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructureSpawnersTest {
    @BeforeAll
    static void bootstrap() {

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
        StructureData data = new StructureData(new ResourceLocation("test:spawners"), 3, 2, 2);
        data.states.add(Blocks.SPAWNER.defaultBlockState());
        for (int cell : new int[]{0, 1, 2, 8, 11}) data.cells[cell] = 0;
        data.blockEntities.put(0, tag("minecraft:skeleton", 20));
        data.blockEntities.put(1, tag("minecraft:slime", 20));
        data.blockEntities.put(2, tag("minecraft:skeleton", 60));
        data.blockEntities.put(8, new CompoundTag());
        net.minecraft.nbt.CompoundTag other = tag("minecraft:skeleton", 20);
        other.putInt("x", 100);
        data.blockEntities.put(11, other);
        java.util.Map<StructureSpawners.Key, StructureSpawners.Group> groups = StructureSpawners.collect(data, 1000);
        assertEquals(3, groups.size());
        assertEquals("[0,0,0,2,1,1]", groups.values().iterator().next().offsets().toString());
        assertFalse(StructureSpawners.handles(Blocks.CHEST.defaultBlockState()));
    }


    @Test
    void displayAloneEnablesAnimation() {
        StructureMotion motion = new StructureMotion();
        JsonObject json = new JsonObject();
        JsonArray offsets = new JsonParser().parse("[2,1,0]").getAsJsonArray();
        JsonArray faces = new JsonArray();
        for (int i = 0; i < 23; i++) faces.add(0);
        motion.spawner(offsets, 1000, 20, faces, new JsonArray());
        motion.write(json, index -> fail("No texture animation expected"));
        com.google.gson.JsonObject record = json.getAsJsonObject("motion").getAsJsonArray("spawners").get(0).getAsJsonObject();
        assertEquals(offsets, record.get("offsets"));
        assertEquals(20, record.get("delay").getAsInt());
        assertEquals(23, record.getAsJsonArray("q").size());
    }
}
