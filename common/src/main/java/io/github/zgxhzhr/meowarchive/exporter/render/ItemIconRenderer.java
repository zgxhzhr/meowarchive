package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.Lighting;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

import java.awt.image.BufferedImage;
import java.util.function.Consumer;

/**
 * 物品 / 方块物品图标：离屏渲染，走原版物品模型管线。
 */
public final class ItemIconRenderer {
    private static final int FULL_BRIGHT = 0xF000F0;

    private ItemIconRenderer() {
    }

    public static void renderAsync(ItemStack stack, int size, Consumer<BufferedImage> done) {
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
            // 3D 方块的 ITEMS_3D 打光只有 0.4~0.5 亮度，导出到透明背景上明显偏暗；统一用平面打光
            mc.gameRenderer.getLighting().setupFor(Lighting.Entry.ITEMS_FLAT);
            float center = size / 2.0F;
            IconCapture.renderAsync(size, size, true, false, center, center,
                    (pose, collector) -> state.submit(pose, collector, FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0),
                    image -> {
                        if (image == null || ImageUtil.blank(image)) {
                            done.accept(null);
                        } else {
                            applyBrightness(image);
                            done.accept(image);
                        }
                    });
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
}
