package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.joml.Vector4f;

import java.awt.image.BufferedImage;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Consumer;

/**
 * 离屏图标捕获：新建 RGBA 纹理 → 用提交节点渲染 → GPU 回读 → 转 BufferedImage。
 *
 * <p>渲染走「提交节点 + FeatureRenderDispatcher + RenderPass」，
 * 回读是异步回调，所以 {@link #renderAsync} 通过 Consumer 交付结果，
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
    private static final int BUFFER_USAGE = 9;
    private static final Vector4f CLEAR = new Vector4f(0.0F, 0.0F, 0.0F, 0.0F);

    /**
     * 离屏渲染专用的 FeatureRenderDispatcher + RenderBuffers：使用独立的顶点缓冲，
     * 不碰本帧世界/HUD 共用的共享缓冲，避免其它内容混进图标或被推迟到屏幕上。
     * 26.3 的提交节点经 PreparedFrame 直接画进本方法自建的 RenderPass，并按
     * 「先不透明、后半透明（远到近）」的顺序执行，等价于 1.21.1 的 OrderedBufferSource。
     */
    private static RenderBuffers iconRenderBuffers;
    private static FeatureRenderDispatcher iconDispatcher;

    private IconCapture() {
    }

    private static synchronized FeatureRenderDispatcher dispatcher() {
        if (iconDispatcher == null) {
            Minecraft mc = Minecraft.getInstance();
            iconRenderBuffers = new RenderBuffers(0);
            iconDispatcher = new FeatureRenderDispatcher(iconRenderBuffers, mc.getModelManager(),
                    mc.getAtlasManager(), mc.font, mc.gameRenderer.gameRenderState());
        }
        return iconDispatcher;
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
        ProjectionMatrixBuffer projectionBuffer = null;
        try {
            color = device.createTexture(() -> "meowarchive icon", COLOR_USAGE, GpuFormat.RGBA8_UNORM,
                    size, size, 1, 1);
            colorView = device.createTextureView(color);
            depth = device.createTexture(() -> "meowarchive icon depth", DEPTH_USAGE, GpuFormat.D32_FLOAT,
                    size, size, 1, 1);
            depthView = device.createTextureView(depth);
            device.createCommandEncoder().clearColorAndDepthTextures(color, CLEAR, depth, 0.0);

            Projection projection = new Projection();
            projection.setupOrtho(-1000.0F, 1000.0F, size, size, true);
            projectionBuffer = new ProjectionMatrixBuffer("meowarchive icon");
            RenderSystem.setProjectionMatrix(projectionBuffer.getBuffer(projection), ProjectionType.ORTHOGRAPHIC);

            FeatureRenderDispatcher.PreparedFrame prepared = null;
            try {
                PoseStack pose = new PoseStack();
                pose.translate(centerX, centerY, 0.0F);
                // 物品对齐 GuiItemAtlas（Y 负、Z 正）；实体对齐 PictureInPictureRenderer（Y 正、Z 负）
                pose.scale(scale, flipY ? -scale : scale, flipZ ? -scale : scale);
                SubmitNodeStorage nodes = new SubmitNodeStorage();
                scene.submit(pose, nodes);

                FeatureRenderDispatcher dispatcher = dispatcher();
                prepared = dispatcher.prepareFrame(nodes);
                try (RenderPass pass = device.createCommandEncoder().createRenderPass(
                        () -> "meowarchive icon",
                        RenderPassLayout.simple("meowarchive icon", GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT),
                        colorView, Optional.empty(), depthView, OptionalDouble.empty())) {
                    RenderSystem.bindDefaultUniforms(pass);
                    FeatureRenderDispatcher.renderAllFeatures(pass, prepared);
                }
            } finally {
                if (prepared != null) prepared.close();
                if (iconRenderBuffers != null) {
                    try {
                        iconRenderBuffers.endFrame();
                    } catch (Throwable ignored) {
                    }
                }
            }

            GpuTexture source = color;
            GpuTextureView sourceView = colorView;
            GpuTexture depthTexture = depth;
            GpuTextureView depthTextureView = depthView;
            ProjectionMatrixBuffer projBuffer = projectionBuffer;
            GpuBuffer buffer = device.createBuffer(() -> "meowarchive icon buffer", BUFFER_USAGE,
                    (long) size * size * 4);
            device.createCommandEncoder().copyTextureToBuffer(source, buffer, 0L, 0);
            RenderSystem.queueFencedTask(() -> {
                BufferedImage image = null;
                try {
                    image = toImage(buffer, size);
                } catch (Throwable t) {
                    image = null;
                } finally {
                    buffer.close();
                    sourceView.close();
                    source.close();
                    depthTextureView.close();
                    depthTexture.close();
                    projBuffer.close();
                }
                done.accept(image);
            });
        } catch (OutOfMemoryError oom) {
            cleanup(color, colorView, depth, depthView, projectionBuffer);
            throw oom;
        } catch (Throwable t) {
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.error("离屏图标渲染失败", t);
            cleanup(color, colorView, depth, depthView, projectionBuffer);
            done.accept(null);
        }
    }

    private static void cleanup(GpuTexture color, GpuTextureView colorView, GpuTexture depth,
            GpuTextureView depthView, ProjectionMatrixBuffer projectionBuffer) {
        if (projectionBuffer != null) projectionBuffer.close();
        if (depthView != null) depthView.close();
        if (depth != null) depth.close();
        if (colorView != null) colorView.close();
        if (color != null) color.close();
    }

    /** 把回读缓冲转成 ARGB BufferedImage，保留透明度。 */
    private static BufferedImage toImage(GpuBuffer buffer, int size) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        // 不同显卡 / 驱动 / 光影环境下 GUI 光照结果会有差异，允许在配置里统一提亮。
        float brightness = ExporterConfig.get().iconBrightness;
        try (GpuBufferSlice.MappedView view = buffer.map(true, false)) {
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    int v = view.data().getInt((x + y * size) * 4);
                    int a = (v >>> 24) & 0xFF;
                    int b = (v >>> 16) & 0xFF;
                    int g = (v >>> 8) & 0xFF;
                    int r = v & 0xFF;
                    // 透明背景上按 SRC_ALPHA 混合得到的是预乘颜色（颜色已被 alpha 压暗），
                    // 直接写成 PNG 会发黑；这里还原成直通 alpha。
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
        }
        return image;
    }
}
