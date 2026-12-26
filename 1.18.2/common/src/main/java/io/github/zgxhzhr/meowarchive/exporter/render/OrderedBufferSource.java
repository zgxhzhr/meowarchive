package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 离屏渲染专用缓冲：把各 RenderType 的顶点先各自攒着，flush 时先画不透明层，
 * 再逆序画半透明层。
 *
 * <p>两个作用：
 * 1. 不碰 HUD 共享的 bufferSource，避免其它模组的界面混进图标；
 * 2. 容器/实体类模型通常先提交玻璃、外壳，原版缓冲会立刻画掉它，
 *    后画的内容物会因为深度被剔除；这里让内容物先落地、半透明外壳最后叠加。
 *
 * <p>旧版顶点 API 没有 sortOnUpload()，这里用 RenderType.toString() 里的
 * "translucent" 判断半透明；半透明层的排序仍由 RenderType.end() 内部处理。
 */
final class OrderedBufferSource extends MultiBufferSource.BufferSource {
    // 本版本的 MemoryTracker 直接 malloc/realloc，BufferBuilder 没有 close。
    // 只按同时在用的层数扩容；不按物品或 RenderType 缓存，避免动态材质使缓存无限增长。
    private static final ThreadLocal<ArrayDeque<IconBufferBuilder>> IDLE =
            ThreadLocal.withInitial(ArrayDeque::new);
    // getBuffer 已完全接管分配，父类占位缓冲不参与绘制。
    private static final BufferBuilder UNUSED = new BufferBuilder(1);
    private final Map<RenderType, IconBufferBuilder> builders = new LinkedHashMap<>();

    OrderedBufferSource() {
        super(UNUSED, new LinkedHashMap<>());
    }

    @Override
    public VertexConsumer getBuffer(RenderType renderType) {
        return builders.computeIfAbsent(renderType, type -> {
            IconBufferBuilder builder = IDLE.get().pollFirst();
            if (builder == null) {
                // 世界渲染层的默认缓冲可能达数 MB，图标只需从小缓冲开始。
                builder = new IconBufferBuilder(8192);
            }
            builder.begin(type.mode(), type.format());
            return builder;
        });
    }

    @Override
    public void endBatch() {
        if (builders.isEmpty()) return;
        try {
            List<RenderType> opaque = new ArrayList<>();
            List<RenderType> translucent = new ArrayList<>();
            for (RenderType type : builders.keySet()) {
                (isTranslucent(type) ? translucent : opaque).add(type);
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
        ArrayDeque<IconBufferBuilder> idle = IDLE.get();
        try {
            for (IconBufferBuilder builder : builders.values()) {
                try {
                    if (builder.building()) {
                        // 旧版 BufferBuilder 没有 endOrDiscardIfEmpty：先结束半截批次退出 begin 状态，
                        // 再清掉未提交的顶点。
                        builder.end();
                    }
                    builder.discard();
                    builder.unsetDefaultColor();
                    idle.addFirst(builder);
                } catch (Throwable ignored) {
                    // 结束批次时再次失败（例如 OOM）的缓冲不再复用，交给 GC 回收。
                }
            }
        } finally {
            builders.clear();
            lastState = Optional.empty();
        }
    }

    private static boolean isTranslucent(RenderType type) {
        return type.toString().toLowerCase(Locale.ROOT).contains("translucent");
    }

    private void draw(RenderType type) {
        IconBufferBuilder builder = builders.get(type);
        if (builder != null && !builder.isEmptyBatch()) {
            // RenderType.end 会依次 setupRenderState -> 上传 -> clearRenderState，
            // 半透明类型还会按排序开关设置 quad 排序原点。
            try {
                type.end(builder, 0, 0, 0);
            } catch (OutOfMemoryError oom) {
                // 排序索引扩容失败后，不能再调用 end 触发同一次分配。
                if (builder.building()) builders.remove(type);
                throw oom;
            }
        }
    }

    /** 旧版 BufferBuilder 没有 isCurrentBatchEmpty()，自行记录本次批次是否写入过完整顶点。 */
    private static final class IconBufferBuilder extends BufferBuilder {
        private boolean written;

        IconBufferBuilder(int size) {
            super(size);
        }

        @Override
        public void begin(VertexFormat.Mode mode, VertexFormat format) {
            written = false;
            super.begin(mode, format);
        }

        @Override
        public void endVertex() {
            super.endVertex();
            written = true;
        }

        boolean isEmptyBatch() {
            return !written;
        }
    }
}
