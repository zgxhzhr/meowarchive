package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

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

    public static AnimatedIconRenderer.AnimatedIcon render(ItemStack stack, int size,
            ItemRenderMode mode, StringBuilder reason) {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (stack == null || stack.getItem() == null) {
                reason.append("空物品");
                return null;
            }
            List<BufferedImage> cycle = new ArrayList<>();
            boolean changed = false;
            boolean looped = false;
            for (int tick = 0; tick < MAX_TICKS; tick++) {
                BufferedImage frame = ItemIconRenderer.render(stack, size, mode);
                if (frame == null) {
                    reason.append(cycle.isEmpty() ? "渲染结果全透明" : "第 " + tick + " 帧渲染失败");
                    return null;
                }
                if (!cycle.isEmpty()) {
                    boolean differs = !same(cycle.get(cycle.size() - 1), frame);
                    // 回到首帧、且与上一帧不同，才算绕回起点。
                    // 贴图每帧有 frametime（可连续多 tick 不变），只看“等于首帧”会提前收尾。
                    if (differs && same(cycle.get(0), frame)) {
                        looped = true;
                        break;
                    }
                    changed |= differs;
                }
                cycle.add(frame);
                if (!changed && cycle.size() > PROBE_TICKS) {
                    reason.append("贴图不是动画帧（").append(PROBE_TICKS).append(" tick 内无变化）");
                    return null;
                }
                // 读回已完成，推进贴图动画，下一帧就是游戏里的下一个 tick
                mc.getTextureManager().tick();
            }
            if (cycle.isEmpty()) {
                reason.append("没有渲染出任何帧");
                return null;
            }
            List<BufferedImage> frames = new ArrayList<>();
            List<Integer> delays = new ArrayList<>();
            BufferedImage previous = null;
            int run = 0;
            for (BufferedImage frame : cycle) {
                if (previous != null && same(previous, frame)) {
                    run++;
                    continue;
                }
                if (previous != null) {
                    frames.add(previous);
                    delays.add(run * TICK_MILLIS);
                }
                previous = frame;
                run = 1;
            }
            frames.add(previous);
            delays.add(run * TICK_MILLIS);
            if (frames.size() < 2) {
                reason.append("逐帧渲染无变化");
                return null;
            }
            reason.append("成功：").append(frames.size()).append(" 帧 / ")
                    .append(cycle.size()).append(" tick");
            if (!looped) {
                reason.append("（周期超过上限，已截断）");
            }
            return new AnimatedIconRenderer.AnimatedIcon(frames, delays);
        } catch (Throwable t) {
            reason.append("异常：").append(t);
            ExporterLog.LOG.warn("逐帧动画图标异常: {}", stack.getItem(), t);
            return null;
        }
    }

    private static boolean same(BufferedImage a, BufferedImage b) {
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
            return false;
        }
        int w = a.getWidth();
        int h = a.getHeight();
        int[] pa = a.getRGB(0, 0, w, h, null, 0, w);
        int[] pb = b.getRGB(0, 0, w, h, null, 0, w);
        for (int i = 0; i < pa.length; i++) {
            if (pa[i] != pb[i]) {
                return false;
            }
        }
        return true;
    }
}
