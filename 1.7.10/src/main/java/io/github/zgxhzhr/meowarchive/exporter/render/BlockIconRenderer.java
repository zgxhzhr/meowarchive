package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.block.Block;
import net.minecraft.block.BlockSign;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.util.ForgeDirection;
import org.lwjgl.opengl.GL11;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

/**
 * 单方块图标：按方块 + metadata 渲染模型，并按方块实体 NBT 补上方块实体渲染器。
 *
 * <p>1.7.10 没有 BlockState，方块状态就是 metadata。渲染走 {@link RenderBlocks} 的世界渲染路径，
 * 但周边一律当作空气、亮度固定为全亮，只把生物群系查询映射回现场坐标，
 * 这样草、树叶、水这类依赖生物群系的方块仍然按现场取色（炼药锅里的水不会变白）。
 *
 * <p>先在大画布上试渲染一次量出实际像素范围，再换算到目标尺寸，保证高矮不一的模型都能完整居中。
 */
public final class BlockIconRenderer {
    private static final int FULL_BRIGHT = 0xF000F0;

    private BlockIconRenderer() {
    }

    /**
     * @param x       方块在 world 中的坐标，仅用于取生物群系水色等方块染色
     * @param tileTag 现场方块实体的完整 NBT；没有方块实体时为 null
     */
    public static BufferedImage render(Block block, int metadata, int x, int y, int z,
                                       NBTTagCompound tileTag, int size, BlockRenderOptions options) {
        if (block == null || block == Blocks.air || options == null || size <= 0) {
            return null;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null) {
            return null;
        }
        TileEntity tileEntity = createTileEntity(block, metadata, tileTag, mc.theWorld);
        // 告示牌这类方块本体 getRenderType() == -1，只靠方块实体渲染器出图
        if (block.getRenderType() == -1 && tileEntity == null) {
            return null;
        }
        PreviewAccess access = new PreviewAccess(mc.theWorld, block, metadata, x, z, tileEntity);
        try {
            float pitch = clamp(options.pitch, -90.0F, 90.0F);
            float yaw = options.yaw + frontYaw(block, metadata);

            // 探测：用更大的画布量出模型实际占据的像素范围，避免门、告示牌这类高模型被裁切。
            int probeSize = Math.max(size * 2, 256);
            float probeScale = probeSize * 0.45F;
            BufferedImage probe = draw(block, access, tileEntity, probeSize,
                    probeSize / 2.0F, probeSize / 2.0F, probeScale, yaw, pitch, 1.0F);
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

            BufferedImage image = draw(block, access, tileEntity, size, tx, ty, scale, yaw, pitch,
                    options.brightness);
            if (image == null) {
                return null;
            }
            return finish(image, options);
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块渲染异常: " + block, t);
            return null;
        }
    }

    private static BufferedImage draw(Block block, IBlockAccess access, TileEntity tileEntity,
                                      int size, float tx, float ty, float scale, float yaw,
                                      float pitch, float brightness) {
        OffscreenTarget target = null;
        boolean cullEnabled = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean matrixPushed = false;
        try {
            target = new OffscreenTarget(size);
            target.begin();
            // 外层为了竖直翻转做了 scale(-Y)，绕序被反过来；1.7.10 的 GUI 阶段可能还开着背面剔除，
            // 不关掉的话方块六面全被当背面剔掉，离屏读回就是全透明。
            GL11.glDisable(GL11.GL_CULL_FACE);

            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            // RenderBlocks 只写顶点 UV，不负责绑定贴图，这里手动绑定方块图集。
            Minecraft.getMinecraft().getTextureManager()
                    .bindTexture(TextureMap.locationBlocksTexture);

            GL11.glPushMatrix();
            matrixPushed = true;
            GL11.glTranslatef(tx, ty, 0.0F);
            // 与实体渲染一致：外层 -Y 翻转，把世界坐标里向上的 +Y 对到屏幕上方。
            GL11.glScalef(scale, -scale, scale);
            if (yaw != 0.0F) {
                GL11.glRotatef(yaw, 0.0F, 1.0F, 0.0F);
            }
            if (pitch != 0.0F) {
                GL11.glRotatef(pitch, 1.0F, 0.0F, 0.0F);
            }
            // 方块模型占 0..1，移到原点后以中心为旋转轴。
            GL11.glTranslatef(-0.5F, -0.5F, -0.5F);
            try {
                if (block.getRenderType() != -1) {
                    // 1.7.10 的 RenderBlocks 只往 Tessellator 里加顶点，不会自己 start/draw；
                    // 必须由调用方开一个批次并提交，否则几何从未提交到 GL，读回全透明。
                    net.minecraft.client.renderer.Tessellator tessellator =
                            net.minecraft.client.renderer.Tessellator.instance;
                    tessellator.startDrawingQuads();
                    try {
                        RenderBlocks renderBlocks = new RenderBlocks(access);
                        renderBlocks.renderBlockByRenderType(block, 0, 0, 0);
                    } catch (OutOfMemoryError oom) {
                        EntityIconRenderer.resetTessellator();
                        throw oom;
                    } catch (Throwable t) {
                        EntityIconRenderer.resetTessellator();
                        throw t;
                    }
                    tessellator.draw();
                }
            } catch (OutOfMemoryError oom) {
                EntityIconRenderer.resetTessellator();
                throw oom;
            } catch (Throwable t) {
                // 单个模组方块的渲染器出错时，至少保留方块实体部分
                ExporterLog.LOG.warn("方块模型渲染失败: {}", block, t);
                EntityIconRenderer.resetTessellator();
            }
            renderTileEntity(tileEntity);
            GL11.glPopMatrix();
            matrixPushed = false;

            BufferedImage image = target.read();
            if (image != null && brightness != 1.0F) {
                brighten(image, clamp(brightness, 0.1F, 2.0F));
            }
            return image;
        } catch (OutOfMemoryError oom) {
            EntityIconRenderer.resetTessellator();
            throw oom;
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块离屏绘制异常: " + block, t);
            EntityIconRenderer.resetTessellator();
            return null;
        } finally {
            if (matrixPushed) {
                GL11.glPopMatrix();
            }
            if (target != null) {
                target.close();
            }
            RenderUtil.restoreGuiState();
            if (cullEnabled) {
                GL11.glEnable(GL11.GL_CULL_FACE);
            }
        }
    }

