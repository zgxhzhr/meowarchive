package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;

/**
 * 物品 / 方块物品图标：GUI 阶段离屏渲染。
 *
 * <p>线路一（默认）复刻原版物品栏的 GUI 光照与坐标；线路二是旧的离屏自绘，
 * 用平面打光并给 3D 方块补亮度。
 */
public final class ItemIconRenderer {
    /** 线路一立体方块的小幅补偿：原版 3D 物品光照约 0.75 倍，归档期望略亮一点。 */
    private static final float LINE_ONE_BLOCK_GAIN = 1.4F;
    /** 1.15/1.16 的 GameRenderer 只有私有 panoramicMode 字段，没有 setter，只能反射。 */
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
        OrderedBufferSource buffers = null;
        Boolean wasPanoramic = null;
        GraphicsStatus wasGraphics = null;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.enableAlphaTest();
            RenderSystem.defaultAlphaFunc();
            RenderSystem.enableRescaleNormal();
            RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            // 1.16.5 还是固定管线：投影矩阵用 ortho 直接设置（左上原点，y 向下）。
            setProjection(size, true);

            mc.getTextureManager().bind(TextureAtlas.LOCATION_BLOCKS);
            mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).setFilter(false, false);

            BakedModel model = mc.getItemRenderer().getModel(stack, mc.level, mc.player);
            PoseStack pose = new PoseStack();
            if (mode == ItemRenderMode.OFFSCREEN) {
                // 线路二：旧的离屏自绘。平面打光（三面亮度接近），并给 3D 方块补一点亮度，
                // 3D 方块会比原版亮，仅在需要旧效果时手动选择。
                pose.scale(size / 16.0F, size / 16.0F, 1.0F);
                pose.translate(8.0, 8.0, 100.0);
                pose.scale(1.0F, -1.0F, 1.0F);
                pose.scale(16.0F, 16.0F, 16.0F);
                Lighting.setupForFlatItems();
                RenderSystem.enableDepthTest();
                if (model.isGui3d()) {
                    RenderSystem.color4f(1.3F, 1.3F, 1.3F, 1.0F);
                }
            } else {
                // 线路一（默认）：复刻原版 renderGuiItem 的 GUI 光照与坐标。
                // 外层先平移到画布中心再放大，物品中心落在画布中央；立体方块补少量亮度。
                pose.translate(size / 2.0F, size / 2.0F, 0.0F);
                pose.scale(size / 16.0F, size / 16.0F, 1.0F);
                pose.translate(0.0F, 0.0F, 100.0F);
                pose.scale(1.0F, -1.0F, 1.0F);
                pose.scale(16.0F, 16.0F, 16.0F);
                // 原版按模型是否使用方块光照选择平面 / 三维打光。
                if (model.usesBlockLight()) {
                    Lighting.setupFor3DItems();
                    // 原版 3D 物品光照约 0.75 倍，立体方块偏暗，渲染前补 1.4 倍亮度；平面物品不加。
                    RenderSystem.color4f(LINE_ONE_BLOCK_GAIN, LINE_ONE_BLOCK_GAIN,
                            LINE_ONE_BLOCK_GAIN, 1.0F);
                } else {
                    Lighting.setupForFlatItems();
                }
                RenderSystem.enableDepthTest();
            }
            // 独立缓冲：不碰 HUD 共享 bufferSource，避免其它模组未提交的界面混进图标；
            // 先画不透明层，再逆序画半透明层，玻璃外壳才不会把内容物按深度剔除。
            wasPanoramic = setPanoramic(true);
            wasGraphics = lowerFabulous();
            buffers = new OrderedBufferSource();
            mc.getItemRenderer().render(stack, ItemTransforms.TransformType.GUI, false, pose,
                    buffers, 15728880, OverlayTexture.NO_OVERLAY, model);
            buffers.endBatch();
            buffers = null;
            RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.disableRescaleNormal();
            RenderSystem.disableAlphaTest();
            // 还原原版 GUI 的三维打光，避免影响同帧后续渲染
            Lighting.setupFor3DItems();

            BufferedImage image = target.read();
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
            if (buffers != null) {
                try {
                    buffers.discardBatch();
                } catch (Throwable ignored) {
                }
            }
            if (target != null) {
                target.close();
            }
            if (wasPanoramic != null) {
                setPanoramic(wasPanoramic);
            }
            if (wasGraphics != null) {
                restoreGraphics(wasGraphics);
            }
            Minecraft main = Minecraft.getInstance();
            main.getMainRenderTarget().bindWrite(true);
            restoreProjection(main);
            // 还原 GUI 阶段的物品打光，避免影响后续 HUD / 界面绘制
            Lighting.setupFor3DItems();
            RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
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

    /**
     * Fabulous 图形下 translucent RenderType 会把输出切到 levelRenderer 的半透明目标，
     * 之后的绘制和 glReadPixels 就落到主屏幕上了。1.16 的 useShaderTransparency()
     * 只看 graphicsMode（panoramicMode 字段不参与判断），所以离屏期间临时降到 Fancy。
     */
    static GraphicsStatus lowerFabulous() {
        Minecraft mc = Minecraft.getInstance();
        GraphicsStatus previous = mc.options.graphicsMode;
        if (previous == GraphicsStatus.FABULOUS) {
            mc.options.graphicsMode = GraphicsStatus.FANCY;
        }
        return previous;
    }

    static void restoreGraphics(GraphicsStatus previous) {
        if (previous != null) {
            Minecraft.getInstance().options.graphicsMode = previous;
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
        RenderSystem.matrixMode(GL11.GL_PROJECTION);
        RenderSystem.loadIdentity();
        if (yDown) {
            RenderSystem.ortho(0.0, size, size, 0.0, 1000.0, 3000.0);
        } else {
            RenderSystem.ortho(0.0, size, 0.0, size, 1000.0, 3000.0);
        }
        RenderSystem.matrixMode(GL11.GL_MODELVIEW);
        RenderSystem.loadIdentity();
        // 原版 GUI 的模型视图带一个 -2000 的 Z 平移，物品/实体都画在 z≈0..100，
        // 叠上平移后正好落进 ortho 的 1000~3000 深度范围；少了这一步所有几何都会被近平面裁掉。
        RenderSystem.translatef(0.0F, 0.0F, -2000.0F);
    }

    /** 还原 GUI 阶段的标准投影，避免影响后续 HUD 绘制。 */
    static void restoreProjection(Minecraft mc) {
        int width = mc.getWindow().getGuiScaledWidth();
        int height = mc.getWindow().getGuiScaledHeight();
        RenderSystem.matrixMode(GL11.GL_PROJECTION);
        RenderSystem.loadIdentity();
        RenderSystem.ortho(0.0, width, height, 0.0, 1000.0, 3000.0);
        RenderSystem.matrixMode(GL11.GL_MODELVIEW);
        RenderSystem.loadIdentity();
        RenderSystem.translatef(0.0F, 0.0F, -2000.0F);
    }
}
