package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderItem;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.awt.image.BufferedImage;

/**
 * 物品 / 方块物品图标：GUI 阶段离屏渲染，走原版物品栏管线。
 */
public final class ItemIconRenderer {
    /**
     * 3D 方块改用平面打光后不再偏暗，仅再补一点亮度，
     * 使方块图标与原版观感及其它版本归档一致；平面物品不受影响。
     */
    private static final float BLOCK_GAIN = 1.3F;
    /** 线路一：原版 GUI 光照下立体方块偏暗，读回后按像素补 1.4 倍亮度，平面物品不受影响。 */
    private static final float LINE_ONE_BLOCK_GAIN = 1.4F;
    /** 自定义物品渲染钩子要一个 RenderBlocks 实例；只用来给模组渲染器读方块模型。 */
    private static final RenderBlocks CUSTOM_BLOCKS = new RenderBlocks();

    private ItemIconRenderer() {
    }

    public static BufferedImage render(ItemStack stack, int size) {
        return render(stack, size, ItemRenderMode.VANILLA);
    }

    public static BufferedImage render(ItemStack stack, int size, ItemRenderMode mode) {
        Minecraft mc = Minecraft.getMinecraft();
        if (stack == null || stack.getItem() == null) {
            return null;
        }
        // 带附魔光效的物品，光效偏移随游戏时间变化，静态图标里就是随机噪点；导出统一去掉光效
        stack = stack.copy();
        if (stack.hasTagCompound()) {
            stack.getTagCompound().removeTag("ench");
            stack.getTagCompound().removeTag("StoredEnchantments");
        }
        OffscreenTarget target = null;
        boolean lighting = false;
        boolean matrixPushed = false;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            GL11.glEnable(GL12.GL_RESCALE_NORMAL);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            if (mode == ItemRenderMode.OFFSCREEN) {
                // 线路二：不用 GUI 标准打光（带 -30/165 的旋转，3D 方块只有 0.4~0.5 的亮度），
                // 换成不带旋转的标准物品打光；平面物品本来就不参与打光，亮度不受影响。
                RenderHelper.enableStandardItemLighting();
            } else {
                // 线路一（默认）：原版物品栏的 GUI 标准打光
                RenderHelper.enableGUIStandardItemLighting();
            }
            lighting = true;

            GL11.glPushMatrix();
            matrixPushed = true;
            GL11.glScalef(size / 16.0F, size / 16.0F, 1.0F);
            // 不用 renderItemAndEffectIntoGUI：它会给附魔物品叠一层 glint，
            // 而 glint 的混合模式会把整块区域的目标 alpha 清零，离屏读回来就是全透明。
            // 静态图标只需要物品本体，跳过 glint 也更稳定。
            //
            // 但 renderItemIntoGUI 不经过 Forge 的 INVENTORY 自定义渲染钩子，
            // 全靠 IItemRenderer 画物品的模组（RotaryCraft 这类）会退化成缺失贴图。
            // 所以先手动问一次钩子，返回 true 说明已经画好，才走原版图标。
            if (!renderCustomInventoryItem(stack)) {
                RenderItem.getInstance().renderItemIntoGUI(mc.fontRenderer,
                        mc.getTextureManager(), stack, 0, 0);
            }
            GL11.glPopMatrix();
            matrixPushed = false;

            RenderHelper.disableStandardItemLighting();
            lighting = false;
            GL11.glDisable(GL12.GL_RESCALE_NORMAL);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_DEPTH_TEST);

            BufferedImage image = target.read();
            // 不同显卡 / 驱动 / 光影环境下 GUI 光照结果会有差异，允许在配置里统一提亮。
            float brightness = ExporterConfig.get().iconBrightness;
            if (image != null && brightness != 1.0F) {
                brighten(image, brightness);
            }
            // 只有线路二的 3D 方块补 1.3 倍亮度。
            if (image != null && mode == ItemRenderMode.OFFSCREEN && rendersIn3D(stack)) {
                brighten(image, BLOCK_GAIN);
            }
            // 线路一（默认）：原版 3D 物品光照约 0.75 倍，立体方块偏暗，读回后补 1.4 倍亮度；平面物品不加。
            if (image != null && mode != ItemRenderMode.OFFSCREEN && rendersIn3D(stack)) {
                brighten(image, LINE_ONE_BLOCK_GAIN);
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
                GL11.glPopMatrix();
            }
            if (target != null) {
                target.close();
            }
            // 渲染器异常时可能让 Tessellator 停在绘制状态，之后的 HUD 绘制会抛 Already tesselating。
            EntityIconRenderer.resetTessellator();
            RenderUtil.restoreGuiState();
        }
    }

    /**
     * 让 Forge 的 INVENTORY 自定义渲染钩子先画一遍（模组 IItemRenderer 走的正是这条路）。
     * 没有自定义渲染器时返回 false，调用方继续走原版图标。
     */
    private static boolean renderCustomInventoryItem(ItemStack stack) {
        try {
            if (net.minecraftforge.client.MinecraftForgeClient.getItemRenderer(stack,
                    net.minecraftforge.client.IItemRenderer.ItemRenderType.INVENTORY) == null) {
                return false;
            }
            return net.minecraftforge.client.ForgeHooksClient.renderInventoryItem(CUSTOM_BLOCKS,
                    Minecraft.getMinecraft().getTextureManager(), stack, true, 0.0F, 0.0F, 0.0F);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("自定义物品渲染失败 {}: {}", stack.getItem(), t.toString());
            return false;
        }
    }

    /** 3D 方块模型（renderItemIn3d 走的方块）在图标里仍需补亮度，平面物品保持原样。 */
    private static boolean rendersIn3D(ItemStack stack) {
        if (!(stack.getItem() instanceof ItemBlock)) {
            return false;
        }
        try {
            Block block = Block.getBlockFromItem(stack.getItem());
            return block != null && RenderBlocks.renderItemIn3d(block.getRenderType());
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
}
