package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.CachedOrthoProjectionMatrixBuffer;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.PanoramicScreenshotParameters;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.joml.Vector3f;

import java.awt.image.BufferedImage;
import java.util.function.Consumer;

/**
 * 离屏图标捕获：新建 RGBA 纹理 → 用提交节点渲染 → GPU 回读 → 转 BufferedImage。
 *
 * <p>渲染走「提交节点 + FeatureRenderDispatcher」，回读是异步回调，
 * 所以 {@link #renderAsync} 通过 Consumer 交付结果，
 * 调用方需要在拿到结果前跳过后续帧的渲染请求。
 */
public final class IconCapture {
    /** 一次离屏绘制：往提交收集器里写几何体。 */
    @FunctionalInterface
    public interface Scene {
        void submit(PoseStack pose, SubmitNodeCollector collector);
    }

    private static final int COLOR_USAGE =
            GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC
                    | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;
    private static final int DEPTH_USAGE =
            GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_RENDER_ATTACHMENT;
    private static final int BUFFER_USAGE = GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ;

    /** 离屏专用的 FeatureRenderDispatcher：绑定独立 OrderedBufferSource，不碰 HUD 共享批次。 */
    private static FeatureRenderDispatcher iconDispatcher;
    private static OrderedBufferSource iconBuffers;
    private static OrderedBufferSource iconCrumblingBuffers;
    private static OutlineBufferSource iconOutlineBuffers;

    private IconCapture() {
    }

    private static synchronized FeatureRenderDispatcher dispatcher() {
        if (iconDispatcher == null) {
            Minecraft mc = Minecraft.getInstance();
            iconBuffers = new OrderedBufferSource();
            iconCrumblingBuffers = new OrderedBufferSource();
            iconOutlineBuffers = new OutlineBufferSource();
            iconDispatcher = new FeatureRenderDispatcher(new SubmitNodeStorage(), mc.getBlockRenderer(),
                    iconBuffers, mc.getAtlasManager(), iconOutlineBuffers, iconCrumblingBuffers, mc.font);
        }
        return iconDispatcher;
    }

    private static void flushBuffers() {
        iconBuffers.endBatch();
        iconCrumblingBuffers.endBatch();
        iconOutlineBuffers.endOutlineBatch();
    }

    private static void discardBuffers() {
        iconBuffers.discardBatch();
        iconCrumblingBuffers.discardBatch();
        iconOutlineBuffers.endOutlineBatch();
    }

