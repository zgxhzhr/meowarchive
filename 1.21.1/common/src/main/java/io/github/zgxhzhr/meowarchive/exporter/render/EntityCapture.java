package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraft.world.entity.EntityType;

import java.awt.image.BufferedImage;

/**
 * 实体图标捕获后端挂载点。
 *
 * <p>默认没有后端时，导出走 {@link EntityIconRenderer} 的离屏渲染（同步）。
 * NeoForge 端可以安装一个异步后端（虚空维度 + 游戏内相机拍照），
 * 由导出流程逐帧轮询结果。
 */
public final class EntityCapture {

    public interface Backend {
        /**
         * 轮询某实体某尺寸的图标。
         *
         * @return 已就绪的图像；{@code null} 表示仍在捕获或无法提供
         */
        BufferedImage poll(EntityType<?> type, int size);

        /** 是否正在捕获且尚未出结果。true 时导出流程应跳过本帧、不推进下一条。 */
        boolean isPending();

        /** 该实体是否已被判定捕获失败（失败后由上层回退离屏渲染）。 */
        boolean isFailed(EntityType<?> type);

        /** 导出结束/中止时清理现场（还原玩家位置、删除临时实体）。 */
        void reset();
    }

    private static volatile Backend backend;

    private EntityCapture() {
    }

    public static void install(Backend b) {
        backend = b;
    }

    public static Backend get() {
        return backend;
    }
}
