package io.github.zgxhzhr.meowarchive.exporter.structure;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructureModelBuilderTest {
    @Test
    void hiddenBonesCannotStretchSelectionAcrossThousandsOfBlocks() {
        assertTrue(StructureModelBuilder.withinRenderRange(new float[]{-1, 2, 0.5f}, 64));
        assertFalse(StructureModelBuilder.withinRenderRange(new float[]{0, 1, -7187}, 64));
        assertFalse(StructureModelBuilder.withinRenderRange(new float[]{Float.NaN, 0, 0}, 64));
        assertFalse(StructureModelBuilder.withinRenderRange(new float[]{Float.POSITIVE_INFINITY, 0, 0}, 64));
        assertFalse(StructureModelBuilder.withinRenderRange(new float[]{0, 65, 0}, 64));
    }
}
