package io.github.zgxhzhr.meowarchive.exporter.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.ScaledResolution;
import org.lwjgl.opengl.GL11;

/**
 * 「靛蓝制服」界面配色与绘制工具（浅蓝白底 + 靛蓝主色 + 圆角卡片）。
 * 纯静态、无状态，供各 Screen 共用；旧版没有 PoseGraphics，圆角用逐行填充近似。
 */
final class MeowArchiveStyle {

    static final int SCREEN_BG = 0xFFE9EDF9;
    static final int PANEL_BG = 0xFFFFFFFF;
    static final int PANEL2_BG = 0xFFF5F7FE;
    static final int PANEL_BORDER = 0xFFC7D1EF;
    static final int CARD_BORDER = 0xFFD7DEF5;
    static final int LINE_COLOR = 0xFFE3E8F7;
    static final int LIST_BG = 0xFFF0F4FC;
    static final int LIST_BORDER = 0xFFC7D1EF;
    static final int ROW_HOVER = 0x125668D4;
    static final int ROW_SELECTED = 0xFFE3EAFF;
    static final int HEADER_COLOR = 0xFF3F4FA8;
    static final int TEXT_COLOR = 0xFF2C3557;
    static final int SUBTEXT_COLOR = 0xFF6F7BA0;
    static final int MUTED_COLOR = 0xFF95A0BF;
    static final int ACCENT = 0xFF5668D4;
    static final int ACCENT_SOFT = 0xFF8EA2E8;
    static final int BUTTON_BG = 0xFFFFFFFF;
    static final int BUTTON_BG_HOVER = 0xFFEEF2FC;
    static final int BUTTON_BG_ACTIVE = 0xFFE2E8FA;
    static final int BUTTON_BORDER = 0xFFC7D1EF;
    static final int PRIMARY_BG = 0xFF5668D4;
    static final int PRIMARY_BG_HOVER = 0xFF6577E0;
    static final int PRIMARY_BORDER = 0xFF4457BD;
    static final int PRIMARY_TEXT = 0xFFFFFFFF;
    static final int SEG_BG = 0xFFEEF2FC;
    static final int SEG_ON_BG = 0xFF5668D4;
    static final int SEG_ON_BORDER = 0xFF4457BD;
    static final int SEG_ON_TEXT = 0xFFFFFFFF;
    static final int CHECKED_BG = 0xFFEAF0FF;
    static final int CHECKED_BORDER = 0xFF7F93E0;
    static final int DANGER = 0xFFD95F78;
    static final int OK = 0xFF2F9A8F;
    static final int TRACK_BG = 0xFFDDE4F7;
    static final int TRACK_BORDER = 0xFFC7D1EF;
    static final int INPUT_BG = 0xFFFFFFFF;
    static final int INPUT_BORDER = 0xFFC7D1EF;
    static final int PLACEHOLDER = 0xFF95A0BF;
    static final int SEPARATOR = 0xFFDFE5F6;
    static final int PROGRESS_TRACK = 0xFFE3E8F7;
    static final int THUMB = 0xB05668D4;
    static final int THUMB_HOVER = 0xFF4457BD;
    static final int THUMB_BORDER = 0xFF7F93E0;
    static final int SHADOW = 0x1F4A58A0;

    // 来源与内容标签配色
    static final int TAG_MOD_FG = 0xFF4A5BC4;
    static final int TAG_MOD_BD = 0xFF9FB0E8;
    static final int TAG_PACK_FG = 0xFF2F8F96;
    static final int TAG_PACK_BD = 0xFF8FD0D0;
    static final int TAG_VANILLA_FG = 0xFF6F7BA0;
    static final int TAG_VANILLA_BD = 0xFFC7D1EF;
    static final int TAG_MIXED_FG = 0xFFB0692C;
    static final int TAG_MIXED_BD = 0xFFE8B98A;
    static final int CTAG_ITEM_FG = 0xFF4A5BC4;
    static final int CTAG_ITEM_BD = 0xFFB9C5EE;
    static final int CTAG_STRUCT_FG = 0xFFC8702A;
    static final int CTAG_STRUCT_BD = 0xFFE9BD8E;
    static final int CTAG_BIOME_FG = 0xFF2F8F8A;
    static final int CTAG_BIOME_BD = 0xFF9AD6CF;
    static final int CTAG_DIM_FG = 0xFF7B5FC9;
    static final int CTAG_DIM_BD = 0xFFC3B4EA;
    static final int CTAG_MORE_FG = 0xFF8A94B4;
    static final int CTAG_MORE_BD = 0xFFCDD4EA;

    private static final int CHECK_BORDER = 0xFF9FB0E8;
    private static final int CHECK_INNER = 0xFFFFFFFF;
    private static final int CHECK_MARK = 0xFF4A5BC4;
    private static final int CHECK_SIZE = 9;

    /** 手绘对勾图案（7×7 网格）。默认字体没有 ☐/☑ 字形，只能画像素。 */
    private static final int[][] CHECK_PIXELS = {
            {5, 0},
            {4, 1}, {5, 1},
            {3, 2}, {4, 2},
            {1, 3}, {2, 3}, {3, 3}, {4, 3},
            {0, 4}, {1, 4}, {2, 4}, {3, 4},
            {1, 5}, {2, 5},
            {2, 6}
    };