    /** 方块实体模型走各自的渲染器；创建时已经按现场 NBT 复原过内容。 */
    private static void renderTileEntity(TileEntity tileEntity) {
        if (tileEntity == null) {
            return;
        }
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.thePlayer == null) {
                return;
            }
            TileEntityRendererDispatcher dispatcher = TileEntityRendererDispatcher.instance;
            dispatcher.cacheActiveRenderInfo(mc.theWorld, mc.getTextureManager(), mc.fontRenderer,
                    mc.thePlayer, 0.0F);
            // RenderGlobal 在方块实体阶段会打开标准光照并设置光照图；这里照做，避免箱子等模型全黑。
            net.minecraft.client.renderer.RenderHelper.enableStandardItemLighting();
            try {
                OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 240.0F, 240.0F);
                dispatcher.renderTileEntityAt(tileEntity, 0.0D, 0.0D, 0.0D, 0.0F);
            } finally {
                net.minecraft.client.renderer.RenderHelper.disableStandardItemLighting();
            }
        } catch (Throwable t) {
            // 单个模组方块实体渲染器出错时，至少保留方块本体
            ExporterLog.LOG.warn("方块实体渲染失败: {}", tileEntity.getClass().getName(), t);
        }
    }

    /** 按方块 + metadata 新建一个方块实体，再把现场 NBT 灌进去。 */
    private static TileEntity createTileEntity(Block block, int metadata, NBTTagCompound tag,
                                               World world) {
        TileEntity created = null;
        try {
            created = block.createTileEntity(world, metadata);
        } catch (Throwable t) {
            created = null;
        }
        if (created == null) {
            return null;
        }
        created.setWorldObj(world);
        if (tag != null && !tag.hasNoTags()) {
            try {
                created.readFromNBT(tag);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("方块实体 NBT 读取失败: {}", tag, t);
            }
        }
        return created;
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

    /** 线性提亮，保留 alpha 与原图的明暗比例。 */
    private static void brighten(BufferedImage image, float gain) {
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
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

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    /**
     * 告示牌默认把正面转向镜头，否则文字会反着、支撑木棍挡在板子前面。
     *
     * <p>1.7.10 的告示牌全部由 {@link BlockSign} 实现，墙式与站立式靠方块实例区分
     * （与原版 TileEntitySignRenderer 的判定一致）：站立式按 meta*22.5 度，
     * 墙式按 metadata 2=北 3=南 4=西 5=东 映射为 180/0/90/270 度。
     */
    private static float frontYaw(Block block, int metadata) {
        if (!(block instanceof BlockSign)) {
            return 0.0F;
        }
        if (block == Blocks.standing_sign) {
            return (metadata & 15) * 22.5F;
        }
        switch (metadata & 15) {
            case 2:
                return 180.0F;
            case 4:
                return 90.0F;
            case 5:
                return 270.0F;
            default:
                return 0.0F;
        }
    }

    /**
     * 单方块渲染用的世界视图：中心 (0,0,0) 是目标方块，其余位置都是空气，
     * 光照固定全亮；生物群系按现场坐标查询，保证草/水等染色正确。
     */
    private static final class PreviewAccess implements IBlockAccess {
        private final World world;
        private final Block block;
        private final int metadata;
        private final int originX;
        private final int originZ;
        /** 中心方块的方块实体：模组 ISBRH（管道、轴、机器）要靠它决定画什么。 */
        private final TileEntity tileEntity;

        private PreviewAccess(World world, Block block, int metadata, int originX, int originZ,
                              TileEntity tileEntity) {
            this.world = world;
            this.block = block;
            this.metadata = metadata;
            this.originX = originX;
            this.originZ = originZ;
            this.tileEntity = tileEntity;
        }

        private boolean center(int x, int y, int z) {
            return x == 0 && y == 0 && z == 0;
        }

        @Override
        public Block getBlock(int x, int y, int z) {
            return center(x, y, z) ? block : Blocks.air;
        }

        @Override
        public TileEntity getTileEntity(int x, int y, int z) {
            return center(x, y, z) ? tileEntity : null;
        }

        @Override
        public int getLightBrightnessForSkyBlocks(int x, int y, int z, int ignored) {
            return FULL_BRIGHT;
        }

        @Override
        public int getBlockMetadata(int x, int y, int z) {
            return center(x, y, z) ? metadata : 0;
        }

        @Override
        public int isBlockProvidingPowerTo(int x, int y, int z, int direction) {
            return 0;
        }

        @Override
        public boolean isAirBlock(int x, int y, int z) {
            return !center(x, y, z);
        }

        @Override
        public BiomeGenBase getBiomeGenForCoords(int x, int z) {
            return world.getBiomeGenForCoords(originX + x, originZ + z);
        }

        @Override
        public int getHeight() {
            return world.getHeight();
        }

        @Override
        public boolean extendedLevelsInChunkCache() {
            return world.extendedLevelsInChunkCache();
        }

        @Override
        public boolean isSideSolid(int x, int y, int z, ForgeDirection side, boolean _default) {
            return false;
        }
    }
}
