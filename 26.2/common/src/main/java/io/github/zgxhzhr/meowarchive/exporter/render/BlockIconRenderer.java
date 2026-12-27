package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.BlockModelResolver;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.model.BlockDisplayContext;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.ProblemReporter;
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
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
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
        // 告示牌等方块在部分版本是 RenderShape.INVISIBLE，模型完全交给方块实体渲染器，
        // 不能在这里直接判空，否则会在 createBlockEntity 之前就返回。
        try {
            float pitch = clamp(options.pitch, -90.0F, 90.0F);
            float yaw = options.yaw + frontYaw(state);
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

    /**
     * 六个正投影面之一：固定比例把方块铺满画布，供结构预览把六张图贴回同一个立方体。
     *
     * <p>与 {@link #renderAsync} 的差别是不做探测缩放：方块边界必须正好压在画布边界上，
     * 否则六个面贴回去会露缝。朝向也不额外加 {@code frontYaw}，要的就是世界坐标轴对齐。
     */
    public static void renderCubeFaceAsync(BlockState state, BlockPos pos, CompoundTag blockEntityTag,
                                           int size, Direction face, Consumer<BufferedImage> done) {
        if (state == null || face == null || size <= 0) {
            done.accept(null);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            done.accept(null);
            return;
        }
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
            BlockEntity blockEntity = createBlockEntity(state, blockEntityTag);
            drawAsync(state, pos, blockEntity, size, size / 2.0F, size / 2.0F, size, yaw, pitch, done);
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块面渲染异常: " + state, t);
            done.accept(null);
        }
    }

    /**
     * 立体饼图的单面（用于头像、旗帜这类不规则模型）：取景框是「方块 + 上方一格」，
     * 因为旗帜的布料本身就是两格高，按一格取景会被裁成半截。
     *
     * <p>水平方向同样放宽到两格：方块占画面正中一半，方便反推坐标。
     */
    public static void renderBillboardFaceAsync(BlockState state, BlockPos pos,
                                                CompoundTag blockEntityTag, int size, Direction face,
                                                Consumer<BufferedImage> done) {
        if (state == null || face == null || size <= 0) {
            done.accept(null);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            done.accept(null);
            return;
        }
        float yaw = switch (face) {
            case SOUTH -> 0.0F;
            case WEST -> 90.0F;
            case EAST -> -90.0F;
            case NORTH -> 180.0F;
            default -> 0.0F;
        };
        try {
            BlockEntity blockEntity = createBlockEntity(state, blockEntityTag);
            drawAsync(state, pos, blockEntity, size, size / 2.0F, size * 0.75F, size / 2.0F,
                    yaw, 0.0F, done);
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块面渲染异常: " + state, t);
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
                    // 告示牌、箱子、床、旗帜这类方块的完整模型由方块实体渲染器负责；
                    // BlockModelRenderState 里的特殊模型渲染器会再画一遍，叠在一起就成了两个方块。
                    if (!berDrawsWholeModel(state, blockEntity, mc)
                            && state.getRenderShape() == RenderShape.MODEL) {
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
    static BlockEntity createBlockEntity(BlockState state, CompoundTag tag) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return null;
        }
        try {
            if (tag != null && !tag.isEmpty()) {
                BlockEntity loaded = BlockEntity.loadStatic(BlockPos.ZERO, state, tag.copy(),
                        mc.level.registryAccess());
                if (loaded != null) {
                    return prepareBlockEntity(loaded, null);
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
        return prepareBlockEntity(type.create(BlockPos.ZERO, state), tag);
    }

    /** 只初始化新建的预览实例，不能改写世界中的方块实体。 */
    static BlockEntity prepareBlockEntity(BlockEntity created, CompoundTag tag) {
        Minecraft mc = Minecraft.getInstance();
        if (created == null || mc == null || mc.level == null) return null;
        created.setLevel(mc.level);
        if (tag != null && !tag.isEmpty()) {
            try {
                created.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING,
                        mc.level.registryAccess(), tag.copy()));
            } catch (Throwable t) {
                ExporterLog.LOG.warn("方块实体 NBT 读取失败: {}", tag, t);
            }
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
     * 真正的外观由实体渲染器画。此时再提交 BlockModelRenderState 会画重。
     *
     * <p>26.x 的特殊模型由 BlockModelRenderState 提交，床、告示牌这类方块在部分版本
     * 已经没有方块实体渲染器，因此这里的特殊方块判断必须和渲染器存在与否绑定。
     */
    private static boolean berDrawsWholeModel(BlockState state, BlockEntity blockEntity, Minecraft mc) {
        if (blockEntity == null) {
            return false;
        }
        if (mc.getBlockEntityRenderDispatcher().getRenderer(blockEntity) == null) {
            return false;
        }
        if (isSpecialFullBlock(state)) {
            return true;
        }
        BlockStateModel model = mc.getModelManager().getBlockStateModelSet().get(state);
        List<BlockStateModelPart> parts = new ArrayList<>();
        model.collectParts(RandomSource.create(42L), parts);
        for (BlockStateModelPart part : parts) {
            if (hasQuads(part.getQuads(null))) {
                return false;
            }
            for (Direction direction : Direction.values()) {
                if (hasQuads(part.getQuads(direction))) {
                    return false;
                }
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
