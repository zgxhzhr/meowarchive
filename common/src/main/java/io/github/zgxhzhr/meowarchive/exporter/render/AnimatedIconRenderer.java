package io.github.zgxhzhr.meowarchive.exporter.render;

import java.awt.image.BufferedImage;
import java.util.List;

/**
 * 动图数据载体：每帧已是目标尺寸，delaysMillis 与 frames 按下标一一对应。
 * <p>
 * 物品动画由 {@link ItemAnimationRenderer} 逐 tick 走原版渲染路径生成，
 * 流体动画由 {@link FluidCubeAnimator} 合成，两者都封装成这个结构交给动图编码。
 */
public final class AnimatedIconRenderer {
    private AnimatedIconRenderer() {
    }

    public static final class AnimatedIcon {
        public final List<BufferedImage> frames;
        public final List<Integer> delaysMillis;

        public AnimatedIcon(List<BufferedImage> frames, List<Integer> delaysMillis) {
            this.frames = frames;
            this.delaysMillis = delaysMillis;
        }
    }
}
