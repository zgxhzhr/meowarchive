package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Quaternion;
import com.mojang.math.Vector3f;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.lwjgl.opengl.GL11;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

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
        BlockEntity blockEntity = createBlockEntity(state, pos, blockEntityTag);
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
            // 读像素时做过上下翻转，这里用 y 向上的建模坐标换算内容中心；
            // 正 offsetY 表示向上，与预览界面拖动方向一致。
            float tx = size / 2.0F
                    - ((box[0] + box[2] + 1) / 2.0F - probeSize / 2.0F) * ratio * zoom
                    + options.offsetX * size;
            float ty = size / 2.0F
                    + ((box[1] + box[3] + 1) / 2.0F - probeSize / 2.0F) * ratio * zoom
                    + options.offsetY * size;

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
        BlockEntity blockEntity = createBlockEntity(state, pos, blockEntityTag);
        float yaw = 0.0F;
        float pitch = 0.0F;
        switch (face) {
            case UP:
                pitch = 90.0F;
                break;
            case DOWN:
                pitch = -90.0F;
                break;
            case SOUTH:
                yaw = 0.0F;
                break;
            case WEST:
                yaw = 90.0F;
                break;
            case EAST:
                yaw = -90.0F;
                break;
            case NORTH:
                yaw = 180.0F;
                break;
            default:
                break;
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
        BlockEntity blockEntity = createBlockEntity(state, pos, blockEntityTag);
        float yaw;
        switch (face) {
            case SOUTH:
                yaw = 0.0F;
                break;
            case WEST:
                yaw = 90.0F;
                break;
            case EAST:
                yaw = -90.0F;
                break;
            case NORTH:
                yaw = 180.0F;
                break;
            default:
                yaw = 0.0F;
                break;
        }
        try {
            // 1.16.5 的 draw 里 ty 是 y 向上的坐标（等价于 1.17+ 的 size - ty）
            return draw(state, pos, blockEntity, size, size / 2.0F, size * 0.25F, size / 2.0F,
                    yaw, 0.0F, 1.0F);
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块面渲染异常: " + state, t);
            return null;
        }
    }

    /** 供其它渲染器按方块状态创建独立的方块实体（位置固定在原点，NBT 可选）。 */
    public static BlockEntity createBlockEntity(BlockState state, CompoundTag tag) {
        return createBlockEntity(state, BlockPos.ZERO, tag);
    }

    private static BufferedImage draw(BlockState state, BlockPos pos, BlockEntity blockEntity,
                                      int size, float tx, float ty, float scale, float yaw,
                                      float pitch, float brightness) {
        Minecraft mc = Minecraft.getInstance();
        OffscreenTarget target = null;
        OrderedBufferSource buffers = null;
        Boolean wasPanoramic = null;
        GraphicsStatus wasGraphics = null;
        boolean pushedModelView = false;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.enableAlphaTest();
            RenderSystem.enableDepthTest();
            RenderSystem.enableRescaleNormal();
            float b = clamp(brightness, 0.1F, 2.0F);
            RenderSystem.color4f(b, b, b, 1.0F);
            // 方块模型按 y 向上建模，这里同样用 y 向上的投影，读取像素时再做上下翻转。
            ItemIconRenderer.setProjection(size, false);
            // 部分自定义渲染器会改动全局 modelview 且未完全还原，
            // 这里用固定管线的栈把本次绘制包起来，结束时恢复，避免污染后续绘制。
            RenderSystem.matrixMode(GL11.GL_MODELVIEW);
            RenderSystem.pushMatrix();
            pushedModelView = true;

            // 独立缓冲区：不碰 HUD 共享 bufferSource，避免其它模组未提交的界面混进图标；
            // 先画不透明层，再逆序画半透明层，玻璃外壳才不会把内容物按深度剔除。
            wasPanoramic = ItemIconRenderer.setPanoramic(true);
            wasGraphics = ItemIconRenderer.lowerFabulous();
            buffers = new OrderedBufferSource();
            // 方块模型用的是带法线打光的 terrain 顶点格式，需要 GUI 的三维物品光照方向；
            // 不设置的话顶面和侧面亮度关系不对，导出的方块会像一张平贴图。
            Lighting.setupFor3DItems();

            PoseStack pose = new PoseStack();
            pose.pushPose();
            pose.translate(tx, ty, 0.0F);
            pose.scale(scale, scale, scale);
            pose.mulPose(new Quaternion(new Vector3f(0.0F, 1.0F, 0.0F), yaw, true));
            pose.mulPose(new Quaternion(new Vector3f(1.0F, 0.0F, 0.0F), pitch, true));
            pose.translate(-0.5F, -0.5F, -0.5F);

            if (state.getRenderShape() == RenderShape.MODEL) {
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

            return target.read();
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
            if (target != null) {
                target.close();
            }
            if (wasPanoramic != null) {
                ItemIconRenderer.setPanoramic(wasPanoramic);
            }
            if (wasGraphics != null) {
                ItemIconRenderer.restoreGraphics(wasGraphics);
            }
            RenderSystem.matrixMode(GL11.GL_MODELVIEW);
            if (pushedModelView) {
                RenderSystem.popMatrix();
            }
            RenderSystem.disableRescaleNormal();
            RenderSystem.disableAlphaTest();
            Minecraft main = Minecraft.getInstance();
            main.getMainRenderTarget().bindWrite(true);
            ItemIconRenderer.restoreProjection(main);
            // 还原 GUI 阶段的物品打光，避免影响后续 HUD / 界面绘制
            Lighting.setupFor3DItems();
            RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    /**
     * 有染色的方块自己取现场颜色绘制，其余交给 {@link BlockRenderDispatcher#renderSingleBlock}。
     *
     * <p>1.16.5 的 renderSingleBlock 取色时传的是 null 世界/坐标，水这类依赖生物群系水色的方块
     * 会退化成纯白；这里改用现场坐标调用 BlockColors，炼药锅里的水才能保持蓝色。
     * 没有染色的方块仍交给 renderSingleBlock，让模型按自己声明的 RenderType 绘制，
     * 透明层不会挤进 solid 里变成不透明白块。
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
            BlockEntityRenderer renderer =
                    BlockEntityRenderDispatcher.instance.getRenderer(blockEntity);
            if (renderer != null) {
                renderer.render(blockEntity, 0.0F, pose, buffers, LIGHT, OverlayTexture.NO_OVERLAY);
            }
        } catch (Throwable t) {
            // 单个模组方块实体渲染器出错时，至少保留方块本体
            ExporterLog.LOG.warn("方块实体渲染失败: {}", blockEntity.getType(), t);
        }
    }

    /** 按方块状态找到对应的方块实体类型并复制一份，再把现场 NBT 灌进去。 */
    private static BlockEntity createBlockEntity(BlockState state, BlockPos pos, CompoundTag tag) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return null;
        }
        BlockEntityType<?> type = null;
        for (BlockEntityType<?> candidate : Registry.BLOCK_ENTITY_TYPE) {
            if (candidate.isValid(state.getBlock())) {
                type = candidate;
                break;
            }
        }
        if (type == null) {
            return null;
        }
        return prepareBlockEntity(type.create(), pos, state, tag);
    }

    static BlockEntity prepareBlockEntity(BlockEntity created, BlockState state, CompoundTag tag) {
        return prepareBlockEntity(created, BlockPos.ZERO, state, tag);
    }

    /** 只初始化新建的预览实例，不能改写世界中的方块实体。 */
    static BlockEntity prepareBlockEntity(BlockEntity created, BlockPos pos, BlockState state, CompoundTag tag) {
        Minecraft mc = Minecraft.getInstance();
        if (created == null || mc == null || mc.level == null) {
            return null;
        }
        created.setLevelAndPosition(mc.level, pos);
        if (tag != null && !tag.isEmpty()) {
            try {
                created.load(state, tag.copy());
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

    /** 告示牌、箱子、楼梯这类带朝向的方块，默认把正面转向镜头，避免预览正对背面。 */
    @SuppressWarnings("unchecked")
    private static float frontYaw(BlockState state) {
        for (Property<?> property : state.getProperties()) {
            if (!"facing".equals(property.getName())) {
                continue;
            }
            if (property.getValueClass() != Direction.class) {
                continue;
            }
            Direction facing = (Direction) state.getValue((Property<Direction>) property);
            if (!facing.getAxis().isHorizontal()) {
                continue;
            }
            if (facing == Direction.SOUTH) return 0.0F;
            if (facing == Direction.WEST) return 90.0F;
            if (facing == Direction.NORTH) return 180.0F;
            if (facing == Direction.EAST) return 270.0F;
        }
        return 0.0F;
    }
}
