package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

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

    public record Probe(AnimatedIconRenderer.AnimatedIcon animation, BufferedImage still) {}

    /** 在采样时合并连续重复帧。静态结果直接交给 PNG 输出，避免再次绘制、读回。 */
    private static final class Sampler {
        final StringBuilder reason;
        final List<BufferedImage> frames = new ArrayList<>();
        final List<Integer> delays = new ArrayList<>();
        int tick;

        Sampler(StringBuilder reason) {
            this.reason = reason;
        }

        Probe accept(BufferedImage frame) {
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
                // 回到首帧、且与上一帧不同，才算绕回起点。
                // 贴图每帧有 frametime（可连续多 tick 不变），只看“等于首帧”会提前收尾。
                if (last > 0 && same(frames.get(0), frame)) {
                    return completed();
                }
                frames.add(frame);
                delays.add(TICK_MILLIS);
            }
            return null;
        }

        Probe completed() {
            reason.append("成功：").append(frames.size()).append(" 帧 / ").append(tick).append(" tick");
            if (tick == MAX_TICKS) {
                reason.append("（周期超过上限，已截断）");
            }
            return new Probe(new AnimatedIconRenderer.AnimatedIcon(frames, delays), null);
        }
    }

    /** 一次逐帧采集会话；导出器主线程串行推进，同时只会有一个。 */
    private static final class Session {
        final ItemStack stack;
        final int size;
        final ItemRenderMode mode;
        final StringBuilder reason;
        final Consumer<Probe> done;
        final Sampler sampler;

        Session(ItemStack stack, int size, ItemRenderMode mode, StringBuilder reason,
                Consumer<Probe> done) {
            this.stack = stack;
            this.size = size;
            this.mode = mode;
            this.reason = reason;
            this.done = done;
            this.sampler = new Sampler(reason);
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
        session.done.accept(new Probe(null, null));
    }

    public static void renderAsync(ItemStack stack, int size, ItemRenderMode mode,
            StringBuilder reason, Consumer<AnimatedIconRenderer.AnimatedIcon> done) {
        probeAsync(stack, size, mode, reason, probe -> done.accept(probe.animation()));
    }

    public static void probeAsync(ItemStack stack, int size, ItemRenderMode mode,
            StringBuilder reason, Consumer<Probe> done) {
        if (active != null) {
            reason.append("已有一个动图采集在进行");
            done.accept(new Probe(null, null));
            return;
        }
        if (stack == null || stack.isEmpty()) {
            reason.append("空物品");
            done.accept(new Probe(null, null));
            return;
        }
        Session session = new Session(stack, size, mode, reason, done);
        active = session;
        try {
            step(session);
        } catch (OutOfMemoryError oom) {
            if (active == session) {
                active = null;
            }
            throw oom;
        } catch (Throwable t) {
            finishError(session, t);
        }
    }

    private static void step(Session session) {
        try {
            ItemIconRenderer.renderAsync(session.stack, session.size, session.mode, frame -> {
                Probe result;
                try {
                    result = session.sampler.accept(frame);
                    if (result == null) {
                        // 回读已完成，推进贴图动画，下一帧就是游戏里的下一个 tick
                        Minecraft.getInstance().getTextureManager().tick();
                        session.sampler.tick++;
                        if (session.sampler.tick >= MAX_TICKS) {
                            result = session.sampler.completed();
                        } else {
                            step(session);
                            return;
                        }
                    }
                } catch (OutOfMemoryError oom) {
                    if (active == session) {
                        active = null;
                    }
                    throw oom;
                } catch (Throwable t) {
                    finishError(session, t);
                    return;
                }
                finish(session, result);
            });
        } catch (OutOfMemoryError oom) {
            if (active == session) {
                active = null;
            }
            throw oom;
        } catch (Throwable t) {
            finishError(session, t);
        }
    }

    private static void finishError(Session session, Throwable t) {
        if (active == session) {
            active = null;
        }
        session.reason.append("异常：").append(t);
        ExporterLog.LOG.warn("逐帧动画图标异常: {}", session.stack.getItem(), t);
        session.done.accept(new Probe(null, null));
    }

    private static void finish(Session session, Probe result) {
        if (active == session) {
            active = null;
        }
        session.done.accept(result);
    }

    // 供测试直接驱动逐帧采样逻辑，与异步回调链共用同一份状态机。
    static Probe sample(Supplier<BufferedImage> renderFrame, Runnable advance, StringBuilder reason) {
        Sampler sampler = new Sampler(reason);
        for (;;) {
            Probe result = sampler.accept(renderFrame.get());
            if (result != null) {
                return result;
            }
            advance.run();
            sampler.tick++;
            if (sampler.tick >= MAX_TICKS) {
                return sampler.completed();
            }
        }
    }

    private static boolean same(BufferedImage a, BufferedImage b) {
        if (a == b) return true;
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) return false;
        // 离屏读回是完整的 ARGB 图。直接比较像素，子图和其它布局仍按有效区域比较。
        if (a.getType() == BufferedImage.TYPE_INT_ARGB && b.getType() == BufferedImage.TYPE_INT_ARGB
                && a.getRaster().getParent() == null && b.getRaster().getParent() == null
                && a.getRaster().getDataBuffer() instanceof java.awt.image.DataBufferInt left
                && b.getRaster().getDataBuffer() instanceof java.awt.image.DataBufferInt right
                && left.getSize() == a.getWidth() * a.getHeight() && right.getSize() == left.getSize()
                && left.getOffset() == 0 && right.getOffset() == 0) {
            return java.util.Arrays.equals(left.getData(), right.getData());
        }
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) return false;
            }
        }
        return true;
    }
}
