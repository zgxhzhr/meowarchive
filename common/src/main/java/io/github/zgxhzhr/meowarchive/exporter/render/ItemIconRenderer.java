package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.Lighting;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

import java.awt.image.BufferedImage;
import java.util.function.Consumer;

/**
 * 物品 / 方块物品图标：离屏渲染，直接复用原版物品模型管线。
 *
 * <p>1.21.8 的 GUI 物品也是按「物品图集」的姿态绘制：原点居中、Y 轴取负、1 模型单位 = 图标像素边长，
 * 这里保持同样的变换，保证与其它版本归档观感一致。
 */
public final class ItemIconRenderer {
    private static final int FULL_BRIGHT = 0xF000F0;

    /**
     * 3D 方块改用统一平面打光后不再偏暗，仅再补一点亮度，保证导出图观感一致。
     */
    private static final float BLOCK_GAIN = 1.3F;

    /** 线路一立体方块的小幅补偿：原版 3D 物品光照约 0.75 倍，归档期望略亮一点。 */
    private static final float LINE_ONE_BLOCK_GAIN = 1.15F;

    private ItemIconRenderer() {
    }

    public static void renderAsync(ItemStack stack, int size, Consumer<BufferedImage> done) {
        renderAsync(stack, size, ItemRenderMode.VANILLA, done);
    }

    public static void renderAsync(ItemStack stack, int size, ItemRenderMode mode, Consumer<BufferedImage> done) {
        Minecraft mc = Minecraft.getInstance();
        if (stack == null || stack.isEmpty() || mc.level == null) {
            done.accept(null);
            return;
        }
        try {
            // 带附魔光效的物品，光效偏移随游戏时间变化，静态图标里就是随机噪点；导出统一去掉光效
            ItemStack iconStack = stack.copy();
            iconStack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, false);
            ItemStackRenderState state = new ItemStackRenderState();
            mc.getItemModelResolver().updateForTopItem(state, iconStack, ItemDisplayContext.GUI, mc.level, null, 0);
            if (state.isEmpty()) {
                done.accept(null);
                return;
            }
            boolean gui3d = state.usesBlockLight();
            if (mode == ItemRenderMode.OFFSCREEN) {
                // 线路二：旧的离屏自绘。统一平面打光 + 3D 方块补 1.3 倍亮度。
                // 3D 方块的 ITEMS_3D 打光只有 0.4~0.5 亮度，导出到透明背景上明显偏暗。
                mc.gameRenderer.getLighting().setupFor(Lighting.Entry.ITEMS_FLAT);
            } else {
                // 线路一（默认）：与原版 GUI 物品图集一致，按模型是否使用方块光照选打光。
                mc.gameRenderer.getLighting().setupFor(
                        gui3d ? Lighting.Entry.ITEMS_3D : Lighting.Entry.ITEMS_FLAT);
            }
            float center = size / 2.0F;
            IconCapture.renderAsync(size, size, 1.0F, true, false, center, center,
                    (pose, buffers) -> state.render(pose, buffers, FULL_BRIGHT, OverlayTexture.NO_OVERLAY),
                    image -> {
                        if (image == null || ImageUtil.blank(image)) {
                            if (image != null) {
                                // 诊断：读回来的像素全透明；1.21.5 起走 GPU 抽象，取不到 GL 错误码
                                int first = image.getRGB(0, 0);
                                String dbg = (first >>> 24) + "," + ((first >> 16) & 0xFF) + ","
                                        + ((first >> 8) & 0xFF) + "," + (first & 0xFF) + ",";
                                ExporterLog.LOG.warn("物品图标全透明: {} GLerr={} 首字节={}",
                                        stack.getItem(), "n/a", dbg);
                            }
                            done.accept(null);
                        } else {
                            if (gui3d && mode == ItemRenderMode.OFFSCREEN) {
                                brighten(image, BLOCK_GAIN);
                            }
                            // 原版 3D 物品光照约 0.75 倍，立体方块略暗；只给线路一补 1.15 倍。
                            if (gui3d && mode != ItemRenderMode.OFFSCREEN) {
                                brighten(image, LINE_ONE_BLOCK_GAIN);
                            }
                            applyBrightness(image);
                            done.accept(image);
                        }
                    });
        } catch (OutOfMemoryError oom) {
            throw oom;
        } catch (Throwable t) {
            ExporterLog.LOG.error("物品渲染异常: " + stack.getItem(), t);
            done.accept(null);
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

    /** 线性提亮，保留 alpha 与原图的明暗比例。 */
    private static void brighten(BufferedImage image, float gain) {
        int width = image.getWidth();
        int height = image.getHeight();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = image.getRGB(x, y);
                if ((argb >>> 24) == 0) {
                    continue;
                }
                int r = Math.min(255, Math.round(((argb >> 16) & 0xFF) * gain));
                int g = Math.min(255, Math.round(((argb >> 8) & 0xFF) * gain));
                int b = Math.min(255, Math.round((argb & 0xFF) * gain));
                image.setRGB(x, y, (argb & 0xFF000000) | (r << 16) | (g << 8) | b);
            }
        }
    }
}
