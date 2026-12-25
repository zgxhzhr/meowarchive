package io.github.zgxhzhr.meowarchive.exporter.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.util.ResourceLocation;

import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 把离屏渲染出的 BufferedImage 包成一张动态贴图，供界面直接 blit。
 *
 * <p>每次刷新都新建一张贴图并换用新的贴图 ID：复用旧对象时上传后的画面在部分情况下
 * 不会生效（预览停在第一张图），重建最稳。
 */
final class PreviewTexture {
    private static final AtomicInteger COUNTER = new AtomicInteger();

    private DynamicTexture texture;
    private ResourceLocation id;
    private int texSize;

    ResourceLocation id() {
        return id;
    }

    int size() {
        return texSize;
    }

    boolean ready() {
        return texture != null;
    }

    void update(BufferedImage image) {
        if (image == null) {
            return;
        }
        int size = image.getWidth();
        DynamicTexture next = new DynamicTexture(image);
        ResourceLocation nextId = new ResourceLocation("meowarchive",
                "dynamic/entity_preview_" + COUNTER.incrementAndGet());
        Minecraft.getMinecraft().getTextureManager().loadTexture(nextId, next);
        close();
        texture = next;
        id = nextId;
        texSize = size;
    }

    void close() {
        if (id != null) {
            Minecraft.getMinecraft().getTextureManager().deleteTexture(id);
            id = null;
        }
        texture = null;
        texSize = 0;
    }
}
