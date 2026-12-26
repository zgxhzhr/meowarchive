package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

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
    private final Map<RenderType, BufferBuilder> builders = new LinkedHashMap<>();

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
        lastState = Optional.empty();
    }

    void close() {
        builders.clear();
    }

    private static boolean isTranslucent(RenderType type) {
        return type.toString().toLowerCase(Locale.ROOT).contains("translucent");
    }

    private void draw(RenderType type) {
        BufferBuilder builder = builders.get(type);
        if (builder != null) {
            // RenderType.end 会依次 setupRenderState -> 上传 -> clearRenderState，
            // 半透明类型还会按排序开关设置 quad 排序原点。
            type.end(builder, 0, 0, 0);
        }
    }
}
