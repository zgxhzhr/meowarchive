package io.github.zgxhzhr.meowarchive.exporter.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.TextureResources;

import java.awt.image.BufferedImage;

/**
 * 把离屏渲染出的 BufferedImage 包成一张动态贴图，供界面直接 blit。
 *
 * <p>26.4 的贴图系统改为 RenderPearl，动态图直接建 TextureResources，
 * 用完由本类 close 释放，不再经过 TextureManager 注册。
 */
final class PreviewTexture {
    private TextureResources texture;
    private int texSize;

    GpuTextureView view() {
        return texture == null ? null : texture.textureView();
    }

    GpuSampler sampler() {
        return texture == null ? null : texture.sampler();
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
        NativeImage nativeImage = new NativeImage(NativeImage.Format.RGBA, size, size, false);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                // NativeImage 内部是 ABGR，setPixel 会做 ARGB → ABGR 转换
                nativeImage.setPixel(x, y, image.getRGB(x, y));
            }
        }
        TextureResources next = TextureResources.from2dImage(
                () -> "meowarchive entity preview", nativeImage);
        close();
        texture = next;
        texSize = size;
    }

    void close() {
        if (texture != null) {
            texture.close();
            texture = null;
        }
        texSize = 0;
    }
}
