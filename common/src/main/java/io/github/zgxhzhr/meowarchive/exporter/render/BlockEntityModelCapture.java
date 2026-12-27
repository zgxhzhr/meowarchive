package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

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
     * 多格方块修复的分支判断。1.14.4 无法截获固定管线顶点，但 Forge 的方块状态钩子
     * 可以按状态判断这一格是否会创建实体：
     *
     * <p>返回 {@link Optional#empty()} 仅表示方块在当前状态明确不创建实体，
     * 调用方应保留普通烘焙几何、不再补六面投影或粒子立方体；返回存在的空列表
     * 表示无法判断或实体存在但未录到面片，仍允许后续回退。
     *
     * <p>Fabric / 原版 1.14.4 只有不带方块状态的 {@code EntityBlock#newBlockEntity(BlockGetter)}，
     * 无法按状态判空；Forge 中仅实现 {@code ITileEntityProvider} 的方块同样只能按注册类型
     * 一视同仁，这两类都保留原回退。
     */
    public static Optional<List<Quad>> capturePart(BlockState state, CompoundTag tag) {
        return capturePart(state, tag, clientLevel());
    }

    /** 供本版测试传入可控的世界读取器；world 只用于调用方块自己的实体工厂，不会被修改。 */
    static Optional<List<Quad>> capturePart(BlockState state, CompoundTag tag, Object world) {
        if (state == null) {
            return Optional.of(Collections.<Quad>emptyList());
        }
        Boolean hasEntity = BlockEntityHooks.hasTileEntity(state);
        if (hasEntity == null) {
            // 运行环境没有按状态的判断接口，不能把未知当成明确为空。
            return Optional.of(Collections.<Quad>emptyList());
        }
        if (hasEntity) {
            if (world == null) {
                // 没有可用的世界读取器时无法调用工厂，保留回退。
                return Optional.of(Collections.<Quad>emptyList());
            }
            BlockEntityHooks.Creation creation = BlockEntityHooks.createTileEntity(state, world);
            if (creation.available && !creation.failed) {
                if (creation.entity != null || hasRecordedEntity(tag)) {
                    return Optional.of(Collections.<Quad>emptyList());
                }
                return Optional.empty();
            }
            // 工厂抛错或不可用：按 1.20.1 的异常回退处理。
            return Optional.of(Collections.<Quad>emptyList());
        }
        // 状态明确不创建实体。只有方块本身属于方块实体方块时才禁止补画，
        // 普通方块缺模型时仍需原有模型/粒子回退；带实体 ID 的记录优先恢复。
        if (state.getBlock().isEntityBlock() && !hasRecordedEntity(tag)) {
            return Optional.empty();
        }
        return Optional.of(Collections.<Quad>emptyList());
    }

    private static boolean hasRecordedEntity(CompoundTag tag) {
        return tag != null && !tag.isEmpty() && tag.contains("id");
    }

    /** 客户端世界；资源侧调用和单元测试中没有客户端实例时返回 null。 */
    private static Object clientLevel() {
        try {
            Minecraft mc = Minecraft.getInstance();
            return mc == null ? null : mc.level;
        } catch (Throwable unavailable) {
            return null;
        }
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
