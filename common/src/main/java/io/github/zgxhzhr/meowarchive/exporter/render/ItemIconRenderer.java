package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.inventory.InventoryMenu;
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

            // 1.19.2 的 renderGuiItem 会按模型的 gui_light 决定打光，
            // 3D 方块在 GUI 里只有 0.4~0.5 的亮度，导出到透明背景上明显偏暗。
            // 这里照搬它的坐标变换，统一改用平面打光（三面亮度接近），并给 3D 模型补一点亮度。
            mc.getTextureManager().getTexture(InventoryMenu.BLOCK_ATLAS).setFilter(false, false);
            RenderSystem.setShaderTexture(0, InventoryMenu.BLOCK_ATLAS);
            PoseStack modelView = RenderSystem.getModelViewStack();
            modelView.pushPose();
            modelView.scale(size / 16.0F, size / 16.0F, 1.0F);
            modelView.translate(8.0D, 8.0D, 100.0F);
            modelView.scale(1.0F, -1.0F, 1.0F);
            modelView.scale(16.0F, 16.0F, 16.0F);
            RenderSystem.applyModelViewMatrix();

            Lighting.setupForFlatItems();
            BakedModel model = mc.getItemRenderer().getModel(stack, mc.level, mc.player, 0);
            if (model.isGui3d()) {
                RenderSystem.setShaderColor(1.3F, 1.3F, 1.3F, 1.0F);
            }
            mc.getItemRenderer().render(stack, ItemTransforms.TransformType.GUI, false, new PoseStack(),
                    iconBuffers, 15728880, OverlayTexture.NO_OVERLAY, model);
            iconBuffers.endBatch();
            RenderSystem.enableDepthTest();
            // 恢复原版 GUI 的三维打光，避免影响同帧后续渲染
            Lighting.setupFor3DItems();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();

            // 不同显卡 / 驱动 / 光影环境下 GUI 光照结果会有差异，读回像素时统一提亮。
            return target.read(ExporterConfig.get().iconBrightness);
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
}
