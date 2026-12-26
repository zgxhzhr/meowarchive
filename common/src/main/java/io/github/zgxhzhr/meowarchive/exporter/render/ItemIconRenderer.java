package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemStack;
import com.mojang.math.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;

/**
 * 物品 / 方块物品图标：GUI 阶段离屏渲染。
 *
 * <p>线路一（默认）复刻原版物品栏的 GUI 光照与坐标；线路二是旧的离屏自绘，
 * 用平面打光并给 3D 方块补亮度。
 */
public final class ItemIconRenderer {
    /** 线路一立体方块的小幅补偿：原版 3D 物品光照约 0.75 倍，归档期望略亮一点。 */
    private static final float LINE_ONE_BLOCK_GAIN = 1.4F;

    private ItemIconRenderer() {
    }

    public static BufferedImage render(ItemStack stack, int size) {
        return render(stack, size, ItemRenderMode.VANILLA);
    }

    public static BufferedImage render(ItemStack stack, int size, ItemRenderMode mode) {
        Minecraft mc = Minecraft.getInstance();
        if (stack.isEmpty()) {
            return null;
        }
        // 带附魔光效的物品，光效偏移随游戏时间变化，静态图标里就是随机噪点；导出统一去掉光效
        stack = stack.copy();
        stack.removeTagKey("Enchantments");
        stack.removeTagKey("StoredEnchantments");
        OffscreenTarget target = null;
        OrderedBufferSource iconBuffers = null;
        Matrix4f previousProjection = null;
        boolean wasPanoramic = mc.gameRenderer.isPanoramicMode();
        try {
            // 上一轮可能还有未提交的批次，先冲到当前主目标，避免串进本次离屏纹理
            mc.renderBuffers().bufferSource().endBatch();
            previousProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
            target = new OffscreenTarget(size);
            target.begin();

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.setProjectionMatrix(
                    Matrix4f.orthographic(0.0F, size, 0.0F, size, 1000.0F, 3000.0F));

            // 独立缓冲：共享的 GUI 缓冲里还有待提交的 HUD 顶点，一起刷进来会混进图标；
            // 同时先画不透明层、再逆序画半透明层，避免玻璃/液体把内容物按深度剔除。
            iconBuffers = new OrderedBufferSource();
            // Fabulous 下半透明 RenderType 会切到主渲染目标；全景模式下
            // Minecraft.useShaderTransparency() 恒为 false，输出会留在离屏纹理里。
            mc.gameRenderer.setPanoramicMode(true);

            PoseStack modelView = RenderSystem.getModelViewStack();
            modelView.pushPose();
            try {
                BakedModel model = mc.getItemRenderer().getModel(stack, mc.level, mc.player, 0);
                if (mode == ItemRenderMode.OFFSCREEN) {
                    // 线路二：旧的离屏自绘。平面打光（三面亮度接近），并给 3D 模型补一点亮度，
                    // 3D 方块会比原版亮，仅在需要旧效果时手动选择。
                    modelView.scale(size / 16.0F, size / 16.0F, 1.0F);
                    RenderSystem.applyModelViewMatrix();
                    PoseStack itemPose = new PoseStack();
                    itemPose.translate(8.0F, 8.0F, 100.0F);
                    itemPose.scale(16.0F, -16.0F, 16.0F);
                    Lighting.setupForFlatItems();
                    RenderSystem.enableDepthTest();
                    if (model.isGui3d()) {
                        RenderSystem.setShaderColor(1.3F, 1.3F, 1.3F, 1.0F);
                    }
                    mc.getItemRenderer().render(stack, ItemTransforms.TransformType.GUI, false, itemPose,
                            iconBuffers, 15728880,
                            OverlayTexture.NO_OVERLAY, model);
                    iconBuffers.endBatch();
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                } else {
                    // 线路一（默认）：与线路二相同的原版物品栏变换，但使用原版 GUI 光照，立体方块补少量亮度；
                    // 仍走私有缓冲，避免共享 GUI 缓冲串入图标或影响实体虚空拍照。
                    modelView.scale(size / 16.0F, size / 16.0F, 1.0F);
                    RenderSystem.applyModelViewMatrix();
                    PoseStack itemPose = new PoseStack();
                    itemPose.translate(8.0F, 8.0F, 100.0F);
                    itemPose.scale(16.0F, -16.0F, 16.0F);
                    if (model.usesBlockLight()) {
                        Lighting.setupFor3DItems();
                        // 原版 3D 物品光照约 0.75 倍，立体方块偏暗，渲染前补 1.4 倍亮度；平面物品不加。
                        RenderSystem.setShaderColor(LINE_ONE_BLOCK_GAIN, LINE_ONE_BLOCK_GAIN,
                                LINE_ONE_BLOCK_GAIN, 1.0F);
                    } else {
                        Lighting.setupForFlatItems();
                    }
                    RenderSystem.enableDepthTest();
                    mc.getItemRenderer().render(stack, ItemTransforms.TransformType.GUI, false, itemPose,
                            iconBuffers, 15728880, OverlayTexture.NO_OVERLAY, model);
                    iconBuffers.endBatch();
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                }
            } finally {
                modelView.popPose();
                RenderSystem.applyModelViewMatrix();
                Lighting.setupFor3DItems();
            }

            BufferedImage image = target.read();
            // 诊断：读回来的像素全透明，记录首个像素与 GL 错误，便于定位
            if (image != null && ImageUtil.blank(image)) {
                int first = image.getRGB(0, 0);
                String dbg = (first >>> 24) + "," + ((first >> 16) & 0xFF) + ","
                        + ((first >> 8) & 0xFF) + "," + (first & 0xFF) + ",";
                ExporterLog.LOG.warn("物品图标全透明: {} GLerr={} 首字节={}",
                        stack.getItem(), GL11.glGetError(), dbg);
            }
            return applyBrightness(image);
        } catch (OutOfMemoryError oom) {
            throw oom;
        } catch (Throwable t) {
            ExporterLog.LOG.error("物品渲染异常: " + stack.getItem(), t);
            return null;
        } finally {
            if (iconBuffers != null) {
                iconBuffers.discardBatch();
            }
            Minecraft main = Minecraft.getInstance();
            main.gameRenderer.setPanoramicMode(wasPanoramic);
            if (target != null) {
                target.close();
            }
            main.getMainRenderTarget().bindWrite(true);
            if (previousProjection != null) {
                RenderSystem.setProjectionMatrix(previousProjection);
            }
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    /**
     * 不同显卡 / 驱动 / 光影环境下 GUI 光照结果会有差异，允许在配置里统一提亮。
     * 只对物品 / 方块图标生效，alpha 保持不变；亮度为 1.0 时原样返回。
     */
    private static BufferedImage applyBrightness(BufferedImage image) {
        float brightness = ExporterConfig.get().iconBrightness;
        if (image == null || brightness == 1.0F) {
            return image;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = image.getRGB(x, y);
                int a = (argb >>> 24) & 0xFF;
                if (a == 0) {
                    continue;
                }
                int r = Math.min(255, Math.round(((argb >> 16) & 0xFF) * brightness));
                int g = Math.min(255, Math.round(((argb >> 8) & 0xFF) * brightness));
                int b = Math.min(255, Math.round((argb & 0xFF) * brightness));
                image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return image;
    }
}
