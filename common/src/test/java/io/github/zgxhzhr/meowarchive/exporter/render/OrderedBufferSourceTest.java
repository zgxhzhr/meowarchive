package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;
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
        RenderType opaque = RenderTypes.itemCutout(Identifier.withDefaultNamespace("test_solid"));
        RenderType translucent = RenderTypes.itemTranslucent(Identifier.withDefaultNamespace("test_translucent"));
        for (int i = 0; i < 10000; i++) {
            Set<BufferBuilder> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            OrderedBufferSource outer = new OrderedBufferSource();
            OrderedBufferSource inner = new OrderedBufferSource();
            BufferBuilder a = (BufferBuilder) outer.getBuffer(opaque);
            BufferBuilder b = (BufferBuilder) outer.getBuffer(translucent);
            BufferBuilder c = (BufferBuilder) inner.getBuffer(opaque);
            assertSame(a, outer.getBuffer(opaque));
            assertNotSame(a, b);
            assertNotSame(a, c);
            assertNotSame(b, c);
            Collections.addAll(seen, a, b, c);
            assertEquals(3, seen.size(), "同一批次不同 RenderType 应各自持有缓冲");
            // 模拟模组在顶点尚未完整写入时抛异常，丢弃后不能复用已释放的 allocator。
            c.addVertex(0, 0, 0);
            inner.discardBatch();
            inner.discardBatch();
            BufferBuilder c2 = (BufferBuilder) inner.getBuffer(opaque);
            assertNotSame(c, c2);
            assertNotNull(c2.addVertex(0, 0, 0));
            inner.discardBatch();
            outer.discardBatch();
            // 空缓冲 endBatch 不触发绘制，验证可重复调用。
            outer.endBatch();
            outer.discardBatch();
        }
    }
}
