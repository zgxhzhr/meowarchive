package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OrderedBufferSourceTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void nestedPassesOnlyAllocateForSimultaneousLayers() {
        for (int i = 0; i < 512; i++) {
            OrderedBufferSource outer = new OrderedBufferSource();
            OrderedBufferSource inner = new OrderedBufferSource();
            BufferBuilder a = (BufferBuilder) outer.getBuffer(RenderTypes.solidMovingBlock());
            BufferBuilder b = (BufferBuilder) outer.getBuffer(RenderTypes.translucentMovingBlock());
            BufferBuilder c = (BufferBuilder) inner.getBuffer(RenderTypes.solidMovingBlock());
            assertSame(a, outer.getBuffer(RenderTypes.solidMovingBlock()));
            assertNotSame(a, b);
            assertNotSame(a, c);
            assertNotSame(b, c);
            // 模拟模组在顶点尚未完整写入时抛异常。
            c.addVertex(0, 0, 0);
            inner.discardBatch();
            inner.discardBatch();
            // 丢弃内层批次不影响外层已分配且未写入的缓冲。
            assertSame(a, outer.getBuffer(RenderTypes.solidMovingBlock()));
            assertNotSame(c, inner.getBuffer(RenderTypes.solidMovingBlock()));
            if (i % 2 == 0) {
                outer.discardBatch();
            } else {
                // 外层两个批次均未写入顶点，build() 返回空，不会触发 OpenGL。
                outer.endBatch();
            }
            // 批次结束后不复用一次性 BufferBuilder。
            assertNotSame(a, outer.getBuffer(RenderTypes.solidMovingBlock()));
            outer.close();
            inner.close();
        }
    }
}
