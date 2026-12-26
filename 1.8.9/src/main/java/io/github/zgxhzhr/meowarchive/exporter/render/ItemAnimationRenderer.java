package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 平面物品动图：逐 tick 走与静态 PNG 完全相同的原版渲染路径。
 * <p>
 * 每渲染一帧就推进一次贴图动画（TextureManager#tick），因此动图的每一帧都是
 * 游戏内真实渲染结果，与物品栏逐像素一致，不含读贴图自绘带来的半透明边缘。
 * <p>
 * 不解析模型与 mcmeta：先观察若干个 tick，画面始终不变化就判定为静态物品。
 * 这样实现对所有版本的模型 API 都通用，也不依赖任何反射。
 */
public final class ItemAnimationRenderer {
    /** 单次最多推进的 tick 数，防止动画周期异常时长时间卡住。 */
    private static final int MAX_TICKS = 240;
    /** 观察窗口：这么多 tick 内画面都不变化，就当作静态物品不再继续。 */
    private static final int PROBE_TICKS = 8;
    /** 游戏内贴图动画每 tick 推进一次，20 tick/s，即 50ms。 */
    private static final int TICK_MILLIS = 50;

    private ItemAnimationRenderer() {
    }

    /** 探测结果：动图优先；静态物品返回首帧供 PNG 直接复用。 */
    public static final class Probe {
        private final AnimatedIconRenderer.AnimatedIcon animation;
        private final BufferedImage still;

        Probe(AnimatedIconRenderer.AnimatedIcon animation, BufferedImage still) {
            this.animation = animation;
            this.still = still;
        }

        public AnimatedIconRenderer.AnimatedIcon animation() {
            return animation;
        }

        public BufferedImage still() {
            return still;
        }
    }

    public static AnimatedIconRenderer.AnimatedIcon render(ItemStack stack, int size,
            ItemRenderMode mode, StringBuilder reason) {
        return probe(stack, size, mode, reason).animation();
    }

    public static Probe probe(ItemStack stack, int size, ItemRenderMode mode, StringBuilder reason) {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (stack == null || stack.getItem() == null) {
                reason.append("空物品");
                return new Probe(null, null);
            }
            return sample(new Supplier<BufferedImage>() {
                @Override
                public BufferedImage get() {
                    return ItemIconRenderer.render(stack, size, mode);
                }
            }, new Runnable() {
                @Override
                public void run() {
                    mc.getTextureManager().tick();
                }
            }, reason);
        } catch (OutOfMemoryError oom) {
            throw oom;
        } catch (Throwable t) {
            reason.append("异常：").append(t);
            ExporterLog.LOG.warn("逐帧动画图标异常: {}", stack.getItem(), t);
            return new Probe(null, null);
        }
    }

    // 在采样时合并连续重复帧。静态结果直接交给 PNG 输出，避免再次绘制、读回。
    static Probe sample(Supplier<BufferedImage> renderFrame, Runnable advance, StringBuilder reason) {
        List<BufferedImage> frames = new ArrayList<>();
        List<Integer> delays = new ArrayList<>();
        int tick = 0;
        for (; tick < MAX_TICKS; tick++) {
            BufferedImage frame = renderFrame.get();
            if (frame == null) {
                reason.append(tick == 0 ? "渲染结果全透明" : "第 " + tick + " 帧渲染失败");
                return new Probe(null, null);
            }
            int last = frames.size() - 1;
            if (last >= 0 && same(frames.get(last), frame)) {
                delays.set(last, delays.get(last) + TICK_MILLIS);
                if (last == 0 && tick >= PROBE_TICKS) {
                    reason.append("贴图不是动画帧（").append(PROBE_TICKS).append(" tick 内无变化）");
                    return new Probe(null, frame);
                }
            } else {
                if (last > 0 && same(frames.get(0), frame)) {
                    break;
                }
                frames.add(frame);
                delays.add(TICK_MILLIS);
            }
            advance.run();
        }
        reason.append("成功：").append(frames.size()).append(" 帧 / ").append(tick).append(" tick");
        if (tick == MAX_TICKS) {
            reason.append("（周期超过上限，已截断）");
        }
        return new Probe(new AnimatedIconRenderer.AnimatedIcon(frames, delays), null);
    }

    private static boolean same(BufferedImage a, BufferedImage b) {
        if (a == b) {
            return true;
        }
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
            return false;
        }
        // 离屏读回是完整的 ARGB 图。直接比较像素，子图和其它布局仍按有效区域比较。
        if (a.getType() == BufferedImage.TYPE_INT_ARGB && b.getType() == BufferedImage.TYPE_INT_ARGB
                && a.getRaster().getParent() == null && b.getRaster().getParent() == null) {
            java.awt.image.DataBuffer bufferA = a.getRaster().getDataBuffer();
            java.awt.image.DataBuffer bufferB = b.getRaster().getDataBuffer();
            if (bufferA instanceof java.awt.image.DataBufferInt
                    && bufferB instanceof java.awt.image.DataBufferInt) {
                java.awt.image.DataBufferInt left = (java.awt.image.DataBufferInt) bufferA;
                java.awt.image.DataBufferInt right = (java.awt.image.DataBufferInt) bufferB;
                if (left.getSize() == a.getWidth() * a.getHeight() && right.getSize() == left.getSize()
                        && left.getOffset() == 0 && right.getOffset() == 0) {
                    return java.util.Arrays.equals(left.getData(), right.getData());
                }
            }
        }
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) {
                    return false;
                }
            }
        }
        return true;
    }
}
