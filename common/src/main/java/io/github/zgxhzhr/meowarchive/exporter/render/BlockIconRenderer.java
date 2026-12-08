package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.BlockModelResolver;
import net.minecraft.client.renderer.block.model.BlockDisplayContext;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.function.Consumer;

/**
 * 单方块图标：按方块状态渲染模型，并按方块实体 NBT 补上方块实体渲染器（箱子、告示牌、旗帜等）。
 *
 * <p>26.x 的渲染管线改成「提交节点 + FeatureRenderDispatcher」，所以这里和
 * {@link EntityIconRenderer} 一样走 {@link IconCapture#renderAsync} 的异步回调。
 * 先用更大的画布试渲染一次量出实际像素范围，再换算到目标尺寸，保证高矮不一的模型都能完整居中。
 */
public final class BlockIconRenderer {
    private static final int LIGHT = 0xF000F0;
    private static final float FILL = 0.82F;

    /** 延迟创建，避免类初始化时 Minecraft 实例还没准备好。 */
    private static BlockModelResolver modelResolver;

    private BlockIconRenderer() {
    }

    private static BlockModelResolver resolver(Minecraft mc) {
        if (modelResolver == null) {
            modelResolver = new BlockModelResolver(mc.getModelManager());
        }
        return modelResolver;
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
        try {
            float pitch = clamp(options.pitch, -90.0F, 90.0F);
            float yaw = options.yaw;
            BlockEntity blockEntity = createBlockEntity(state, blockEntityTag);

            // 探测：用更大的画布量出模型实际占据的像素范围，避免门、告示牌这类高模型被裁切。
            int probeSize = Math.max(size * 2, 256);
            float probeScale = probeSize * 0.45F;
            drawAsync(state, pos, blockEntity, probeSize, probeSize / 2.0F, probeSize / 2.0F,
                    probeScale, yaw, pitch, probe -> {
                        int[] box = probe == null ? null : ImageUtil.bounds(probe);
                        if (box == null) {
                            done.accept(null);
                            return;
                        }
                        float contentW = box[2] - box[0] + 1;
                        float contentH = box[3] - box[1] + 1;
                        float zoom = clamp(options.zoom, 0.2F, 4.0F);
                        float ratio = Math.min(size * FILL / contentW, size * FILL / contentH);
                        float scale = probeScale * ratio * zoom;
                        float tx = size / 2.0F
                                - ((box[0] + box[2] + 1) / 2.0F - probeSize / 2.0F) * ratio * zoom
                                + options.offsetX * size;
                        float ty = size / 2.0F
                                - ((box[1] + box[3] + 1) / 2.0F - probeSize / 2.0F) * ratio * zoom
                                - options.offsetY * size;

                        drawAsync(state, pos, blockEntity, size, tx, ty, scale, yaw, pitch,
                                image -> done.accept(image == null ? null : finish(image, options)));
                    });
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块渲染异常: " + state, t);
            done.accept(null);
        }
    }

    private static void drawAsync(BlockState state, BlockPos pos, BlockEntity blockEntity,
                                  int size, float tx, float ty, float scale, float yaw,
                                  float pitch, Consumer<BufferedImage> done) {
        Minecraft mc = Minecraft.getInstance();
        IconCapture.renderAsync(size, scale, true, false, tx, ty,
                (pose, collector) -> {
                    // 模型占 [0,1]³，先转到画布中心，再绕自身中心旋转
                    pose.mulPose(new Matrix4f().rotationY((float) Math.toRadians(yaw)));
                    pose.mulPose(new Matrix4f().rotationX((float) Math.toRadians(pitch)));
                    pose.translate(-0.5F, -0.5F, -0.5F);
                    if (state.getRenderShape() == RenderShape.MODEL) {
                        submitBlockModel(state, pos, pose, collector, mc);
                    }
                    submitBlockEntity(blockEntity, pose, collector, mc);
                }, done);
    }

