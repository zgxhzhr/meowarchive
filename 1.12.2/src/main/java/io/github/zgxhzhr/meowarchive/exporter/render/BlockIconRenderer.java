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
        TileEntity tile = createTileEntity(mc, state, pos, blockEntityTag);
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

    /** 工厂创建结果：区分入口不可用、工厂抛错和明确返回空。 */
    private static final class Creation {
        final boolean available;
        final boolean failed;
        final TileEntity entity;

        Creation(boolean available, boolean failed, TileEntity entity) {
            this.available = available;
            this.failed = failed;
            this.entity = entity;
        }
    }

    /**
     * 方块在当前状态是否明确不创建实体（多格方块副格）。
     *
     * <p>只有“方块本身是方块实体方块、但当前状态返回不创建实体”且没有对应实体记录时
     * 才返回 true；普通无实体方块仍走原有模型/粒子回退，不能被误判。
     */
    public static boolean isExplicitlyEmpty(IBlockState state, NBTTagCompound tag) {
        if (state == null) {
            return false;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.world == null) {
            return false;
        }
        Boolean stateHas = stateHasTileEntity(state);
        Boolean blockHas = blockHasTileEntity(state);
        if (stateHas == null || blockHas == null) {
            return false;
        }
        boolean recorded = hasRecordedEntity(tag);
        if (stateHas) {
            Creation creation = createFromState(mc, state);
            if (!creation.available || creation.failed) {
                return false;
            }
            if (creation.entity != null) {
                return false;
            }
            return !recorded;
        }
        return blockHas && !recorded;
    }

    private static Boolean stateHasTileEntity(IBlockState state) {
        try {
            return state.getBlock().hasTileEntity(state);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("方块状态 hasTileEntity 调用失败 {}: {}", state, t.toString());
            return null;
        }
    }

    private static Boolean blockHasTileEntity(IBlockState state) {
        try {
            return state.getBlock().hasTileEntity(state.getBlock().getDefaultState());
        } catch (Throwable t) {
            return null;
        }
    }

    private static Creation createFromState(Minecraft mc, IBlockState state) {
        try {
            return new Creation(true, false, state.getBlock().createTileEntity(mc.world, state));
        } catch (Throwable t) {
            ExporterLog.LOG.debug("方块实体工厂创建失败 {}: {}", state, t.toString());
            return new Creation(true, true, null);
        }
    }

    private static boolean hasRecordedEntity(NBTTagCompound tag) {
        return tag != null && tag.hasKey("id");
    }

    private static TileEntity restoreFromNbt(Minecraft mc, NBTTagCompound tag) {
        if (!hasRecordedEntity(tag)) {
            return null;
        }
        try {
            return TileEntity.create(mc.world, tag.copy());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("方块实体 NBT 读取失败: {}", t.toString());
            return null;
        }
    }

    private static TileEntity legacyWorldTile(Minecraft mc, BlockPos pos) {
        try {
            return mc.world.getTileEntity(pos);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 按方块状态创建独立的方块实体，并把现场 NBT 灌进去。
     *
     * <p>优先走方块自己的状态工厂（1.12.2 的 {@code Block#createTileEntity(World, IBlockState)}），
     * 状态明确不创建实体且没有实体记录时不生成实例，避免给多格方块副格套上主格实体。
     * 有实体 ID 的 NBT 仍会尝试重建；工厂抛错或旧式元数据方块无法区分时保留原回退。
     */
    private static TileEntity createTileEntity(Minecraft mc, IBlockState state, BlockPos pos,
                                               NBTTagCompound tag) {
        TileEntity tile = null;
        Boolean stateHas = stateHasTileEntity(state);
        Boolean blockHas = blockHasTileEntity(state);
        boolean recorded = hasRecordedEntity(tag);
        if (stateHas != null && blockHas != null) {
            if (stateHas) {
                Creation creation = createFromState(mc, state);
                if (creation.available && !creation.failed && creation.entity != null) {
                    tile = creation.entity;
                    if (tag != null && !tag.hasNoTags()) {
                        try {
                            tile.readFromNBT(tag.copy());
                        } catch (Throwable t) {
                            ExporterLog.LOG.warn("方块实体 NBT 读取失败: {}", t.toString());
                        }
                    }
                } else if (creation.available && !creation.failed) {
                    // 工厂明确为空：仅有实体记录时按 NBT 恢复。
                    if (recorded) {
                        tile = restoreFromNbt(mc, tag);
                    }
                } else if (recorded) {
                    tile = restoreFromNbt(mc, tag);
                } else {
                    // 工厂抛错：保留现场实例恢复路径。
                    tile = legacyWorldTile(mc, pos);
                }
            } else if (blockHas) {
                if (recorded) {
                    tile = restoreFromNbt(mc, tag);
                }
            } else if (recorded) {
                // 普通方块不应带上实体；异常的 NBT 记录仍按 ID 恢复。
                tile = restoreFromNbt(mc, tag);
            }
        } else {
            // 状态钩子不可用：保持原有 NBT 重建 + 现场实例回退。
            tile = restoreFromNbt(mc, tag);
            if (tile == null) {
                tile = legacyWorldTile(mc, pos);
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
