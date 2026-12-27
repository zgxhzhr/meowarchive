package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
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
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.Vec3;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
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
        // 告示牌等方块在部分版本是 RenderShape.INVISIBLE，模型完全交给方块实体渲染器，
        // 不能在这里直接判空，否则会在 createBlockEntity 之前就返回。
        BlockEntity blockEntity = createBlockEntity(state, blockEntityTag);
        try {
            float pitch = clamp(options.pitch, -90.0F, 90.0F);
            float yaw = options.yaw + frontYaw(state);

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
        } catch (OutOfMemoryError oom) {
            throw oom;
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

                        // 告示牌、箱子、床、旗帜这类方块的完整模型由方块实体渲染器负责；
                        // submitBlock 里的特殊模型渲染器会再画一遍，叠在一起就成了两个方块。
                        if (!isSpecialFullBlock(state) && !berDrawsWholeModel(state, blockEntity, mc)
                                && state.getRenderShape() == RenderShape.MODEL) {
                            renderBlockModel(state, pos, pose, collector, mc);
                        }
                        submitBlockEntity(blockEntity, pose, collector, mc);
                    }, done);
        } catch (OutOfMemoryError oom) {
            throw oom;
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

    /**
     * 六个正投影面之一：固定比例把方块铺满画布，供结构预览把六张图贴回同一个立方体。
     *
     * <p>与 {@link #renderAsync} 的差别是不做探测缩放：方块边界必须正好压在画布边界上，
     * 否则六个面贴回去会露缝。朝向也不额外加 {@code frontYaw}，要的就是世界坐标轴对齐。
     */
    public static void renderCubeFaceAsync(BlockState state, BlockPos pos, CompoundTag blockEntityTag,
                                           int size, Direction face, Consumer<BufferedImage> done) {
        if (state == null || face == null || size <= 0 || Minecraft.getInstance().level == null) {
            done.accept(null);
            return;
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
            draw(state, pos, blockEntity, size, size / 2.0F, size / 2.0F, size, yaw, pitch, done);
        } catch (OutOfMemoryError oom) {
            throw oom;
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
        if (state == null || face == null || size <= 0 || Minecraft.getInstance().level == null) {
            done.accept(null);
            return;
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
            draw(state, pos, blockEntity, size, size / 2.0F, size * 0.75F, size / 2.0F,
                    yaw, 0.0F, done);
        } catch (OutOfMemoryError oom) {
            throw oom;
        } catch (Throwable t) {
            ExporterLog.LOG.error("方块面渲染异常: " + state, t);
            done.accept(null);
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
     * 真正的外观由实体渲染器画。此时再走 submitBlock 的特殊模型路径会画重。
     */
    private static boolean berDrawsWholeModel(BlockState state, BlockEntity blockEntity, Minecraft mc) {
        if (blockEntity == null) {
            return false;
        }
        if (mc.getBlockEntityRenderDispatcher().getRenderer(blockEntity) == null) {
            return false;
        }
        BlockStateModel model = mc.getBlockRenderer().getBlockModel(state);
        for (BlockModelPart part : model.collectParts(RandomSource.create(42L))) {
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
