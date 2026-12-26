package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;

/**
 * 物品 / 方块物品图标：GUI 阶段离屏渲染，走原版物品栏管线。
 */
public final class ItemIconRenderer {
    /** 线路一立体方块的小幅补偿：原版 3D 物品光照约 0.75 倍，归档期望略亮一点。 */
    private static final float LINE_ONE_BLOCK_GAIN = 1.65F;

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
        ItemStack iconStack = stack.copy();
        iconStack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, false);
        OffscreenTarget target = null;
        OrderedBufferSource iconBuffers = null;
        boolean wasPanoramic = mc.gameRenderer.isPanoramicMode();
        try {
            target = new OffscreenTarget(size);
            target.begin();

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.setProjectionMatrix(
                    new Matrix4f().setOrtho(0.0F, size, size, 0.0F, 1000.0F, 21000.0F),
                    ProjectionType.ORTHOGRAPHIC);

            // 自定义缓冲源：先画不透明层，再按相反顺序画半透明层（盐水、玻璃），
            // 保证玻璃最后盖在内容物上。原版 BufferSource 是“切换类型就立刻 flush”，
            // 玻璃总是第一个画，会把内容物按深度剔除。
            iconBuffers = new OrderedBufferSource();
            // 半透明模型的 RenderType 带 TRANSLUCENT_TARGET：Fabulous 图形下
            // 它会把输出切到 levelRenderer 的半透明缓冲，之后的绘制和 glReadPixels 就落到主屏幕上了。
            // 全景模式会让 useShaderTransparency() 恒为 false，从而让这些输出状态不切缓冲。
            mc.gameRenderer.setPanoramicMode(true);
            GuiGraphics graphics = new GuiGraphics(mc, iconBuffers);
            PoseStack pose = graphics.pose();
            pose.pushPose();
            try {
                // 1.21.2 的 GUI modelview 已由 GameRenderer 平移 -11000，这里不能再加
                pose.translate(size / 2.0F, size / 2.0F, 0.0F);
                pose.scale(size / 16.0F, size / 16.0F, 1.0F);
                if (mode == ItemRenderMode.OFFSCREEN) {
                    // 线路二：旧的离屏自绘。不走 GuiGraphics.renderItem：它按模型的 gui_light 决定打光，
                    // 3D 方块在 GUI 里只有 0.4~0.5 的亮度，导出到透明背景上明显偏暗。
                    // 统一改用平面打光（三面亮度接近），并给 3D 模型补一点亮度。
                    ItemStackRenderState state = new ItemStackRenderState();
                    mc.getItemModelResolver().updateForTopItem(state, iconStack, ItemDisplayContext.GUI,
                            false, mc.level, mc.player, 0);
                    if (state.isEmpty()) {
                        return null;
                    }
                    Lighting.setupForFlatItems();
                    pose.pushPose();
                    pose.translate(0.0F, 0.0F, 150.0F);
                    pose.scale(16.0F, -16.0F, 16.0F);
                    if (state.isGui3d()) {
                        RenderSystem.setShaderColor(1.3F, 1.3F, 1.3F, 1.0F);
                    }
                    state.render(pose, iconBuffers, 15728880, OverlayTexture.NO_OVERLAY);
                    graphics.flush();
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                    pose.popPose();
                } else {
                    // 线路一（默认）：原版物品栏渲染路径；立体方块按 1.65 倍补亮度，其余仍用平面光照。
                    ItemStackRenderState state = new ItemStackRenderState();
                    mc.getItemModelResolver().updateForTopItem(state, iconStack, ItemDisplayContext.GUI,
                            false, mc.level, mc.player, 0);
                    if (state.usesBlockLight()) {
                        Lighting.setupFor3DItems();
                        RenderSystem.setShaderColor(LINE_ONE_BLOCK_GAIN, LINE_ONE_BLOCK_GAIN,
                                LINE_ONE_BLOCK_GAIN, 1.0F);
                    } else {
                        Lighting.setupForFlatItems();
                    }
                    graphics.renderItem(iconStack, -8, -8);
                    graphics.flush();
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                }
            } finally {
                pose.popPose();
                RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                Lighting.setupFor3DItems();
            }

            BufferedImage image = target.read();
            if (image != null) {
                applyBrightness(image);
            }
            // 诊断：读回来的像素全透明，记录首个像素与 GL 错误，便于定位
            if (image != null && ImageUtil.blank(image)) {
                int first = image.getRGB(0, 0);
                String dbg = (first >>> 24) + "," + ((first >> 16) & 0xFF) + ","
                        + ((first >> 8) & 0xFF) + "," + (first & 0xFF) + ",";
                ExporterLog.LOG.warn("物品图标全透明: {} GLerr={} 首字节={}",
                        stack.getItem(), GL11.glGetError(), dbg);
            }
            return image;
        } catch (OutOfMemoryError oom) {
            throw oom;
        } catch (Throwable t) {
            ExporterLog.LOG.error("物品渲染异常: " + stack.getItem(), t);
            return null;
        } finally {
            Minecraft.getInstance().gameRenderer.setPanoramicMode(wasPanoramic);
            if (iconBuffers != null) {
                iconBuffers.discardBatch();
            }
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
