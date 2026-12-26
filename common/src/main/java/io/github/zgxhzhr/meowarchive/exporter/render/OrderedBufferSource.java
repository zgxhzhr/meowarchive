package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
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
 */
final class OrderedBufferSource extends MultiBufferSource.BufferSource {
    // 本版本 BufferBuilder 提供 release() 释放直接内存；可复用的仍按线程回收，
    // 只按同时在用的层数扩容，不按物品或 RenderType 缓存，避免动态材质使缓存无限增长。
    private static final ThreadLocal<ArrayDeque<BufferBuilder>> IDLE =
            ThreadLocal.withInitial(ArrayDeque::new);
    // getBuffer 已完全接管分配，父类占位缓冲不参与绘制。
    private static final BufferBuilder UNUSED = new BufferBuilder(1);
    private final Map<RenderType, BufferBuilder> builders = new LinkedHashMap<>();
    private final Map<RenderType, Boolean> translucent = new IdentityHashMap<>();
    /** 1.20.x 的 RenderType 没有公开的 sortOnUpload()，只能读它的私有字段。 */
    private static final Field SORT_ON_UPLOAD = resolveSortOnUpload();

    OrderedBufferSource() {
        super(UNUSED, new LinkedHashMap<>());
    }

    @Override
    public VertexConsumer getBuffer(RenderType renderType) {
        return builders.computeIfAbsent(renderType, type -> {
            BufferBuilder builder = IDLE.get().pollFirst();
            if (builder == null) {
                // 世界渲染层的默认缓冲可能达数 MB，图标只需从小缓冲开始。
                builder = new BufferBuilder(8192);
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
        ArrayDeque<BufferBuilder> idle = IDLE.get();
        try {
            for (BufferBuilder builder : builders.values()) {
                boolean reusable = false;
                try {
                    if (builder.building()) {
                        // discard() 仅重置写指针，先退出 begin 状态，再清掉半截顶点。
                        BufferBuilder.RenderedBuffer pending = builder.endOrDiscardIfEmpty();
                        if (pending != null) pending.release();
                    }
                    builder.discard();
                    builder.unsetDefaultColor();
                    reusable = true;
                } catch (Throwable ignored) {
                }
                if (reusable) {
                    idle.addFirst(builder);
                } else {
                    try {
                        builder.release();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } finally {
            builders.clear();
            lastState = Optional.empty();
        }
    }

    private void draw(RenderType type) {
        BufferBuilder builder = builders.get(type);
        if (builder != null && !builder.isCurrentBatchEmpty()) {
            // 1.20.x 没有 MeshData：RenderType.end 内部会做 build + 排序 + 上传绘制。
            try {
                type.end(builder, RenderSystem.getVertexSorting());
            } catch (OutOfMemoryError oom) {
                // 排序索引扩容失败后，不能再调用 end 触发同一次分配。
                if (builder.building()) builders.remove(type);
                throw oom;
            }
        }
    }

    private boolean isTranslucent(RenderType type) {
        Boolean cached = translucent.get(type);
        if (cached != null) {
            return cached;
        }
        boolean value = false;
        if (SORT_ON_UPLOAD != null) {
            try {
                value = SORT_ON_UPLOAD.getBoolean(type);
            } catch (Throwable ignored) {
            }
        }
        translucent.put(type, value);
        return value;
    }

    private static Field resolveSortOnUpload() {
        try {
            Field field = RenderType.class.getDeclaredField("sortOnUpload");
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            // 运行期字段名被重映射时，用已知的 translucent / solid 反推保存排序开关的布尔字段
        }
        try {
            RenderType translucent = RenderType.translucent();
            RenderType solid = RenderType.solid();
            for (Field field : RenderType.class.getDeclaredFields()) {
                if (field.getType() != boolean.class || Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                field.setAccessible(true);
                if (field.getBoolean(translucent) && !field.getBoolean(solid)) {
                    return field;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
