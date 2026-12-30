package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructureGeometryTest {
    @Test
    void cubeFacesCoverOppositePlanesWithOutwardWinding() {
        int[] axes = {1, 1, 2, 2, 0, 0};
        for (int side = 0; side < 6; side++) {
            int axis = axes[side];
            float[] xyz = StructureModelBuilder.cubeFace(side).xyz;
            int a = (axis + 1) % 3, b = (axis + 2) % 3;
            int corners = 0;
            for (int i = 0; i < 12; i += 3) {
                assertEquals((float) (side % 2), xyz[i + axis], "side " + side);
                corners |= 1 << (int) (xyz[i + a] + 2 * xyz[i + b]);
            }
            assertEquals(15, corners);
            float normal = (xyz[3 + a] - xyz[a]) * (xyz[6 + b] - xyz[b])
                    - (xyz[3 + b] - xyz[b]) * (xyz[6 + a] - xyz[a]);
            assertEquals(side % 2 == 0 ? -1F : 1F, normal);
        }
    }

    @Test
    void upperPlantModelsKeepDifferentLowerSpeciesSeparate() {
        StructureData data = new StructureData(new ResourceLocation("test:plants"), 2, 1, 1);
        int fern = data.stateId(new StructureData.StateRef(null, 8, 3));
        int grass = data.stateId(new StructureData.StateRef(null, 8, 2));
        assertNotEquals(fern, grass);
        assertEquals(fern, data.stateId(new StructureData.StateRef(null, 8, 3)));
        assertEquals(8, data.states.get(fern).meta);
    }

    @Test
    void crossedPlantPlanesAndAtlasStayInsideBounds() {
        float[] first = StructureModelBuilder.plantFace(false).xyz;
        float[] second = StructureModelBuilder.plantFace(true).xyz;
        assertTrue(first[2] < first[5]);
        assertTrue(second[2] > second[5]);
        for (int size : new int[]{16, 512, 8192}) {
            assertTrue(StructureModelBuilder.atlasUv(0, 16, 1, size) * size < 16);
            assertTrue(StructureModelBuilder.atlasUv(size - 16, 16, 0, size) * size > size - 16);
        }
    }

    @Test
    void tintSamplesComeFromOccupiedCellsOfEachState() {
        StructureData data = new StructureData(new ResourceLocation("test:sample"), 3, 2, 4);
        data.states.add(new StructureData.StateRef(null, 0));
        data.states.add(new StructureData.StateRef(null, 2));
        data.cells[data.index(1, 0, 0)] = 0;
        data.cells[data.index(2, 1, 3)] = 1;
        assertArrayEquals(new int[]{1, 23}, StructureModelBuilder.sampleCells(data));
    }
}
