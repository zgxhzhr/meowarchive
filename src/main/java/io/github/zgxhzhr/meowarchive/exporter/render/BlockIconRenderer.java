package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockRendererDispatcher;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.opengl.GL11;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

/**
 * 单方块图标：按方块状态渲染模型，并按方块实体 NBT 补上方块实体渲染器（箱子、告示牌、旗帜等）。
 *
 * <p>流程与 {@link EntityIconRenderer} 一致：离屏帧缓冲 + 固定管线变换 + 读像素。
 * 先用更大的画布试渲染一次量出实际像素范围，再换算到目标尺寸，保证高矮不一的模型都能完整居中。
 *
 * <p>1.12.2 没有 RenderType，方块模型统一走 BlockRendererDispatcher#renderBlock：
 * 它会把现场世界与坐标一起传进去，水、草这类依赖生物群系染色的方块才能取到正确颜色。
 */
public final class BlockIconRenderer {
    private BlockIconRenderer() {
    }

    /**
     * @param pos            方块在 world 中的位置，用于取生物群系水色等方块染色
     * @param blockEntityTag 现场方块实体的完整 NBT；没有方块实体时为 null
     */
    public static BufferedImage render(IBlockState state, BlockPos pos, NBTTagCompound blockEntityTag,
                                       int size, BlockRenderOptions options) {
        if (state == null || options == null || size <= 0) {
            return null;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null) {
            return null;
        }
        // 告示牌在 1.12.2 是 INVISIBLE，模型完全交给方块实体渲染器，
        // 不能在这里直接判空，否则会在创建方块实体之前就返回；空图最终由 draw 返回 null。
        // 清掉上一次渲染可能留在共享 Tessellator 里的几何，避免串进本张图标
        RenderUtil.resetTessellator();
        TileEntity tile = createTileEntity(mc, pos, blockEntityTag);
        try {
            float pitch = clamp(options.pitch, -90.0F, 90.0F);
            float yaw = options.yaw + frontYaw(state);

            // 探测：用更大的画布量出模型实际占据的像素范围，避免门、告示牌这类高模型被裁切。
            int probeSize = Math.max(size * 2, 256);
            float probeScale = probeSize * 0.45F;
            BufferedImage probe = draw(state, pos, tile, probeSize,
                    probeSize / 2.0F, probeSize / 2.0F, probeScale, yaw, pitch, options.brightness);
            int[] box = probe == null ? null : bounds(probe);
            if (box == null) {
                return null;
            }

            float contentW = box[2] - box[0] + 1;
            float contentH = box[3] - box[1] + 1;
            float zoom = clamp(options.zoom, 0.2F, 4.0F);
            float ratio = Math.min(size * 0.82F / contentW, size * 0.82F / contentH);
            float scale = probeScale * ratio * zoom;
            float tx = size / 2.0F
                    - ((box[0] + box[2] + 1) / 2.0F - probeSize / 2.0F) * ratio * zoom
                    + options.offsetX * size;
            float ty = size / 2.0F
                    - ((box[1] + box[3] + 1) / 2.0F - probeSize / 2.0F) * ratio * zoom
                    - options.offsetY * size;

            BufferedImage image = draw(state, pos, tile, size, tx, ty, scale, yaw, pitch,
                    options.brightness);
            if (image == null) {
                return null;
            }
            return finish(image, options);
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块渲染异常: " + state, t);
            return null;
        }
    }

