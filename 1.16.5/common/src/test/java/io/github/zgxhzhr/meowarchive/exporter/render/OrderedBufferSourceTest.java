package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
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
        Bootstrap.bootStrap();
    }

    private static RenderType fake(String name) {
        return new RenderType(name, DefaultVertexFormat.BLOCK, 7, 256, false, false,
                () -> { }, () -> { }) {
            @Override
            public void end(BufferBuilder builder, int x, int y, int z) {
                if (!builder.building()) return;
                builder.end();
                builder.discard();
            }
        };
    }

    @Test
    void nestedPassesOnlyAllocateForSimultaneousLayers() {
        Set<BufferBuilder> seen = Collections.newSetFromMap(new IdentityHashMap<BufferBuilder, Boolean>());
        for (int i = 0; i < 10000; i++) {
            boolean drain = i % 2 == 0;
            RenderType solid = drain ? RenderType.solid() : fake("test:solid");
            RenderType translucent = drain ? RenderType.translucent() : fake("test:translucent");
            OrderedBufferSource outer = new OrderedBufferSource();
            OrderedBufferSource inner = new OrderedBufferSource();
            BufferBuilder a = (BufferBuilder) outer.getBuffer(solid);
            BufferBuilder b = (BufferBuilder) outer.getBuffer(translucent);
            BufferBuilder c = (BufferBuilder) inner.getBuffer(solid);
            assertSame(a, outer.getBuffer(solid));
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
            if (drain) {
                // 对应物品透明层追加排序索引的路径，无需启动 OpenGL。
                for (int v = 0; v < 4; v++) {
                    b.vertex(v, 0, 0).color(1, 1, 1, 1).uv(0, 0)
                            .overlayCoords(0, 0).uv2(0, 0).normal(0, 0, 1).endVertex();
                }
                b.sortQuads(0, 0, 0);
                outer.discardBatch();
            } else {
                outer.endBatch();
            }
            assertFalse(a.building());
            assertFalse(b.building());
        }
    }
}
