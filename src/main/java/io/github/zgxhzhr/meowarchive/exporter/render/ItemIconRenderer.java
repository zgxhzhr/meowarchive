package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.item.ItemStack;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;

/**
 * 物品 / 方块物品图标：GUI 阶段离屏渲染，走原版物品栏管线。
 */
public final class ItemIconRenderer {
    /**
     * GUI 标准打光带旋转，3D 方块模型在离屏渲染里会偏暗；
     * 统一改用平面打光后，再按其它版本的观感给 3D 模型补 1.3 倍亮度，平面物品不受影响。
     */
    private static final float BLOCK_GAIN = 1.3F;
    /** 线路一：原版 GUI 光照下立体方块偏暗，读回后按像素补 1.4 倍亮度，平面物品不受影响。 */
    private static final float LINE_ONE_BLOCK_GAIN = 1.4F;

    private ItemIconRenderer() {
    }

    public static BufferedImage render(ItemStack stack, int size) {
        return render(stack, size, ItemRenderMode.VANILLA);
    }

    public static BufferedImage render(ItemStack stack, int size, ItemRenderMode mode) {
        Minecraft mc = Minecraft.getMinecraft();
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        // 带附魔光效的物品，光效偏移随游戏时间变化，静态图标里就是随机噪点；导出统一去掉光效
        stack = stack.copy();
        if (stack.getTagCompound() != null) {
            stack.getTagCompound().removeTag("Enchantments");
            stack.getTagCompound().removeTag("StoredEnchantments");
        }
        OffscreenTarget target = null;
        boolean depthWrites = false;
        boolean lighting = false;
        boolean matrixPushed = false;
        try {
            // 清掉上一次渲染可能留在共享 Tessellator 里的几何，避免串进本张图标
            RenderUtil.resetTessellator();
            target = new OffscreenTarget(size);
            target.begin();

            GlStateManager.enableRescaleNormal();
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ZERO);
            GlStateManager.enableDepth();
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            if (mode == ItemRenderMode.OFFSCREEN) {
                // 线路二：平面打光（不带 GUI 旋转），对应其它版本的平面物品光照
                RenderHelper.enableStandardItemLighting();
            } else {
                // 线路一（默认）：原版物品栏的 GUI 标准打光
                RenderHelper.enableGUIStandardItemLighting();
            }
            lighting = true;

            // 1.12.2 没有 RenderType/分层缓冲，物品模型的所有 quad 在一次绘制里提交。
            // 半透明外壳（玻璃罐等）若写深度，会把后画的内容物按深度剔除，表现为内容缺失、
            // 盖子被压住；关掉深度写入后，外壳不再遮挡内容，内容/玻璃按模型烘焙顺序叠加。
            GlStateManager.depthMask(false);
            depthWrites = true;
            GlStateManager.pushMatrix();
            matrixPushed = true;
            GlStateManager.scale(size / 16.0F, size / 16.0F, 1.0F);
            mc.getRenderItem().renderItemIntoGUI(stack, 0, 0);
            GlStateManager.popMatrix();
            matrixPushed = false;
            GlStateManager.depthMask(true);
            depthWrites = false;

            RenderHelper.disableStandardItemLighting();
            lighting = false;
            GlStateManager.disableRescaleNormal();
            GlStateManager.disableBlend();
            GlStateManager.disableDepth();

            BufferedImage image = target.read();
            if (image != null) {
                // 不同显卡 / 驱动 / 光影环境下 GUI 光照结果会有差异，允许在配置里统一提亮。
                float gain = ExporterConfig.get().iconBrightness;
                // 只有线路二的 3D 方块补 1.3 倍亮度。
                if (mode == ItemRenderMode.OFFSCREEN && isGui3d(mc, stack)) {
                    gain *= BLOCK_GAIN;
                }
                if (gain != 1.0F) {
                    brighten(image, gain);
                }
            }
            // 线路一（默认）：原版 3D 物品光照约 0.75 倍，立体方块偏暗，读回后补 1.4 倍亮度；平面物品不加。
            if (image != null && mode != ItemRenderMode.OFFSCREEN && isGui3d(mc, stack)) {
                brighten(image, LINE_ONE_BLOCK_GAIN);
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
            if (lighting) {
                RenderHelper.disableStandardItemLighting();
            }
            if (matrixPushed) {
                GlStateManager.popMatrix();
            }
            if (depthWrites) {
                GlStateManager.depthMask(true);
            }
            if (target != null) {
                target.close();
            }
            RenderUtil.resetTessellator();
            RenderUtil.restoreGuiState();
        }
    }

    private static boolean isGui3d(Minecraft mc, ItemStack stack) {
        try {
            return mc.getRenderItem().shouldRenderItemIn3D(stack);
        } catch (Throwable e) {
            return stack.getItem() instanceof net.minecraft.item.ItemBlock;
        }
    }

    /** 线性提亮，保留 alpha 与原图的明暗比例。 */
    private static void brighten(BufferedImage image, float gain) {
        int width = image.getWidth();
        int height = image.getHeight();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = image.getRGB(x, y);
                int a = argb >>> 24;
                if (a == 0) {
                    continue;
                }
                int r = Math.min(255, Math.round(((argb >> 16) & 0xFF) * gain));
                int g = Math.min(255, Math.round(((argb >> 8) & 0xFF) * gain));
                int b = Math.min(255, Math.round((argb & 0xFF) * gain));
                image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
    }
}