    /**
     * @param size   输出边长（像素）
     * @param scale  模型单位（方块）→ 像素的缩放
     * @param flipY  Y 轴是否取负（与 flipZ 配合对齐原版两套姿态）
     * @param flipZ  Z 轴是否取负（实体走原版 PIP 姿态，物品走物品图集姿态）
     * @param centerX 模型原点在纹理中的 X 位置
     * @param centerY 模型原点在纹理中的 Y 位置
     * @param scene  往提交收集器写几何体的回调
     * @param done   渲染结果回调（失败时为 null）
     */
    public static void renderAsync(int size, float scale, boolean flipY, boolean flipZ, float centerX, float centerY,
                                   Scene scene, Consumer<BufferedImage> done) {
        GpuDevice device = RenderSystem.getDevice();
        GpuTexture color = null;
        GpuTextureView colorView = null;
        GpuTexture depth = null;
        GpuTextureView depthView = null;
        CachedOrthoProjectionMatrixBuffer projectionBuffer = null;
        try {
            color = device.createTexture(() -> "meowarchive icon", COLOR_USAGE, TextureFormat.RGBA8,
                    size, size, 1, 1);
            colorView = device.createTextureView(color);
            depth = device.createTexture(() -> "meowarchive icon depth", DEPTH_USAGE, TextureFormat.DEPTH32,
                    size, size, 1, 1);
            depthView = device.createTextureView(depth);
            // 深度必须清成 1.0（最远），清 0 会让所有片元都过不了深度测试
            device.createCommandEncoder().clearColorAndDepthTextures(color, 0, depth, 1.0);

            projectionBuffer = new CachedOrthoProjectionMatrixBuffer("meowarchive icon", -1000.0F, 1000.0F, true);
            RenderSystem.setProjectionMatrix(projectionBuffer.getBuffer(size, size), ProjectionType.ORTHOGRAPHIC);

            RenderSystem.outputColorTextureOverride = colorView;
            RenderSystem.outputDepthTextureOverride = depthView;
            // 原版 GuiItemAtlas 在绘制前会显式重置裁剪框，否则会沿用上一处 GUI 的 scissor 把画面裁空
            RenderSystem.enableScissorForRenderTypeDraws(0, 0, size, size);
            Minecraft mc = Minecraft.getInstance();
            // 改进透明度/Fabulous 下，半透明 RenderType 可能切到主渲染目标；
            // 临时进入全景截图模式，让输出保持在离屏纹理里。
            PanoramicScreenshotParameters previousPanorama =
                    mc.gameRenderer.getPanoramicScreenshotParameters();
            mc.gameRenderer.setPanoramicScreenshotParameters(
                    new PanoramicScreenshotParameters(new Vector3f(0.0F, 0.0F, 1.0F)));
            FeatureRenderDispatcher dispatcher = dispatcher();
            boolean committed = false;
            try {
                PoseStack pose = new PoseStack();
                pose.translate(centerX, centerY, 0.0F);
                // 物品对齐 GuiItemAtlas（Y 负、Z 正）；实体对齐 PictureInPictureRenderer（Y 正、Z 负）
                pose.scale(scale, flipY ? -scale : scale, flipZ ? -scale : scale);
                SubmitNodeStorage nodes = dispatcher.getSubmitNodeStorage();
                scene.submit(pose, nodes);
                dispatcher.renderAllFeatures();
                flushBuffers();
                committed = true;
            } finally {
                try {
                    dispatcher.getSubmitNodeStorage().clear();
                    // 异常退出时丢弃未提交批次，避免残留几何被提交到下一张画布
                    if (!committed) {
                        discardBuffers();
                    }
                    // 部分模组渲染器（例如 GeckoLib 的护甲层）只用全局 level 缓冲，不理会传入的收集器；
                    // 在离屏画布仍绑定时把全局缓冲冲进来，避免内容丢到主画面。
                    try {
                        Minecraft.getInstance().renderBuffers().bufferSource().endBatch();
                    } catch (Throwable ignored) {
                    }
                } finally {
                    mc.gameRenderer.setPanoramicScreenshotParameters(previousPanorama);
                    RenderSystem.disableScissorForRenderTypeDraws();
                    RenderSystem.outputColorTextureOverride = null;
                    RenderSystem.outputDepthTextureOverride = null;
                }
            }

            GpuTexture source = color;
            GpuTextureView sourceView = colorView;
            GpuTexture depthTexture = depth;
            GpuTextureView depthTextureView = depthView;
            CachedOrthoProjectionMatrixBuffer projBuffer = projectionBuffer;
            GpuBuffer buffer = device.createBuffer(() -> "meowarchive icon buffer", BUFFER_USAGE,
                    (long) size * size * 4);
            device.createCommandEncoder().copyTextureToBuffer(source, buffer, 0L, () -> {
                try {
                    BufferedImage image;
                    try (GpuBuffer.MappedView view = device.createCommandEncoder().mapBuffer(buffer, true, false)) {
                        image = toImage(view, size);
                    }
                    done.accept(image);
                } catch (OutOfMemoryError oom) {
                    throw oom;
                } catch (Throwable t) {
                    done.accept(null);
                } finally {
                    buffer.close();
                    sourceView.close();
                    source.close();
                    depthTextureView.close();
                    depthTexture.close();
                    projBuffer.close();
                }
            }, 0);
        } catch (OutOfMemoryError oom) {
            if (projectionBuffer != null) {
                projectionBuffer.close();
            }
            if (depthView != null) {
                depthView.close();
            }
            if (depth != null) {
                depth.close();
            }
            if (colorView != null) {
                colorView.close();
            }
            if (color != null) {
                color.close();
            }
            throw oom;
        } catch (Throwable t) {
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.error("离屏图标渲染失败", t);
            if (projectionBuffer != null) {
                projectionBuffer.close();
            }
            if (depthView != null) {
                depthView.close();
            }
            if (depth != null) {
                depth.close();
            }
            if (colorView != null) {
                colorView.close();
            }
            if (color != null) {
                color.close();
            }
            done.accept(null);
        }
    }

    /** 把回读缓冲转成 ARGB BufferedImage，保留透明度。 */
    private static BufferedImage toImage(GpuBuffer.MappedView view, int size) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        // 不同显卡 / 驱动 / 光影环境下 GUI 光照结果会有差异，允许在配置里统一提亮。
        float brightness = ExporterConfig.get().iconBrightness;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int v = view.data().getInt((x + y * size) * 4);
                int a = (v >>> 24) & 0xFF;
                int b = (v >>> 16) & 0xFF;
                int g = (v >>> 8) & 0xFF;
                int r = v & 0xFF;
                // 透明背景上按 SRC_ALPHA 混合得到的是预乘颜色；还原成直通 alpha。
                if (a > 0 && a < 255) {
                    r = Math.min(255, (r * 255 + a / 2) / a);
                    g = Math.min(255, (g * 255 + a / 2) / a);
                    b = Math.min(255, (b * 255 + a / 2) / a);
                }
                if (brightness != 1.0F && a > 0) {
                    r = Math.min(255, Math.round(r * brightness));
                    g = Math.min(255, Math.round(g * brightness));
                    b = Math.min(255, Math.round(b * brightness));
                }
                image.setRGB(x, size - 1 - y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return image;
    }
}
