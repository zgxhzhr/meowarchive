package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.ItemStack;
import com.mojang.math.Matrix4f;

import java.awt.image.BufferedImage;

/**
 * 物品 / 方块物品图标：GUI 阶段离屏渲染，走原版物品栏管线。
 */
public final class ItemIconRenderer {
    private ItemIconRenderer() {
    }

    public static BufferedImage render(ItemStack stack, int size) {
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
        boolean wasPanoramic = false;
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
            wasPanoramic = mc.gameRenderer.isPanoramicMode();
            mc.gameRenderer.setPanoramicMode(true);

            // 原版的 renderGuiItem / renderGuiItemModel 会自己平移 / 缩放并提交批次，
            // 这里在模型视图栈上先放大到目标尺寸，物品中心落在画布中央。
            PoseStack modelView = RenderSystem.getModelViewStack();
            modelView.pushPose();
            modelView.scale(size / 16.0F, size / 16.0F, 1.0F);
            RenderSystem.applyModelViewMatrix();
            // 不走 renderGuiItem：它按模型的 gui_light 决定打光，
            // 3D 方块在 GUI 里只有 0.4~0.5 的亮度，导出到透明背景上明显偏暗。
            // 统一改用平面打光（三面亮度接近），并给 3D 模型补一点亮度。
            PoseStack itemPose = new PoseStack();
            itemPose.translate(8.0F, 8.0F, 100.0F);
            itemPose.scale(16.0F, -16.0F, 16.0F);
            var model = mc.getItemRenderer().getModel(stack, mc.level, mc.player, 0);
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
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();

            return applyBrightness(target.read());
        } catch (Throwable t) {
            ExporterLog.LOG.error("物品渲染异常: " + stack.getItem(), t);
            return null;
        } finally {
            // 必须在离屏帧缓冲仍然绑定时刷完，否则剩余几何会落到主画面或默认帧缓冲。
            if (iconBuffers != null) {
                iconBuffers.endBatch();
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
