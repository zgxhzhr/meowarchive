package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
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
    private final Map<RenderType, Boolean> translucent = new IdentityHashMap<>();
    /** 1.20.x 的 RenderType 没有公开的 sortOnUpload()，只能读它的私有字段。 */
    private static final Field SORT_ON_UPLOAD = resolveSortOnUpload();

    OrderedBufferSource() {
        super(new BufferBuilder(1024), new LinkedHashMap<>());
    }

    @Override
    public VertexConsumer getBuffer(RenderType renderType) {
        return builders.computeIfAbsent(renderType, type -> {
            BufferBuilder builder = new BufferBuilder(Math.max(512, type.bufferSize()));
            builder.begin(type.mode(), type.format());
            return builder;
        });
    }

    @Override
    public void endBatch() {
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
        builders.clear();
    }

    void close() {
        builders.clear();
        translucent.clear();
    }

    private void draw(RenderType type) {
        BufferBuilder builder = builders.get(type);
        if (builder == null) {
            return;
        }
        // 1.20.x 没有 MeshData：RenderType.end 内部会做 build + 排序 + 上传绘制
        type.end(builder, RenderSystem.getVertexSorting());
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