    /**
     * 用 26.x 的方块模型渲染状态绘制方块本体。
     *
     * <p>取色必须用现场坐标：解析器默认会给出一份世界无关的 tints（水会退化成纯白），
     * 这里按 {@link net.minecraft.client.color.block.BlockColors} 的着色源重新用
     * {@link BlockTintSource#colorInWorld} 取一次，炼药锅里的水才能保持蓝色。
     */
    private static void submitBlockModel(BlockState state, BlockPos pos, PoseStack pose,
                                         SubmitNodeCollector collector, Minecraft mc) {
        BlockModelRenderState renderState = new BlockModelRenderState();
        resolver(mc).update(renderState, state, BlockDisplayContext.create());
        applyWorldTints(renderState, state, pos, mc);
        renderState.submit(pose, collector, LIGHT, OverlayTexture.NO_OVERLAY, 0);
    }

    /** 用现场坐标/世界重新计算全部染色层，覆盖解析器默认的世界无关取色。 */
    private static void applyWorldTints(BlockModelRenderState renderState, BlockState state,
                                        BlockPos pos, Minecraft mc) {
        List<BlockTintSource> sources = mc.getBlockColors().getTintSources(state);
        if (sources.isEmpty()) {
            return;
        }
        var tints = renderState.tintLayers();
        tints.clear();
        BlockAndTintGetter getter = mc.level;
        for (BlockTintSource source : sources) {
            tints.add(source.colorInWorld(state, getter, pos));
        }
    }

    /** 方块模型和方块实体模型分开提交：前者走 BlockModelRenderState，后者走各自的渲染器。 */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void submitBlockEntity(BlockEntity blockEntity, PoseStack pose,
                                          SubmitNodeCollector collector, Minecraft mc) {
        if (blockEntity == null) {
            return;
        }
        try {
            BlockEntityRenderDispatcher dispatcher = mc.getBlockEntityRenderDispatcher();
            // shouldRender 需要相机位置，离屏渲染固定按原点附近的相机计算
            dispatcher.prepare(Vec3.ZERO);
            BlockEntityRenderer renderer = dispatcher.getRenderer(blockEntity);
            if (renderer == null) {
                return;
            }
            BlockEntityRenderState renderState = (BlockEntityRenderState) dispatcher.tryExtractRenderState(
                    blockEntity, 0.0F, null, renderer.shouldRenderOffScreen());
            if (renderState == null) {
                return;
            }
            renderState.lightCoords = LIGHT;
            dispatcher.submit(renderState, pose, collector, camera());
        } catch (Throwable t) {
            // 单个模组方块实体渲染器出错时，至少保留方块本体
            ExporterLog.LOG.warn("方块实体渲染失败: {}", blockEntity.getType(), t);
        }
    }

    private static CameraRenderState camera() {
        CameraRenderState camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        camera.initialized = true;
        return camera;
    }

    /** 按方块状态找到对应的方块实体类型并复制一份，再把现场 NBT 灌进去。 */
    private static BlockEntity createBlockEntity(BlockState state, CompoundTag tag) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        try {
            if (tag != null && !tag.isEmpty()) {
                BlockEntity loaded = BlockEntity.loadStatic(BlockPos.ZERO, state, tag.copy(),
                        mc.level.registryAccess());
                if (loaded != null) {
                    loaded.setLevel(mc.level);
                    return loaded;
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("方块实体 NBT 读取失败: {}", tag, t);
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
        if (created != null) {
            created.setLevel(mc.level);
        }
        return created;
    }

    /** 背景和亮度在 Java2D 侧合成，避免在离屏渲染里再铺一层全屏面片。 */
    private static BufferedImage finish(BufferedImage image, BlockRenderOptions options) {
        float brightness = clamp(options.brightness, 0.1F, 2.0F);
        if (brightness != 1.0F) {
            image = applyBrightness(image, brightness);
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

    private static BufferedImage applyBrightness(BufferedImage image, float brightness) {
        BufferedImage out = new BufferedImage(image.getWidth(), image.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                int a = (argb >>> 24) & 0xFF;
                if (a == 0) {
                    continue;
                }
                int r = Math.min(255, Math.round(((argb >> 16) & 0xFF) * brightness));
                int g = Math.min(255, Math.round(((argb >> 8) & 0xFF) * brightness));
                int b = Math.min(255, Math.round((argb & 0xFF) * brightness));
                out.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return out;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
