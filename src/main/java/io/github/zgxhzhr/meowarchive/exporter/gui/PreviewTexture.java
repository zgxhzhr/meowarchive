package io.github.zgxhzhr.meowarchive.exporter.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 把离屏渲染出的 BufferedImage 包成一张动态贴图，供界面直接绘制。
 *
 * <p>每次刷新都新建一张贴图并换用新的贴图 ID：复用旧对象时上传后的画面
 * 在部分情况下不会生效（预览停在第一张图），重建最稳。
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
        next.updateDynamicTexture();
        ResourceLocation nextId = new ResourceLocation("meowarchive",
                "dynamic/entity_preview_" + COUNTER.incrementAndGet());
        Minecraft.getMinecraft().getTextureManager().loadTexture(nextId, next);
        close();
        texture = next;
        id = nextId;
        texSize = size;
    }

    /** 绑定当前贴图，调用方负责绘制四边形。 */
    void bind() {
        if (texture != null) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture.getGlTextureId());
        }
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
