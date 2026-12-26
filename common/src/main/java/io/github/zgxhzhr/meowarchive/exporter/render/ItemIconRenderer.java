package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.Lighting;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;

/**
 * 物品 / 方块物品图标：GUI 阶段离屏渲染，走原版物品栏管线。
 */
public final class ItemIconRenderer {
    /**
     * 3D 方块改用统一平面打光后不再偏暗，仅再补一点亮度，
     * 使方块图标与原版观感及其它版本归档一致；平面物品不受影响。
     */
    private static final float BLOCK_GAIN = 1.3F;
    /** 线路一立体方块的小幅补偿：原版 3D 物品光照约 0.75 倍，归档期望略亮一点。 */
    private static final float LINE_ONE_BLOCK_GAIN = 1.4F;
    /** 1.14–1.16 的 GameRenderer 只有私有 panoramicMode 字段，没有 setter，只能反射。 */
    private static final Field PANORAMIC_FIELD = findPanoramicField();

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
        Boolean wasPanoramic = null;
        boolean lightingPushed = false;
        boolean matrixPushed = false;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            GlStateManager.enableBlend();
            GlStateManager.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            // 1.14.4 还是固定管线：投影矩阵用 ortho 直接设置（左上原点，y 向下）。
            setProjection(size, true);

            GlStateManager.pushLightingAttributes();
            lightingPushed = true;
            if (mode == ItemRenderMode.OFFSCREEN) {
                // 线路二：平面打光（标准物品光照，不带 GUI 旋转），
                // 效果对应其它版本的 Lighting.setupForFlatItems()。
                Lighting.turnOn();
            } else {
                // 线路一（默认）：原版 HUD 物品栏使用的 GUI 标准打光
                Lighting.turnOnGui();
            }

            // 16×16 的 GUI 物品放大到整张画布。物品栏管线的坐标原点是左上角，
            // 与这里的 y 向下投影一致；读取像素时再做一次上下翻转即可。
            wasPanoramic = setPanoramic(true);
            GlStateManager.pushMatrix();
            matrixPushed = true;
            GlStateManager.scalef(size / 16.0F, size / 16.0F, 1.0F);
            mc.getItemRenderer().renderGuiItem(stack, 0, 0);
            GlStateManager.popMatrix();
            matrixPushed = false;
            // 渲染完立即恢复白色，避免增益影响后续绘制。
            GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);

            Lighting.turnOff();
            GlStateManager.popAttributes();
            lightingPushed = false;

            BufferedImage image = target.read();
            // 画面级增益只给线路二的 3D 方块补 1.3 倍；
            // 线路一在读取后按模型补 1.4 倍（renderGuiItem 内部会把颜色重置成白色，不能靠 color4f）。
            if (image != null && mode != ItemRenderMode.OFFSCREEN && isGui3d(mc, stack)) {
                brighten(image, LINE_ONE_BLOCK_GAIN);
            }
            if (image != null && mode == ItemRenderMode.OFFSCREEN && isGui3d(mc, stack)) {
                brighten(image, BLOCK_GAIN);
            }
            // 不同显卡 / 驱动 / 光影环境下 GUI 光照结果会有差异，允许在配置里统一提亮。
            float brightness = ExporterConfig.get().iconBrightness;
            if (image != null && brightness != 1.0F) {
                brighten(image, brightness);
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
            if (matrixPushed) {
                GlStateManager.popMatrix();
            }
            if (lightingPushed) {
                Lighting.turnOff();
                GlStateManager.popAttributes();
            }
            if (target != null) {
                target.close();
            }
            if (wasPanoramic != null) {
                setPanoramic(wasPanoramic);
            }
            Minecraft main = Minecraft.getInstance();
            main.getMainRenderTarget().bindWrite(true);
            restoreProjection(main);
            GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    private static Field findPanoramicField() {
        try {
            Field field = net.minecraft.client.renderer.GameRenderer.class.getDeclaredField("panoramicMode");
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 切换全景模式，返回切换前的值；字段不存在时返回 false。 */
    static boolean setPanoramic(boolean value) {
        if (PANORAMIC_FIELD == null) {
            return false;
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            boolean previous = PANORAMIC_FIELD.getBoolean(mc.gameRenderer);
            PANORAMIC_FIELD.setBoolean(mc.gameRenderer, value);
            return previous;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isGui3d(Minecraft mc, ItemStack stack) {
        try {
            return mc.getItemRenderer().isGui3d(stack);
        } catch (Throwable e) {
            return false;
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

    /** yDown=true 时原点在左上角（GUI 习惯），false 时左下角（实体渲染习惯）。 */
    static void setProjection(int size, boolean yDown) {
        GlStateManager.matrixMode(GL11.GL_PROJECTION);
        GlStateManager.loadIdentity();
        if (yDown) {
            GlStateManager.ortho(0.0, size, size, 0.0, 1000.0, 3000.0);
        } else {
            GlStateManager.ortho(0.0, size, 0.0, size, 1000.0, 3000.0);
        }
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.loadIdentity();
        // 原版 GUI 的模型视图带一个 -2000 的 Z 平移，物品/实体都画在 z≈0..100，
        // 叠上平移后正好落进 ortho 的 1000~3000 深度范围；少了这一步所有几何都会被近平面裁掉。
        GlStateManager.translatef(0.0F, 0.0F, -2000.0F);
    }

    /** 还原 GUI 阶段的标准投影，避免影响后续 HUD 绘制。 */
    static void restoreProjection(Minecraft mc) {
        int width = mc.window.getGuiScaledWidth();
        int height = mc.window.getGuiScaledHeight();
        GlStateManager.matrixMode(GL11.GL_PROJECTION);
        GlStateManager.loadIdentity();
        GlStateManager.ortho(0.0, width, height, 0.0, 1000.0, 3000.0);
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.loadIdentity();
        GlStateManager.translatef(0.0F, 0.0F, -2000.0F);
    }
}
