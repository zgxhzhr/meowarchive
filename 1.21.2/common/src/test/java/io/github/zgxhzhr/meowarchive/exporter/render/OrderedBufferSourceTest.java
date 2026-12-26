package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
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

    private static void quad(BufferBuilder builder) {
        for (int v = 0; v < 4; v++) {
            builder.addVertex(v, 0, 0, -1, 0, 0, 0, 0, 0, 1, 0);
        }
    }

    @Test
    void nestedPassesOnlyAllocateForSimultaneousLayers() {
        ArrayDeque<ByteBufferBuilder> pool = OrderedBufferSource.IDLE.get();
        pool.clear();
        Set<ByteBufferBuilder> first = null;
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
            // 完整写入四个顶点后丢弃：不触发 OpenGL，分配器应回到线程内复用池。
            quad(a);
            quad(b);
            quad(c);
            inner.discardBatch();
            inner.discardBatch();
            outer.discardBatch();
            Set<ByteBufferBuilder> pooled = Collections.newSetFromMap(new IdentityHashMap<>());
            pooled.addAll(pool);
            assertEquals(3, pooled.size(), "只按同时在用的层数分配 ByteBufferBuilder");
            if (first == null) {
                first = pooled;
            } else {
                // 后续轮次必须复用同一批分配器，不能继续新增原生内存。
                assertEquals(first, pooled);
            }
        }
    }

    @Test
    void incompleteVertexIsDiscardedWithoutResubmitting() {
        OrderedBufferSource.IDLE.get().clear();
        OrderedBufferSource source = new OrderedBufferSource();
        BufferBuilder builder = (BufferBuilder) source.getBuffer(RenderType.solid());
        // 模拟模组在顶点尚未完整写入时抛异常。
        builder.addVertex(0, 0, 0);
        source.discardBatch();
        source.discardBatch();
        source.endBatch();
        // 丢弃后再次取缓冲不会复用旧几何，也不会抛异常。
        BufferBuilder next = (BufferBuilder) source.getBuffer(RenderType.solid());
        assertNotSame(builder, next);
        quad(next);
        source.discardBatch();
    }
}
