package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;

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
        OffscreenTarget target = null;
        try {
            // 上一轮可能还有未提交的批次，先冲到当前主目标，避免串进本次离屏纹理
            mc.renderBuffers().bufferSource().endBatch();
            target = new OffscreenTarget(size);
            target.begin();

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.setProjectionMatrix(
                    new Matrix4f().setOrtho(0.0F, size, size, 0.0F, 1000.0F, 21000.0F),
                    ProjectionType.ORTHOGRAPHIC);

            GuiGraphics graphics = new GuiGraphics(mc, mc.renderBuffers().bufferSource());
            PoseStack pose = graphics.pose();
            pose.pushPose();
            // 1.21.2 的 GUI modelview 已由 GameRenderer 平移 -11000，这里不能再加
            pose.translate(size / 2.0F, size / 2.0F, 0.0F);
            pose.scale(size / 16.0F, size / 16.0F, 1.0F);
            // 不走 GuiGraphics.renderItem：它按模型的 gui_light 决定打光，
            // 3D 方块在 GUI 里只有 0.4~0.5 的亮度，导出到透明背景上明显偏暗。
            // 统一改用平面打光（三面亮度接近），并给 3D 模型补一点亮度。
            // 带附魔光效的物品，光效偏移随游戏时间变化，静态图标里就是随机噪点；导出统一去掉光效
            ItemStack iconStack = stack.copy();
            iconStack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, false);
            ItemStackRenderState state = new ItemStackRenderState();
            mc.getItemModelResolver().updateForTopItem(state, iconStack, ItemDisplayContext.GUI,
                    false, mc.level, mc.player, 0);
            if (state.isEmpty()) {
                return null;
            }
            Lighting.setupForFlatItems();
            pose.translate(0.0F, 0.0F, 150.0F);
            pose.scale(16.0F, -16.0F, 16.0F);
            if (state.isGui3d()) {
                RenderSystem.setShaderColor(1.3F, 1.3F, 1.3F, 1.0F);
            }
            state.render(pose, mc.renderBuffers().bufferSource(), 15728880, OverlayTexture.NO_OVERLAY);
            graphics.flush();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            pose.popPose();

            BufferedImage image = target.read();
            if (image != null) {
                applyBrightness(image);
            }
            return image;
        } catch (Throwable t) {
            ExporterLog.LOG.error("物品渲染异常: " + stack.getItem(), t);
            return null;
        } finally {
            if (target != null) {
                target.close();
            }
            Minecraft main = Minecraft.getInstance();
            main.getMainRenderTarget().bindWrite(true);
            RenderSystem.setProjectionMatrix(
                    new Matrix4f().setOrtho(0.0F,
                            main.getWindow().getGuiScaledWidth(),
                            main.getWindow().getGuiScaledHeight(),
                            0.0F, 1000.0F, 21000.0F),
                    ProjectionType.ORTHOGRAPHIC);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    /** 不同显卡 / 驱动 / 光影环境下 GUI 光照结果会有差异，按配置倍数统一对 RGB 提亮。 */
    private static void applyBrightness(BufferedImage image) {
        float brightness = ExporterConfig.get().iconBrightness;
        if (brightness == 1.0F) {
            return;
        }
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                int a = argb >>> 24;
                if (a == 0) {
                    continue;
                }
                int r = Math.min(255, Math.round(((argb >> 16) & 0xFF) * brightness));
                int g = Math.min(255, Math.round(((argb >> 8) & 0xFF) * brightness));
                int b = Math.min(255, Math.round((argb & 0xFF) * brightness));
                image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
    }
}
