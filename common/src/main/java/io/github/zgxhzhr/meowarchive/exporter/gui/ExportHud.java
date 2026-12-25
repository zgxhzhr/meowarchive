package io.github.zgxhzhr.meowarchive.exporter.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * 导出进度的统一画法：金色标题「导出中：某某」+ 细分进度条 + 一行灰字说明。
 *
 * <p>界面里的状态栏和游戏内 HUD 都走这里，避免每个任务各画一版产生色差。
 */
public final class ExportHud {
    private static final int LABEL_COLOR = MeowArchiveStyle.ACCENT;
    private static final int TRACK_COLOR = MeowArchiveStyle.PROGRESS_TRACK;
    private static final int TEXT_COLOR = MeowArchiveStyle.SUBTEXT_COLOR;

    private ExportHud() {
    }

    /**
     * @param x      左上角
     * @param y      左上角
     * @param width  可用宽度，超宽的文字会被截断
     * @param label  第一行，例如「导出中：凝灰岩墙」
     * @param detail 进度条下面一行，例如「15 / 1332  1.13%  · 开始导出」
     */
    public static void draw(GuiGraphicsExtractor graphics, int x, int y, int width, String label,
                            double fraction, String detail) {
        Font font = Minecraft.getInstance().font;
        double clamped = Math.max(0.0, Math.min(1.0, fraction));
        graphics.text(font, MeowArchiveStyle.clamp(font, label, width), x, y, LABEL_COLOR, false);
        graphics.fill(x, y + 11, x + width, y + 17, TRACK_COLOR);
        graphics.fill(x, y + 11, x + (int) Math.round(width * clamped), y + 17, LABEL_COLOR);
        graphics.text(font, MeowArchiveStyle.clamp(font, detail, width), x, y + 20,
                TEXT_COLOR, false);
    }

    /** 「已完成 / 总数  百分比  · 阶段」的统一样式。 */
    public static String detail(int done, int total, double fraction, String phase) {
        StringBuilder text = new StringBuilder();
        text.append(done).append(" / ").append(total <= 0 ? "?" : String.valueOf(total));
        text.append("  ").append(String.format("%.2f%%", fraction * 100.0));
        if (phase != null && !phase.isEmpty()) {
            text.append("  · ").append(phase);
        }
        return text.toString();
    }
}
