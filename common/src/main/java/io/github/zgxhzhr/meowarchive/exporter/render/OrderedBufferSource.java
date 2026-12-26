package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

import java.util.ArrayDeque;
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
    // ByteBufferBuilder 持有本地内存（malloc/realloc），一批结束后必须关闭或回收到线程内池；
    // 只按同时在用的层数扩容，不按物品或 RenderType 缓存，避免动态材质使缓存无限增长。
    static final ThreadLocal<ArrayDeque<ByteBufferBuilder>> IDLE =
            ThreadLocal.withInitial(ArrayDeque::new);
    // getBuffer 已完全接管分配，父类占位分配器不参与绘制。
    private static final ByteBufferBuilder UNUSED = new ByteBufferBuilder(1);
    private final Map<RenderType, BufferBuilder> builders = new LinkedHashMap<>();
    private final Map<RenderType, ByteBufferBuilder> allocators = new HashMap<>();

    OrderedBufferSource() {
        super(UNUSED, new LinkedHashMap<>());
    }

    @Override
    public VertexConsumer getBuffer(RenderType renderType) {
        BufferBuilder builder = builders.get(renderType);
        if (builder == null) {
            ByteBufferBuilder allocator = IDLE.get().pollFirst();
            if (allocator == null) {
                // 世界渲染层的默认缓冲可能达数 MB，图标只需从小缓冲开始。
                allocator = new ByteBufferBuilder(8192);
            }
            allocators.put(renderType, allocator);
            builder = new BufferBuilder(allocator, renderType.mode(), renderType.format());
            builders.put(renderType, builder);
        }
        return builder;
    }

    @Override
    public void endBatch() {
        if (builders.isEmpty()) return;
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
        } finally {
            discardBatch();
        }
    }

    /** 只收回本次离屏绘制的缓冲。异常路径不能在 finally 中再次提交几何。 */
    void discardBatch() {
        if (builders.isEmpty()) return;
        ArrayDeque<ByteBufferBuilder> idle = IDLE.get();
        try {
            for (Map.Entry<RenderType, BufferBuilder> entry : builders.entrySet()) {
                ByteBufferBuilder allocator = allocators.get(entry.getKey());
                boolean reusable = false;
                try {
                    MeshData pending = entry.getValue().build();
                    if (pending != null) {
                        // 关闭 MeshData 会把占用的区间归还给 ByteBufferBuilder，之后分配器可安全复用。
                        pending.close();
                        reusable = true;
                    }
                } catch (Throwable ignored) {
                }
                if (allocator != null) {
                    if (reusable) {
                        idle.addFirst(allocator);
                    } else {
                        allocator.close();
                    }
                }
            }
        } finally {
            builders.clear();
            allocators.clear();
        }
    }

    private void draw(RenderType type) {
        BufferBuilder builder = builders.remove(type);
        if (builder == null) return;
        ByteBufferBuilder allocator = allocators.remove(type);
        MeshData mesh = null;
        try {
            mesh = builder.build();
            if (mesh == null) {
                // 没有顶点：未产出网格，分配器可能仍有半截顶点写入，不能回收。
                return;
            }
            if (type.sortOnUpload() && allocator != null) {
                mesh.sortQuads(allocator, RenderSystem.getVertexSorting());
            }
            type.draw(mesh);
            if (allocator != null) {
                // 网格已上传/释放，把干净的分配器放回复用池。
                IDLE.get().addFirst(allocator);
                allocator = null;
            }
        } finally {
            // 失败路径（含排序扩容 OOM）也要关闭网格，归还 ByteBufferBuilder 的占用区间。
            if (mesh != null) mesh.close();
            if (allocator != null) allocator.close();
        }
    }
}
