package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.math.Axis;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.AbstractBannerBlock;
import net.minecraft.world.level.block.AbstractChestBlock;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.ConduitBlock;
import net.minecraft.world.level.block.DecoratedPotBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * 单方块图标：按方块状态渲染模型，并按方块实体 NBT 补上方块实体渲染器（箱子、告示牌、旗帜等）。
 *
 * <p>流程与 {@link EntityIconRenderer} 一致：离屏纹理 + 有序缓冲 + 全景模式 + 读像素。
 * 先用更大的画布试渲染一次量出实际像素范围，再换算到目标尺寸，保证高矮不一的模型都能完整居中。
 */
public final class BlockIconRenderer {
    private static final int LIGHT = 0xF000F0;

    private BlockIconRenderer() {
    }

    /**
     * @param pos            方块在 world 中的位置，仅用于取生物群系水色等方块染色
     * @param blockEntityTag 现场方块实体的完整 NBT；没有方块实体时为 null
     */
    public static BufferedImage render(BlockState state, BlockPos pos, CompoundTag blockEntityTag,
                                       int size, BlockRenderOptions options) {
        if (state == null || options == null || size <= 0) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        // 告示牌等方块在部分版本是 RenderShape.INVISIBLE，模型完全交给方块实体渲染器，
        // 不能在这里直接判空，否则会在 createBlockEntity 之前就返回。
        BlockEntity blockEntity = createBlockEntity(state, blockEntityTag);
        try {
            float pitch = clamp(options.pitch, -90.0F, 90.0F);
            float yaw = options.yaw + frontYaw(state);

            // 探测：用更大的画布量出模型实际占据的像素范围，避免门、告示牌这类高模型被裁切。
            int probeSize = Math.max(size * 2, 256);
            float probeScale = probeSize * 0.45F;
            BufferedImage probe = draw(state, pos, blockEntity, probeSize,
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

            BufferedImage image = draw(state, pos, blockEntity, size, tx, ty, scale, yaw, pitch,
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

    /**
     * 六个正投影面之一：固定比例把方块铺满画布，供结构预览把六张图贴回同一个立方体。
     *
     * <p>与 {@link #render} 的差别是不做探测缩放：方块边界必须正好压在画布边界上，
     * 否则六个面贴回去会露缝。朝向也不额外加 {@code frontYaw}，要的就是世界坐标轴对齐。
     */
    public static BufferedImage renderCubeFace(BlockState state, BlockPos pos, CompoundTag blockEntityTag,
                                               int size, Direction face) {
        if (state == null || face == null || size <= 0) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        BlockEntity blockEntity = createBlockEntity(state, blockEntityTag);
        float yaw = 0.0F;
        float pitch = 0.0F;
        switch (face) {
            case UP -> pitch = 90.0F;
            case DOWN -> pitch = -90.0F;
            case SOUTH -> yaw = 0.0F;
            case WEST -> yaw = 90.0F;
            case EAST -> yaw = -90.0F;
            case NORTH -> yaw = 180.0F;
        }
        try {
            return draw(state, pos, blockEntity, size, size / 2.0F, size / 2.0F, size, yaw, pitch,
                    1.0F);
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块面渲染异常: " + state, t);
            return null;
        }
    }

    /**
     * 立体饼图的单面（用于头像、旗帜这类不规则模型）：取景框是「方块 + 上方一格」，
     * 因为旗帜的布料本身就是两格高，按一格取景会被裁成半截。
     *
     * <p>水平方向同样放宽到两格：方块占画面正中一半，方便反推坐标。
     */
    public static BufferedImage renderBillboardFace(BlockState state, BlockPos pos,
                                                    CompoundTag blockEntityTag, int size, Direction face) {
        if (state == null || face == null || size <= 0) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        BlockEntity blockEntity = createBlockEntity(state, blockEntityTag);
        float yaw = switch (face) {
            case SOUTH -> 0.0F;
            case WEST -> 90.0F;
            case EAST -> -90.0F;
            case NORTH -> 180.0F;
            default -> 0.0F;
        };
        try {
            return draw(state, pos, blockEntity, size, size / 2.0F, size * 0.75F, size / 2.0F,
                    yaw, 0.0F, 1.0F);
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块面渲染异常: " + state, t);
            return null;
        }
    }

    private static BufferedImage draw(BlockState state, BlockPos pos, BlockEntity blockEntity,
                                      int size, float tx, float ty, float scale, float yaw,
                                      float pitch, float brightness) {
        Minecraft mc = Minecraft.getInstance();
        TextureTarget target = null;
        ByteBuffer buffer = null;
        OrderedBufferSource buffers = null;
        boolean wasPanoramic = mc.gameRenderer.isPanoramicMode();
        try {
            target = new TextureTarget(size, size, true, Minecraft.ON_OSX);
            target.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            target.clear(Minecraft.ON_OSX);
            target.bindWrite(true);

            RenderSystem.clearColor(0.0F, 0.0F, 0.0F, 0.0F);
            RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.enableDepthTest();
            float b = clamp(brightness, 0.1F, 2.0F);
            RenderSystem.setShaderColor(b, b, b, 1.0F);
            RenderSystem.setProjectionMatrix(
                    new Matrix4f().setOrtho(0.0F, size, size, 0.0F, 1000.0F, 21000.0F),
                    VertexSorting.ORTHOGRAPHIC_Z);
            // 方块模型用的是带法线打光的 terrain shader，需要 GUI 的 3D 物品光照方向；
            // 不设置的话顶面和侧面亮度关系不对，导出的方块会像一张平贴图。
            Lighting.setupFor3DItems();

            // Fabulous 图形下半透明 RenderType 会把输出切到主渲染目标，临时进入全景模式留在离屏纹理里。
            mc.gameRenderer.setPanoramicMode(true);
            buffers = new OrderedBufferSource();
            PoseStack pose = new PoseStack();
            pose.pushPose();
            pose.translate(tx, ty, 0.0F);
            pose.scale(scale, -scale, scale);
            pose.mulPose(Axis.YP.rotationDegrees(yaw));
            pose.mulPose(Axis.XP.rotationDegrees(pitch));
            pose.translate(-0.5F, -0.5F, -0.5F);

            // 告示牌、箱子、床、旗帜这类方块的完整模型由方块实体渲染器负责；
            // renderSingleBlock 里的特殊模型渲染器会再画一遍，叠在一起就成了两个方块。
            if (!isSpecialFullBlock(state) && !berDrawsWholeModel(state, blockEntity, mc)
                    && state.getRenderShape() == RenderShape.MODEL) {
                renderBlockModel(state, pos, pose, buffers, mc);
            }
            renderBlockEntity(blockEntity, pose, buffers, mc);
            buffers.endBatch();
            // 部分模组渲染器（例如 GeckoLib 系）只用全局 level 缓冲，不理会传入的 MultiBufferSource；
            // 在离屏画布仍绑定时把全局缓冲冲进来，避免内容丢到主画面。
            try {
                mc.renderBuffers().bufferSource().endBatch();
            } catch (Throwable ignored) {
            }
            pose.popPose();

            buffer = MemoryUtil.memAlloc(size * size * 4);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glReadPixels(0, 0, size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buffer);

            BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            byte[] row = new byte[size * 4];
            boolean any = false;
            for (int y = 0; y < size; y++) {
                int srcRow = (size - 1 - y) * size * 4;
                buffer.position(srcRow);
                buffer.get(row);
                for (int x = 0; x < size; x++) {
                    int r = row[x * 4] & 0xFF;
                    int g = row[x * 4 + 1] & 0xFF;
                    int bl = row[x * 4 + 2] & 0xFF;
                    int a = row[x * 4 + 3] & 0xFF;
                    if (a > 0 && a < 255) {
                        // 离屏纹理里存的是预乘 alpha 的颜色，还原成直通 alpha，否则半透明方块会发黑。
                        r = Math.min(255, (r * 255 + a / 2) / a);
                        g = Math.min(255, (g * 255 + a / 2) / a);
                        bl = Math.min(255, (bl * 255 + a / 2) / a);
                    }
                    if (a > 8) {
                        any = true;
                    }
                    image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | bl);
                }
            }
            return any ? image : null;
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块离屏绘制异常: " + state, t);
            return null;
        } finally {
            if (buffers != null) {
                try {
                    buffers.discardBatch();
                } catch (Throwable ignored) {
                }
            }
            if (buffer != null) {
                MemoryUtil.memFree(buffer);
            }
            if (target != null) {
                target.unbindWrite();
                target.destroyBuffers();
            }
            Minecraft main = Minecraft.getInstance();
            main.gameRenderer.setPanoramicMode(wasPanoramic);
            main.getMainRenderTarget().bindWrite(true);
            RenderSystem.setProjectionMatrix(
                    new Matrix4f().setOrtho(0.0F,
                            main.getWindow().getGuiScaledWidth(),
                            main.getWindow().getGuiScaledHeight(),
                            0.0F, 1000.0F, 21000.0F),
                    VertexSorting.ORTHOGRAPHIC_Z);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    /**
     * 自己走一遍方块模型渲染，而不是无脑用 BlockRenderDispatcher#renderSingleBlock。
     * 后者取方块颜色时传的是 null 世界/坐标，水这类依赖生物群系水色的方块会退化成纯白；
     * 这里用现场坐标取色，炼药锅里的水才能保持蓝色。
     *
     * <p>没有染色的方块仍交给 renderSingleBlock：NeoForge 会按模型自己声明的
     * RenderType 集合分别绘制（例如 EvilCraft 储罐的透明外壳 + 内容物），
     * 自己用单一 RenderType 画会把透明层画成不透明白块。
     */
    private static void renderBlockModel(BlockState state, BlockPos pos, PoseStack pose,
                                         OrderedBufferSource buffers, Minecraft mc) {
        BlockRenderDispatcher dispatcher = mc.getBlockRenderer();
        int color = mc.getBlockColors().getColor(state, mc.level, pos, 0);
        if (color == -1) {
            dispatcher.renderSingleBlock(state, pose, buffers, LIGHT, OverlayTexture.NO_OVERLAY);
            return;
        }
        BakedModel model = dispatcher.getBlockModel(state);
        float r = (color >> 16 & 0xFF) / 255.0F;
        float g = (color >> 8 & 0xFF) / 255.0F;
        float b = (color & 0xFF) / 255.0F;
        RenderType type = ItemBlockRenderTypes.getRenderType(state, false);
        dispatcher.getModelRenderer().renderModel(pose.last(), buffers.getBuffer(type), state, model,
                r, g, b, LIGHT, OverlayTexture.NO_OVERLAY);
    }

    /** 方块模型和方块实体模型分开画：前者走 ModelBlockRenderer，后者走各自的渲染器。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void renderBlockEntity(BlockEntity blockEntity, PoseStack pose,
                                          MultiBufferSource buffers, Minecraft mc) {
        if (blockEntity == null) {
            return;
        }
        try {
            BlockEntityRenderer renderer = mc.getBlockEntityRenderDispatcher().getRenderer(blockEntity);
            if (renderer != null) {
                renderer.render(blockEntity, 0.0F, pose, buffers, LIGHT, OverlayTexture.NO_OVERLAY);
            }
        } catch (Throwable t) {
            // 单个模组方块实体渲染器出错时，至少保留方块本体
            ExporterLog.LOG.warn("方块实体渲染失败: {}", blockEntity.getType(), t);
        }
    }

    /** 按方块状态找到对应的方块实体类型并复制一份，再把现场 NBT 灌进去。 */
    public static BlockEntity createBlockEntity(BlockState state, CompoundTag tag) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return null;
        }
        BlockEntityType<?> type = null;
        for (BlockEntityType<?> candidate : BuiltInRegistries.BLOCK_ENTITY_TYPE) {
            if (candidate.isValid(state)) {
                type = candidate;
                break;
            }
        }
        if (type == null) {
            return null;
        }
        return prepareBlockEntity(type.create(BlockPos.ZERO, state), tag);
    }

    /** 只初始化新建的预览实例，不能改写世界中的方块实体。 */
    static BlockEntity prepareBlockEntity(BlockEntity created, CompoundTag tag) {
        Minecraft mc = Minecraft.getInstance();
        if (created == null || mc == null || mc.level == null) return null;
        created.setLevel(mc.level);
        if (tag != null && !tag.isEmpty()) {
            try {
                created.loadWithComponents(tag.copy(), mc.level.registryAccess());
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

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 这些方块的完整模型由方块实体渲染器绘制，方块模型只应作为空占位。 */
    private static boolean isSpecialFullBlock(BlockState state) {
        return state.getBlock() instanceof SignBlock
                || state.getBlock() instanceof CeilingHangingSignBlock
                || state.getBlock() instanceof WallHangingSignBlock
                || state.getBlock() instanceof AbstractBannerBlock
                || state.getBlock() instanceof BedBlock
                || state.getBlock() instanceof BellBlock
                || state.getBlock() instanceof AbstractChestBlock<?>
                || state.getBlock() instanceof ShulkerBoxBlock
                || state.getBlock() instanceof ConduitBlock
                || state.getBlock() instanceof DecoratedPotBlock
                || state.getBlock() instanceof AbstractSkullBlock;
    }

    /**
     * 模组方块如果模型为空、又有方块实体渲染器，说明模型只是占位，
     * 真正的外观由实体渲染器画。此时再走 renderSingleBlock 的特殊模型路径会画重。
     */
    private static boolean berDrawsWholeModel(BlockState state, BlockEntity blockEntity, Minecraft mc) {
        if (blockEntity == null) {
            return false;
        }
        if (mc.getBlockEntityRenderDispatcher().getRenderer(blockEntity) == null) {
            return false;
        }
        BakedModel model = mc.getBlockRenderer().getBlockModel(state);
        RandomSource random = RandomSource.create(42L);
        if (hasQuads(model.getQuads(state, null, random))) {
            return false;
        }
        for (Direction direction : Direction.values()) {
            if (hasQuads(model.getQuads(state, direction, random))) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasQuads(List<BakedQuad> quads) {
        return quads != null && !quads.isEmpty();
    }

    /**
     * 告示牌、箱子、楼梯这类带朝向的方块，默认把正面转向镜头。
     * 否则打开界面时可能正对着背面，告示牌的文字会反着、支撑木棍挡在板子前面。
     */
    private static float frontYaw(BlockState state) {
        Direction facing = null;
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        } else if (state.hasProperty(BlockStateProperties.FACING)) {
            Direction value = state.getValue(BlockStateProperties.FACING);
            if (value.getAxis().isHorizontal()) {
                facing = value;
            }
        }
        if (facing == null) {
            return 0.0F;
        }
        return switch (facing) {
            case SOUTH -> 0.0F;
            case WEST -> 90.0F;
            case NORTH -> 180.0F;
            case EAST -> 270.0F;
            default -> 0.0F;
        };
    }
}
