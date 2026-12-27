package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * 把方块实体渲染器真正画出来的几何录下来，供结构预览当普通面片显示。
 *
 * <p>1.14.4 的 {@code BlockEntityRenderer#render(BlockEntity, double, double, double, float, int)}
 * 直接往固定管线里画，没有 PoseStack / MultiBufferSource / VertexConsumer 这类可替换的顶点输入，
 * 顶点无法在 Java 层截获。这里保留与高版本一致的 {@link Quad} 约定，方块实体录制返回空表，
 * 由调用方退回原来的六面离屏渲染（{@link BlockIconRenderer#renderCubeFace}）与方块本体模型。
 * 生物则可以直接读取渲染器提供的模型部件。
 */
public final class BlockEntityModelCapture {
    /** 录制出来的一条四边形（顶点顺序为逆时针，颜色已乘上方向明暗）。 */
    public static final class Quad {
        public final float[] xyz = new float[12];
        public final float[] uv = new float[8];
        public float r = 1.0F;
        public float g = 1.0F;
        public float b = 1.0F;
        public ResourceLocation texture;
    }

    private BlockEntityModelCapture() {
    }

    /**
     * @param state 方块状态，决定方块实体类型与渲染器
     * @param tag   代表这一状态的方块实体 NBT，可为 null
     * @return 录到的四边形；1.14.4 无法录制顶点，恒为空表
     */
    public static List<Quad> capture(BlockState state, CompoundTag tag) {
        return new ArrayList<>();
    }

    /**
     * 录制世界里真实存在的方块实体。1.14.4 无法录制顶点，恒为空表。
     *
     * @param blockEntity 客户端世界里的方块实体，可为 null
     * @return 恒为空表
     */
    public static List<Quad> capture(BlockEntity blockEntity) {
        return new ArrayList<>();
    }

    /** 直接读取渲染器使用的模型。没有可用模型时交给调用方渲染贴片。 */
    public static List<Quad> captureEntity(net.minecraft.world.entity.Entity entity) {
        try {
            return LegacyEntityModels.capture(entity);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("无法读取实体模型 {}，尝试贴片", entity.getType(), ex);
            return java.util.Collections.emptyList();
        }
    }
}
