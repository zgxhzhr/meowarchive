package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.SharedConstants;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructureVolumeTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static StructureData sample() {
        StructureData data = new StructureData(ResourceLocation.parse("demo:test"), 5, 5, 5);
        data.states.add(Blocks.WATER.defaultBlockState());
        return data;
    }

    @Test
    void removesBoundaryEvenWhenThereIsNoInteriorNeighbor() {
        StructureData data = sample();
        data.cells[data.index(0, 2, 2)] = 0;
        data.cells[data.index(2, 2, 2)] = 0;
        data.nonAirCount = 2;
        StructureVolume.trimOpenFluid(data);
        assertEquals(-1, data.cells[data.index(0, 2, 2)]);
        assertEquals(0, data.cells[data.index(2, 2, 2)]);
        assertEquals(1, data.nonAirCount);
        assertEquals(1, StructureVolume.compact(data).cellCount());
    }

    @Test
    void countsBoundaryAndInteriorExactlyOnce() {
        StructureData data = sample();
        for (int y = 0; y < 5; y++) data.cells[data.index(2, y, 2)] = 0;
        data.nonAirCount = 5;
        StructureVolume.trimOpenFluid(data);
        assertEquals(0, data.nonAirCount);
        for (int cell : data.cells) assertEquals(-1, cell);
    }
}
