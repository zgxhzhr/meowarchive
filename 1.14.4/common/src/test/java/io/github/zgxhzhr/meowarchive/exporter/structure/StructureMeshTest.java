package io.github.zgxhzhr.meowarchive.exporter.structure;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructureMeshTest {
    @Test
    void readsVanillaAndExtendedBlockVertices() {
        StructureMesh.Quad quad = new StructureMesh.Quad();
        for (int stride : new int[]{7, 8, 10}) {
            int[] raw = new int[4 * stride];
            for (int i = 0; i < 4; i++) {
                raw[i * stride] = Float.floatToIntBits(i);
                raw[i * stride + 4] = Float.floatToIntBits(i / 4F);
                raw[i * stride + 5] = Float.floatToIntBits(1 - i / 4F);
            }
            assertTrue(quad.readVertices(raw));
            assertArrayEquals(new float[]{0, 0, 0, 1, 0, 0, 2, 0, 0, 3, 0, 0}, quad.xyz);
            assertArrayEquals(new float[]{0, 1, .25F, .75F, .5F, .5F, .75F, .25F}, quad.uv);
        }
        assertFalse(quad.readVertices(new int[20]));
        assertFalse(quad.readVertices(new int[29]));
    }
}
