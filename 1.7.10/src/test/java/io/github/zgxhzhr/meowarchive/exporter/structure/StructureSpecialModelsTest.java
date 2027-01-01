package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.init.Blocks;
import io.github.zgxhzhr.meowarchive.exporter.ForgeTestRuntime;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class StructureSpecialModelsTest {
    @Test
    void vanillaLiquidModels() throws Exception {
        ForgeTestRuntime.run(getClass(), "verifyLiquids");
    }

    public static void verifyLiquids() throws Exception {
        ForgeTestRuntime.bootstrap();
        waterHasNoInternalWallsAndKeepsSelectionEdges();
        flowingAndStillWaterShareSlopedEdgeButNotLava();
    }

    @Test
    void cocoaFruitAndStemFollowAgeAndDirection() {
        for (int age = 0; age < 3; age++) {
            for (int dir = 0; dir < 4; dir++) {
                List<StructureModelBuilder.Quad> faces = new ArrayList<>();
                StructureModelBuilder.appendCocoa(faces, 7, age, dir);
                assertEquals(7, faces.size());
                float[] top = faces.get(1).xyz;
                assertEquals((4 + age * 2) / 16F, top[3] - top[0]);
                assertEquals((5 + age * 2) / 16F, top[1] - faces.get(0).xyz[1]);
                int axis = dir % 2 == 0 ? 2 : 0;
                boolean positive = dir == 0 || dir == 3;
                assertEquals(positive ? 1F : 0F, faces.get(6).xyz[3 + axis]);
                assertEquals(positive ? 15 / 16F : 1 / 16F,
                        (top[axis] + top[6 + axis]) / 2 + (positive ? 2 + age : -2 - age) / 16F);
                for (StructureModelBuilder.Quad face : faces) {
                    assertEquals(7, face.sprite);
                    for (float uv : face.uv) assertTrue(uv >= 0 && uv <= 1);
                }
            }
        }
    }

    private static void waterHasNoInternalWallsAndKeepsSelectionEdges() {
        StructureData data = new StructureData(new ResourceLocation("test:pond"), 5, 1, 3);
        for (int x = 0; x < 5; x++) for (int z = 0; z < 3; z++) data.set(x, 0, z, Blocks.water, 0);
        StructureLiquids models = new StructureLiquids(data, null, 0, 0, 0);
        assertEquals(1, data.states.size());
        assertEquals(9, models.states.size());
        assertEquals(1 | 2 | 4 | 16, models.surfaces.get(models.cells.cell(0)).faces);
        StructureLiquids.Surface middle = models.surfaces.get(models.cells.cell(data.index(2, 0, 1)));
        assertEquals(3, middle.faces);
        for (float h : middle.height) assertEquals(8F / 9, h, 0.0001F);
        List<StructureModelBuilder.Quad> faces = new ArrayList<>();
        middle.append(faces, 10, 11);
        assertEquals(2, faces.size());
        assertEquals(10, faces.get(1).sprite);
    }

    private static void flowingAndStillWaterShareSlopedEdgeButNotLava() {
        StructureData data = new StructureData(new ResourceLocation("test:flow"), 3, 2, 1);
        data.set(0, 0, 0, Blocks.water, 0);
        data.set(1, 0, 0, Blocks.flowing_water, 5);
        data.set(2, 0, 0, Blocks.lava, 0);
        data.set(0, 1, 0, Blocks.water, 0);
        StructureLiquids models = new StructureLiquids(data, null, 0, 0, 0);
        StructureLiquids.Surface left = models.surfaces.get(models.cells.cell(0));
        StructureLiquids.Surface right = models.surfaces.get(models.cells.cell(1));
        assertEquals(0, left.faces & (2 | 32));
        assertEquals(32, right.faces & (16 | 32));
        assertEquals(1F, right.height[0]);
        assertEquals(left.height[1], right.height[0]);
        assertTrue(right.height[1] < right.height[0]);
        List<StructureModelBuilder.Quad> faces = new ArrayList<>();
        right.append(faces, 10, 11);
        assertEquals(11, faces.get(1).sprite);
    }
}