    private static BufferedImage draw(IBlockState state, BlockPos pos, TileEntity tile,
                                      int size, float tx, float ty, float scale, float yaw,
                                      float pitch, float brightness) {
        Minecraft mc = Minecraft.getMinecraft();
        OffscreenTarget target = null;
        boolean matrixPushed = false;
        boolean lighting = false;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            GlStateManager.enableTexture2D();
            GlStateManager.enableRescaleNormal();
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ZERO);
            GlStateManager.enableDepth();
            GlStateManager.depthFunc(GL11.GL_LEQUAL);
            GlStateManager.enableCull();
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);

            GlStateManager.pushMatrix();
            matrixPushed = true;
            GlStateManager.translate(tx, ty, 0.0F);
            GlStateManager.scale(scale, -scale, scale);
            GlStateManager.rotate(yaw, 0.0F, 1.0F, 0.0F);
            GlStateManager.rotate(pitch, 1.0F, 0.0F, 0.0F);
            GlStateManager.translate(-0.5F, -0.5F, -0.5F);

            RenderHelper.enableStandardItemLighting();
            lighting = true;
            if (state.getRenderType() == EnumBlockRenderType.MODEL) {
                renderBlockModel(mc, state, pos);
            }
            renderTileEntity(tile);
            RenderHelper.disableStandardItemLighting();
            lighting = false;
            GlStateManager.popMatrix();
            matrixPushed = false;

            GlStateManager.disableRescaleNormal();
            GlStateManager.disableDepth();
            GlStateManager.disableBlend();

            BufferedImage image = target.read();
            if (image != null) {
                float b = clamp(brightness, 0.1F, 2.0F);
                if (Math.abs(b - 1.0F) > 0.001F) {
                    dim(image, b);
                }
            }
            return image;
        } catch (OutOfMemoryError oom) {
            throw oom;
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块离屏绘制异常: " + state, t);
            return null;
        } finally {
            if (lighting) {
                RenderHelper.disableStandardItemLighting();
            }
            if (matrixPushed) {
                GlStateManager.popMatrix();
            }
            if (target != null) {
                target.close();
            }
            RenderUtil.resetTessellator();
            RenderUtil.restoreGuiState();
        }
    }

    /**
     * 交给原版 BlockRendererDispatcher 按现场世界坐标绘制：
     * 染色由 BlockColors 用真实世界/坐标查表，水的颜色不会退化成纯白。
     */
    private static void renderBlockModel(Minecraft mc, IBlockState state, BlockPos pos) {
        BlockRendererDispatcher dispatcher = mc.getBlockRendererDispatcher();
        GlStateManager.bindTexture(mc.getTextureMapBlocks().getGlTextureId());
        BufferBuilder buffer = Tessellator.getInstance().getBuffer();
        boolean translucent = state.getBlock().getBlockLayer() == BlockRenderLayer.TRANSLUCENT;
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.BLOCK);
        // 半透明方块按原版半透明层处理：不写深度，避免玻璃/水把后画的内容剔除。
        if (translucent) {
            GlStateManager.depthMask(false);
        }
        try {
            dispatcher.renderBlock(state, pos, mc.world, buffer);
            Tessellator.getInstance().draw();
        } catch (RuntimeException e) {
            RenderUtil.resetTessellator();
            throw e;
        } catch (OutOfMemoryError oom) {
            RenderUtil.resetTessellator();
            throw oom;
        } finally {
            if (translucent) {
                GlStateManager.depthMask(true);
            }
        }
    }

    /** 方块实体渲染器由原版派发，坐标传 0：外层矩阵已经把方块移到中心。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void renderTileEntity(TileEntity tile) {
        if (tile == null) {
            return;
        }
        try {
            TileEntityRendererDispatcher dispatcher = TileEntityRendererDispatcher.instance;
            if (dispatcher == null) {
                return;
            }
            TileEntitySpecialRenderer renderer = dispatcher.getRenderer(tile);
            if (renderer != null) {
                dispatcher.render(tile, 0.0D, 0.0D, 0.0D, 0.0F, -1, 1.0F);
            }
        } catch (Throwable t) {
            // 单个模组方块实体渲染器出错时，至少保留方块本体
            ExporterLog.LOG.warn("方块实体渲染失败: {}", tile.getClass().getName(), t);
        }
    }

    /** 按现场 NBT 复制一份方块实体；复制失败时退回世界里的现场实例。 */
    private static TileEntity createTileEntity(Minecraft mc, BlockPos pos, NBTTagCompound tag) {
        TileEntity tile = null;
        if (tag != null && !tag.hasNoTags()) {
            try {
                tile = TileEntity.create(mc.world, tag.copy());
            } catch (Throwable t) {
                ExporterLog.LOG.warn("方块实体 NBT 读取失败: {}", t.toString());
            }
        }
        if (tile == null) {
            try {
                tile = mc.world.getTileEntity(pos);
            } catch (Throwable ignored) {
                tile = null;
            }
        }
        if (tile != null) {
            try {
                tile.setWorld(mc.world);
                tile.setPos(pos);
                tile.updateContainingBlockInfo();
            } catch (Throwable ignored) {
                // 渲染器仍可能可用，不因状态复位失败而丢弃
            }
        }
        return tile;
    }

    /** 背景在 Java2D 侧合成，避免在离屏渲染里再铺一层全屏面片。 */
    private static BufferedImage finish(BufferedImage image, BlockRenderOptions options) {
        if (options.transparent) {
            return image;
        }
        BufferedImage out = new BufferedImage(image.getWidth(), image.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setColor(new Color(options.background, true));
            g.fillRect(0, 0, out.getWidth(), out.getHeight());
            g.drawImage(image, 0, 0, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** 返回内容边界 {x0, y0, x1, y1}，无内容返回 null。 */
    private static int[] bounds(BufferedImage image) {
        int x0 = Integer.MAX_VALUE;
        int y0 = Integer.MAX_VALUE;
        int x1 = -1;
        int y1 = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) >>> 24) > 8) {
                    if (x < x0) {
                        x0 = x;
                    }
                    if (x > x1) {
                        x1 = x;
                    }
                    if (y < y0) {
                        y0 = y;
                    }
                    if (y > y1) {
                        y1 = y;
                    }
                }
            }
        }
        return x1 < 0 ? null : new int[]{x0, y0, x1, y1};
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 按倍率调整整张图像素亮度，保留 alpha。 */
    private static void dim(BufferedImage image, float factor) {
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                int a = argb >>> 24;
                if (a == 0) {
                    continue;
                }
                int r = Math.min(255, Math.round(((argb >> 16) & 0xFF) * factor));
                int g = Math.min(255, Math.round(((argb >> 8) & 0xFF) * factor));
                int b = Math.min(255, Math.round((argb & 0xFF) * factor));
                image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
    }

    /**
     * 告示牌、箱子、楼梯这类带水平朝向的方块，默认把正面转向镜头，
     * 否则告示牌的文字会反着、支撑木棍挡在板子前面。
     *
     * <p>1.12.2 的方块状态只暴露属性表，没有 BlockStateProperties 常量表，
     * 只能按属性名 facing 查找；竖直朝向（上/下）不参与旋转。
     */
    private static float frontYaw(IBlockState state) {
        for (IProperty<?> property : state.getProperties().keySet()) {
            if (!"facing".equals(property.getName())) {
                continue;
            }
            Comparable<?> value = state.getProperties().get(property);
            if (value instanceof EnumFacing) {
                switch ((EnumFacing) value) {
                    case SOUTH:
                        return 0.0F;
                    case WEST:
                        return 90.0F;
                    case NORTH:
                        return 180.0F;
                    case EAST:
                        return 270.0F;
                    default:
                        return 0.0F;
                }
            }
        }
        return 0.0F;
    }
}
