package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.Vec3;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;

/**
 * 单方块图标：按方块状态渲染模型，并按方块实体 NBT 补上方块实体渲染器（箱子、告示牌、旗帜等）。
 *
 * <p>1.21.10 的离屏渲染走「提交节点 + FeatureRenderDispatcher」，
 * 因此这里用 {@link IconCapture} 收集方块模型/方块实体的提交节点，再异步回读。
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
    public static void renderAsync(BlockState state, BlockPos pos, CompoundTag blockEntityTag,
                                   int size, BlockRenderOptions options, Consumer<BufferedImage> done) {
        if (state == null || options == null || size <= 0) {
            done.accept(null);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            done.accept(null);
            return;
        }
        if (state.getRenderShape() == RenderShape.INVISIBLE) {
            done.accept(null);
            return;
        }
        BlockEntity blockEntity = createBlockEntity(state, blockEntityTag);
        try {
            float pitch = clamp(options.pitch, -90.0F, 90.0F);
            float yaw = options.yaw;

            // 探测：用更大的画布量出模型实际占据的像素范围，避免门、告示牌这类高模型被裁切。
            int probeSize = Math.max(size * 2, 256);
            float probeScale = probeSize * 0.45F;
            draw(state, pos, blockEntity, probeSize,
                    probeSize / 2.0F, probeSize / 2.0F, probeScale, yaw, pitch, probe -> {
                        int[] box = probe == null ? null : ImageUtil.bounds(probe);
                        if (box == null) {
                            done.accept(null);
                            return;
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
                        draw(state, pos, blockEntity, size, tx, ty, scale, yaw, pitch, image -> {
                            if (image == null) {
                                done.accept(null);
                            } else {
                                done.accept(finish(image, options));
                            }
                        });
                    });
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块渲染异常: " + state, t);
            done.accept(null);
        }
    }

    private static void draw(BlockState state, BlockPos pos, BlockEntity blockEntity,
                             int size, float tx, float ty, float scale, float yaw,
                             float pitch, Consumer<BufferedImage> done) {
        Minecraft mc = Minecraft.getInstance();
        try {
            // 方块模型用的是带法线打光的 terrain shader，需要 3D 物品光照方向；
            // 不设置的话顶面和侧面亮度关系不对，导出的方块会像一张平贴图。
            mc.gameRenderer.getLighting().setupFor(Lighting.Entry.ITEMS_3D);
            IconCapture.renderAsync(size, scale, true, false, tx, ty,
                    (pose, collector) -> {
                        pose.mulPose(Axis.YP.rotationDegrees(yaw));
                        pose.mulPose(Axis.XP.rotationDegrees(pitch));
                        pose.translate(-0.5F, -0.5F, -0.5F);

                        if (state.getRenderShape() == RenderShape.MODEL) {
                            renderBlockModel(state, pos, pose, collector, mc);
                        }
                        submitBlockEntity(blockEntity, pose, collector, mc);
                    }, done);
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块离屏绘制异常: " + state, t);
            done.accept(null);
        }
    }

    /**
     * 自己走一遍方块模型渲染，而不是无脑用 BlockRenderDispatcher#renderSingleBlock。
     * 后者取方块颜色时传的是 null 世界/坐标，水这类依赖生物群系水色的方块会退化成纯白；
     * 这里用现场坐标取色，炼药锅里的水才能保持蓝色。
     *
     * <p>没有染色的方块仍交给 submitBlock（内部走 renderSingleBlock）：
     * 加载器会按模型自己声明的 RenderType 集合分别绘制（例如 EvilCraft 储罐的透明外壳 + 内容物），
     * 自己用单一 RenderType 画会把透明层画成不透明白块。
     */
    private static void renderBlockModel(BlockState state, BlockPos pos, PoseStack pose,
                                         SubmitNodeCollector collector, Minecraft mc) {
        BlockRenderDispatcher dispatcher = mc.getBlockRenderer();
        int color = mc.getBlockColors().getColor(state, mc.level, pos, 0);
        if (color == -1) {
            collector.submitBlock(pose, state, LIGHT, OverlayTexture.NO_OVERLAY, 0);
            return;
        }
        BlockStateModel model = dispatcher.getBlockModel(state);
        float r = (color >> 16 & 0xFF) / 255.0F;
        float g = (color >> 8 & 0xFF) / 255.0F;
        float b = (color & 0xFF) / 255.0F;
        collector.submitBlockModel(pose, ItemBlockRenderTypes.getRenderType(state), model,
                r, g, b, LIGHT, OverlayTexture.NO_OVERLAY, 0);
    }

    /**
     * 方块实体渲染器在 1.21.10 改成了「先抽状态、再提交」。
     * 这里直接调用当期渲染器，绕过 BlockEntityRenderDispatcher 对相机位置的依赖。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void submitBlockEntity(BlockEntity blockEntity, PoseStack pose,
                                          SubmitNodeCollector collector, Minecraft mc) {
        if (blockEntity == null) {
            return;
        }
        try {
            BlockEntityRenderer renderer = mc.getBlockEntityRenderDispatcher().getRenderer(blockEntity);
            if (renderer != null) {
                BlockEntityRenderState state = renderer.createRenderState();
                renderer.extractRenderState(blockEntity, state, 0.0F, Vec3.ZERO, null);
                state.lightCoords = LIGHT;
                renderer.submit(state, pose, collector, new CameraRenderState());
            }
        } catch (Throwable t) {
            // 单个模组方块实体渲染器出错时，至少保留方块本体
            ExporterLog.LOG.warn("方块实体渲染失败: {}", blockEntity.getType(), t);
        }
    }

    /** 按方块状态找到对应的方块实体类型并复制一份，再把现场 NBT 灌进去。 */
    private static BlockEntity createBlockEntity(BlockState state, CompoundTag tag) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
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
        BlockEntity created = type.create(BlockPos.ZERO, state);
        if (created == null) {
            return null;
        }
        created.setLevel(mc.level);
        if (tag != null && !tag.isEmpty()) {
            try {
                // 1.21.6 起方块实体也改成 ValueInput/ValueOutput 读写
                ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING,
                        mc.level.registryAccess(), tag.copy());
                created.loadWithComponents(input);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("方块实体 NBT 读取失败: {}", tag, t);
            }
        }
        return created;
    }

    /** 亮度在 Java2D 侧统一乘，背景在 Java2D 侧合成，避免在离屏渲染里再铺一层全屏面片。 */
    private static BufferedImage finish(BufferedImage image, BlockRenderOptions options) {
        float brightness = clamp(options.brightness, 0.1F, 2.0F);
        if (brightness != 1.0F) {
            brighten(image, brightness);
        }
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

    private static void brighten(BufferedImage image, float brightness) {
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

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
