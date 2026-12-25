package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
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
    /** 1.20.6 的 sortOnUpload 没有公开访问器，优先反射读取字段。 */
    private static final Field SORT_ON_UPLOAD = findSortOnUpload();

    private final Map<RenderType, BufferBuilder> builders = new LinkedHashMap<>();

    OrderedBufferSource() {
        super(new BufferBuilder(1024), new LinkedHashMap<>());
    }

    @Override
    public VertexConsumer getBuffer(RenderType renderType) {
        BufferBuilder builder = builders.get(renderType);
        if (builder == null) {
            builder = new BufferBuilder(Math.max(512, renderType.bufferSize()));
            builder.begin(renderType.mode(), renderType.format());
            builders.put(renderType, builder);
        }
        return builder;
    }

    @Override
    public void endBatch() {
        List<RenderType> opaque = new ArrayList<>();
        List<RenderType> translucent = new ArrayList<>();
        for (RenderType type : builders.keySet()) {
            (sortOnUpload(type) ? translucent : opaque).add(type);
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
    }

    private void draw(RenderType type) {
        BufferBuilder builder = builders.get(type);
        if (builder == null) {
            return;
        }
        type.end(builder, RenderSystem.getVertexSorting());
    }

    private static boolean sortOnUpload(RenderType type) {
        Field field = SORT_ON_UPLOAD;
        if (field != null) {
            try {
                return field.getBoolean(type);
            } catch (Throwable ignored) {
                // 反射失败时退回名称判断
            }
        }
        // RenderStateShard 的状态名是字符串常量，不参与混淆，可作为后备判断。
        return type.toString().contains("translucent");
    }

    private static Field findSortOnUpload() {
        try {
            Field field = RenderType.class.getDeclaredField("sortOnUpload");
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
