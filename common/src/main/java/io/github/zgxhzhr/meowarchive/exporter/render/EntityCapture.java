package io.github.zgxhzhr.meowarchive.exporter.render;

/**
 * 实体图标渲染后端的最小接口。当前实现只有 {@code VoidEntityCapture}（虚空拍照）。
 * 接入方式：加载器在客户端初始化时调用 {@code EntityCapture.install(...)}。
 */
public final class EntityCapture {
    /** 单个实体图标的渲染后端。 */
    public interface Backend {
        /** 取回某类型实体已完成的图标；还没好返回 null。 */
        java.awt.image.BufferedImage poll(net.minecraft.world.entity.EntityType<?> type, int size);

        /** 该类型实体仍在拍照途中（本帧应等待，不要推进队列）。 */
        boolean isPending();

        /** 该类型实体拍照失败，调用方应回退到离屏渲染。 */
        boolean isFailed(net.minecraft.world.entity.EntityType<?> type);

        /** 导出结束 / 中断时还原玩家与环境。 */
        void reset();
    }

    private static volatile Backend backend;

    private EntityCapture() {
    }

    public static void install(Backend impl) {
        backend = impl;
    }

    public static Backend get() {
        return backend;
    }
}