    private MeowArchiveStyle() {
    }

    static boolean inRect(int x, int y, int w, int h, double mouseX, double mouseY) {
        return mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
    }

    static void fill(int x1, int y1, int x2, int y2, int color) {
        if (x2 <= x1 || y2 <= y1) {
            return;
        }
        Gui.drawRect(x1, y1, x2, y2, color);
    }

    /** 圆角矩形填充：1px 步进做像素圆角，radius 为 0 时退化为普通矩形。 */
    static void fillRounded(int x, int y, int w, int h, int radius, int color) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int r = Math.max(0, Math.min(radius, Math.min(w, h) / 2));
        if (r == 0) {
            fill(x, y, x + w, y + h, color);
            return;
        }
        for (int i = 0; i < h; i++) {
            int inset = 0;
            if (i < r) {
                inset = insetFor(r, i);
            } else if (i >= h - r) {
                inset = insetFor(r, h - 1 - i);
            }
            if (x + inset < x + w - inset) {
                fill(x + inset, y + i, x + w - inset, y + i + 1, color);
            }
        }
    }

    private static int insetFor(int r, int i) {
        int dy = r - 1 - i;
        int v = (int) Math.floor(Math.sqrt((double) (r * r - dy * dy)));
        return Math.max(0, r - v);
    }

    /** 圆角盒子：外圈 borderColor，内缩 1px 填 fillColor。 */
    static void box(int x, int y, int w, int h, int radius, int fillColor, int borderColor) {
        fillRounded(x, y, w, h, radius, borderColor);
        fillRounded(x + 1, y + 1, Math.max(0, w - 2), Math.max(0, h - 2),
                Math.max(0, radius - 1), fillColor);
    }

    /** 柔和的圆角投影：在盒子下方偏移 2px。 */
    static void dropShadow(int x, int y, int w, int h, int radius) {
        fillRounded(x, y + 2, w, h, radius, SHADOW);
    }

    static void outline(int x, int y, int w, int h, int color) {
        fill(x, y, x + w, y + 1, color);
        fill(x, y + h - 1, x + w, y + h, color);
        fill(x, y, x + 1, y + h, color);
        fill(x + w - 1, y, x + w, y + h, color);
    }

    static void panel(int x, int y, int w, int h) {
        dropShadow(x, y, w, h, 5);
        box(x, y, w, h, 5, PANEL_BG, PANEL_BORDER);
    }

    static void separator(int x1, int x2, int y) {
        fill(x1, y, x2, y + 1, SEPARATOR);
    }

    static void checkBox(int x, int y, boolean checked) {
        checkBox(x, y, checked, false);
    }

    /** 手绘复选框：partial = 只画中间一横（半选状态）。 */
    static void checkBox(int x, int y, boolean checked, boolean partial) {
        fillRounded(x, y, CHECK_SIZE, CHECK_SIZE, 2, CHECK_BORDER);
        fillRounded(x + 1, y + 1, CHECK_SIZE - 2, CHECK_SIZE - 2, 1, CHECK_INNER);
        if (partial) {
            fill(x + 2, y + CHECK_SIZE / 2, x + CHECK_SIZE - 2, y + CHECK_SIZE / 2 + 1,
                    CHECK_MARK);
            return;
        }
        if (checked) {
            for (int[] p : CHECK_PIXELS) {
                fill(x + 1 + p[0], y + 1 + p[1], x + 2 + p[0], y + 2 + p[1], CHECK_MARK);
            }
        }
    }

    static int checkSize() {
        return CHECK_SIZE;
    }

    /** 超宽截断加省略号。 */
    static String clamp(net.minecraft.client.gui.FontRenderer font, String text, int maxWidth) {
        if (text == null) {
            return "";
        }
        if (maxWidth <= 0) {
            return "";
        }
        if (font.getStringWidth(text) <= maxWidth) {
            return text;
        }
        String dots = "…";
        int room = maxWidth - font.getStringWidth(dots);
        if (room <= 0) {
            return dots;
        }
        return font.trimStringToWidth(text, room) + dots;
    }

    /** 无阴影居中文字：阴影会把彩色字糊掉。 */
    static void centered(net.minecraft.client.gui.FontRenderer font, String text, int centerX, int y, int color) {
        font.drawString(text, centerX - font.getStringWidth(text) / 2, y, color, false);
    }

    /** 列表裁剪：换算成窗口像素坐标后交给 GL（1.7.10 的 ScaledResolution 需显式传宽高）。 */
    static void enableScissor(Minecraft mc, int x, int y, int w, int h) {
        enableScissor(mc, x, y, w, h, 1.0F);
    }

    /** 虚拟画布缩放后的列表裁剪：先将虚拟坐标乘以 vscale 换算回实际 GUI 坐标。 */
    static void enableScissor(Minecraft mc, int x, int y, int w, int h, float vscale) {
        ScaledResolution sr = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight);
        int scale = sr.getScaleFactor();
        int sx = Math.round(x * vscale) * scale;
        int sy = mc.displayHeight - Math.round((y + h) * vscale) * scale;
        int sw = Math.max(0, Math.round(w * vscale) * scale);
        int sh = Math.max(0, Math.round(h * vscale) * scale);
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(sx, sy, sw, sh);
    }

    static void disableScissor() {
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
    }
}
