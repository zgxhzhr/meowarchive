package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EntityModelFallbackTest {
    @Test
    void ordinaryRendererDoesNotRequireGeckoLib() {
        assertFalse(GeckoEntityModel.supports(new Object(), new Object()));
    }

    @Test
    void recordsMainTextureAndFlushesLastVertexWithoutRenderType() throws Exception {
        ResourceLocation texture = ResourceLocation.parse("example:textures/entity/custom.png");
        var quads = BlockEntityModelCapture.recordModel(texture, vertices -> {
            vertices.addVertex(0, 1, 0).setUv(0, 0);
            vertices.addVertex(0, 1, 1).setUv(0, 1);
            vertices.addVertex(1, 1, 1).setUv(1, 1);
            vertices.addVertex(1, 1, 0).setUv(1, 0);
        });
        assertEquals(1, quads.size());
        var face = quads.getFirst();
        assertEquals(texture, face.texture);
        assertArrayEquals(new float[]{0, 0, 0, 1, 1, 1, 1, 0}, face.uv);
        assertEquals(1F, face.r);
        assertTrue(BlockEntityModelCapture.recordModel(null, vertices -> fail()).isEmpty());
    }
}
