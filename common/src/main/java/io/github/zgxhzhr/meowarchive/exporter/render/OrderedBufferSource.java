package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 离屏渲染专用缓冲：把各 RenderType 的顶点先各自攒着，flush 时先画不透明层，
 * 再逆序画半透明层。
 *
 * <p>两个作用：
 * 1. 不碰 HUD 共享的 bufferSource，避免其它模组的界面混进图标；
 * 2. 容器/实体类模型通常先提交玻璃、外壳，原版缓冲会立刻画掉它，
 *    后画的内容物会因为深度被剔除；这里让内容物先落地、半透明外壳最后叠加。
 */
final class OrderedBufferSource extends MultiBufferSource.BufferSource {
    private final Map<RenderType, BufferBuilder> builders = new LinkedHashMap<>();
    private final Map<RenderType, ByteBufferBuilder> allocators = new HashMap<>();

    OrderedBufferSource() {
        super(new ByteBufferBuilder(1024), new LinkedHashMap<>());
    }

    @Override
    public VertexConsumer getBuffer(RenderType renderType) {
        ByteBufferBuilder allocator = allocators.computeIfAbsent(renderType,
                type -> new ByteBufferBuilder(Math.max(512, type.bufferSize())));
        return builders.computeIfAbsent(renderType,
                type -> new BufferBuilder(allocator, type.mode(), type.format()));
    }

    @Override
    public void endBatch() {
        if (builders.isEmpty()) return;
        boolean complete = false;
        try {
            List<RenderType> opaque = new ArrayList<>();
            List<RenderType> translucent = new ArrayList<>();
            for (RenderType type : builders.keySet()) {
                (type.sortOnUpload() ? translucent : opaque).add(type);
            }
            Collections.reverse(translucent);
            for (RenderType type : opaque) {
                draw(type);
            }
            for (RenderType type : translucent) {
                draw(type);
            }
            complete = true;
        } finally {
            if (complete) {
                builders.clear();
            } else {
                discardBatch();
            }
        }
    }

    /** 丢弃尚未提交的批次并释放底层 native 缓冲；异常路径可重复调用。 */
    void discardBatch() {
        builders.clear();
        for (ByteBufferBuilder allocator : allocators.values()) {
            allocator.close();
        }
        allocators.clear();
    }

    void close() {
        discardBatch();
        sharedBuffer.close();
    }

    private void draw(RenderType type) {
        BufferBuilder builder = builders.get(type);
        if (builder == null) {
            return;
        }
        MeshData mesh = builder.build();
        if (mesh == null) {
            return;
        }
        try {
            if (type.sortOnUpload()) {
                mesh.sortQuads(allocators.get(type), RenderSystem.getProjectionType().vertexSorting());
            }
            type.draw(mesh);
        } finally {
            mesh.close();
        }
    }
}
