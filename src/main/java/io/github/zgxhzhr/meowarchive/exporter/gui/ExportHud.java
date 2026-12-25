package io.github.zgxhzhr.meowarchive.exporter.gui;

import net.minecraft.client.gui.FontRenderer;

import java.util.Locale;

/**
 * 导出进度的统一画法：靛蓝标题「导出中：某某」+ 细进度条 + 一行灰字说明。
 */
public final class ExportHud {
    private static final int LABEL_COLOR = MeowArchiveStyle.ACCENT;
    private static final int TRACK_COLOR = MeowArchiveStyle.PROGRESS_TRACK;
    private static final int TEXT_COLOR = MeowArchiveStyle.SUBTEXT_COLOR;

    private ExportHud() {
    }

    public static void draw(FontRenderer font, int x, int y, int width, String label,
                            double fraction, String detail) {
        double clamped = Math.max(0.0, Math.min(1.0, fraction));
        font.drawString(MeowArchiveStyle.clamp(font, label, width), x, y, LABEL_COLOR, false);
        MeowArchiveStyle.box(x, y + 11, width, 6, 2, TRACK_COLOR, MeowArchiveStyle.TRACK_BORDER);
        int filled = (int) Math.round((width - 2) * clamped);
        if (filled > 0) {
            MeowArchiveStyle.fillRounded(x + 1, y + 12, filled, 4, 1, MeowArchiveStyle.ACCENT);
        }
        font.drawString(MeowArchiveStyle.clamp(font, detail, width), x, y + 20, TEXT_COLOR, false);
    }

    /** 「已完成 / 总数  百分比  · 阶段」的统一样式。 */
    public static String detail(int done, int total, double fraction, String phase) {
        StringBuilder text = new StringBuilder();
        text.append(done).append(" / ").append(total <= 0 ? "?" : String.valueOf(total));
        text.append("  ").append(String.format(Locale.ROOT, "%.2f%%", fraction * 100.0));
        if (phase != null && !phase.isEmpty()) {
            text.append("  · ").append(phase);
        }
        return text.toString();
    }
}
