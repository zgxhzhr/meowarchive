package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 平面物品动图：逐 tick 走与静态 PNG 完全相同的原版渲染路径。
 * <p>
 * 每渲染一帧就推进一次贴图动画（TextureManager#tick），因此动图的每一帧都是
 * 游戏内真实渲染结果，与物品栏逐像素一致，不含读贴图自绘带来的半透明边缘。
 * <p>
 * 本版本的离屏渲染是异步回读（GPU 回调），所以这里用一条回调链推进：
 * 一帧回来 → 比较 → 推进 tick → 请求下一帧，全部完成后回调交付结果。
 * <p>
 * 不解析模型与 mcmeta：先观察若干个 tick，画面始终不变化就判定为静态物品。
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

    /** 一次逐帧采集会话；导出器主线程串行推进，同时只会有一个。 */
    private static final class Session {
        final ItemStack stack;
        final int size;
        final ItemRenderMode mode;
        final StringBuilder reason;
        final Consumer<AnimatedIconRenderer.AnimatedIcon> done;
        final List<BufferedImage> cycle = new ArrayList<>();
        boolean changed;
        boolean looped;
        String fail = "";

        Session(ItemStack stack, int size, ItemRenderMode mode, StringBuilder reason,
                Consumer<AnimatedIconRenderer.AnimatedIcon> done) {
            this.stack = stack;
            this.size = size;
            this.mode = mode;
            this.reason = reason;
            this.done = done;
        }
    }

    private static Session active;

    /** 是否还有逐帧采集在等待回读，导出器据此判断要不要等下一帧。 */
    public static boolean isRunning() {
        return active != null;
    }

    /** 强制结束当前会话（取消导出、超时时调用），结果按失败交付。 */
    public static void cancel() {
        Session session = active;
        if (session == null) {
            return;
        }
        active = null;
        session.reason.append("采集中断");
        session.done.accept(null);
    }

    public static void renderAsync(ItemStack stack, int size, ItemRenderMode mode,
            StringBuilder reason, Consumer<AnimatedIconRenderer.AnimatedIcon> done) {
        if (active != null) {
            reason.append("已有一个动图采集在进行");
            done.accept(null);
            return;
        }
        if (stack == null || stack.isEmpty()) {
            reason.append("空物品");
            done.accept(null);
            return;
        }
        Session session = new Session(stack, size, mode, reason, done);
        active = session;
        step(session);
    }

    private static void step(Session session) {
        if (session.cycle.size() >= MAX_TICKS) {
            finish(session);
            return;
        }
        ItemIconRenderer.renderAsync(session.stack, session.size, session.mode, frame -> {
            try {
                if (frame == null) {
                    session.fail = session.cycle.isEmpty() ? "渲染结果全透明" : "第 " + session.cycle.size() + " 帧渲染失败";
                    finish(session);
                    return;
                }
                if (!session.cycle.isEmpty()) {
                    boolean differs = !same(session.cycle.get(session.cycle.size() - 1), frame);
                    // 回到首帧、且与上一帧不同，才算绕回起点。
                    // 贴图每帧有 frametime（可连续多 tick 不变），只看“等于首帧”会提前收尾。
                    if (differs && same(session.cycle.get(0), frame)) {
                        session.looped = true;
                        finish(session);
                        return;
                    }
                    session.changed |= differs;
                }
                session.cycle.add(frame);
                if (!session.changed && session.cycle.size() > PROBE_TICKS) {
                    session.fail = "贴图不是动画帧（" + PROBE_TICKS + " tick 内无变化）";
                    finish(session);
                    return;
                }
                // 回读已完成，推进贴图动画，下一帧就是游戏里的下一个 tick
                Minecraft.getInstance().getTextureManager().tick();
                step(session);
            } catch (Throwable t) {
                session.fail = "异常：" + t;
                finish(session);
            }
        });
    }

    /** 合并连续相同帧，合并后的延时按 tick 数折算。 */
    private static void finish(Session session) {
        active = null;
        AnimatedIconRenderer.AnimatedIcon icon = null;
        try {
            if (!session.fail.isEmpty()) {
                session.reason.append(session.fail);
            } else if (session.cycle.isEmpty()) {
                session.reason.append("没有渲染出任何帧");
            } else {
                List<BufferedImage> frames = new ArrayList<>();
                List<Integer> delays = new ArrayList<>();
                BufferedImage previous = null;
                int run = 0;
                for (BufferedImage frame : session.cycle) {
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
                    session.reason.append("逐帧渲染无变化");
                } else {
                    session.reason.append("成功：").append(frames.size()).append(" 帧 / ")
                            .append(session.cycle.size()).append(" tick");
                    if (!session.looped) {
                        session.reason.append("（周期超过上限，已截断）");
                    }
                    icon = new AnimatedIconRenderer.AnimatedIcon(frames, delays);
                }
            }
        } catch (Throwable t) {
            session.reason.append("异常：").append(t);
            ExporterLog.LOG.warn("逐帧动画图标异常: {}", session.stack.getItem(), t);
            icon = null;
        }
        session.done.accept(icon);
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
