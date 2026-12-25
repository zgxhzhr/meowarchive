package io.github.zgxhzhr.meowarchive.exporter.render;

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
 * 顶点无法在 Java 层截获。这里保留与高版本一致的 {@link Quad} 约定，录制一律返回空表，
 * 由调用方退回原来的六面离屏渲染（{@link BlockIconRenderer#renderCubeFace}）与方块本体模型。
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

    /**
     * 录制实体的真实模型几何。1.14.4 的 {@code EntityRenderer#render} 直接把顶点交给固定管线，
     * 没有可替换的顶点缓冲，无法在 Java 层截获，因此恒返回空表；结构与选区预览里
     * 实体模型贴片会按失败计数跳过（保留实体元数据输出）。
     *
     * @param entity 要录制的实体，可为 null
     * @return 恒为空表
     */
    public static List<Quad> captureEntity(net.minecraft.world.entity.Entity entity) {
        return new ArrayList<>();
    }
}
