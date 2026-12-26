package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class OrderedBufferSourceTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void nestedPassesOnlyAllocateForSimultaneousLayers() {
        Set<BufferBuilder> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; i < 10000; i++) {
            OrderedBufferSource outer = new OrderedBufferSource();
            OrderedBufferSource inner = new OrderedBufferSource();
            BufferBuilder a = (BufferBuilder) outer.getBuffer(RenderType.solid());
            BufferBuilder b = (BufferBuilder) outer.getBuffer(RenderType.translucent());
            BufferBuilder c = (BufferBuilder) inner.getBuffer(RenderType.solid());
            assertSame(a, outer.getBuffer(RenderType.solid()));
            assertNotSame(a, b);
            assertNotSame(a, c);
            assertNotSame(b, c);
            Collections.addAll(seen, a, b, c);
            assertEquals(3, seen.size());
            // 模拟模组在顶点尚未完整写入时抛异常。
            c.vertex(0, 0, 0);
            inner.discardBatch();
            inner.discardBatch();
            assertTrue(a.building());
            assertFalse(c.building());
            if (i % 2 == 0) {
                // 对应物品透明层追加排序索引的路径，无需启动 OpenGL。
                for (int v = 0; v < 4; v++) {
                    b.vertex(v, 0, 0, 1, 1, 1, 1, 0, 0, 0, 0, 0, 1, 0);
                }
                b.setQuadSorting(VertexSorting.ORTHOGRAPHIC_Z);
                outer.discardBatch();
            } else {
                outer.endBatch();
            }
            assertFalse(a.building());
            assertFalse(b.building());
        }
    }
}
