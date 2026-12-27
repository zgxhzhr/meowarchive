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
        ResourceLocation texture = new ResourceLocation("example", "textures/entity/custom.png");
        var quads = BlockEntityModelCapture.recordModel(texture, vertices -> {
            // 1.20.x 的顶点接口按 vertex → color/uv → endVertex 写入，颜色由 Buffer 默认重置为白色。
            vertices.vertex(0, 1, 0).color(255, 255, 255, 255).uv(0, 0).endVertex();
            vertices.vertex(0, 1, 1).color(255, 255, 255, 255).uv(0, 1).endVertex();
            vertices.vertex(1, 1, 1).color(255, 255, 255, 255).uv(1, 1).endVertex();
            vertices.vertex(1, 1, 0).color(255, 255, 255, 255).uv(1, 0).endVertex();
        });
        assertEquals(1, quads.size());
        var face = quads.get(0);
        assertEquals(texture, face.texture);
        assertArrayEquals(new float[]{0, 0, 0, 1, 1, 1, 1, 0}, face.uv);
        assertEquals(1F, face.r);
        assertTrue(BlockEntityModelCapture.recordModel(null, vertices -> fail()).isEmpty());
    }
}
