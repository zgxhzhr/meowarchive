package io.github.zgxhzhr.meowarchive.exporter.gui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiComponent;

/**
 * 「靛蓝制服」界面配色与绘制工具（浅蓝白底 + 靛蓝主色 + 圆角卡片）。
 * 纯静态、无状态，供各 Screen 共用。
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

    // ------------------------------------------------------------ 旧签名（PoseStack）
    static void fill(PoseStack pose, int x1, int y1, int x2, int y2, int color) {
        GuiComponent.fill(pose, x1, y1, x2, y2, color);
    }

    static void outline(PoseStack pose, int x, int y, int w, int h, int color) {
        fill(pose, x, y, x + w, y + 1, color);
        fill(pose, x, y + h - 1, x + w, y + h, color);
        fill(pose, x, y, x + 1, y + h, color);
        fill(pose, x + w - 1, y, x + w, y + h, color);
    }

    static void panel(PoseStack pose, int x, int y, int w, int h) {
        panel(new GuiGraphics(pose, 0, 0), x, y, w, h);
    }

    static void separator(PoseStack pose, int x1, int x2, int y) {
        fill(pose, x1, y, x2, y + 1, SEPARATOR);
    }

    static void checkBox(PoseStack pose, int x, int y, boolean checked) {
        checkBox(new GuiGraphics(pose, 0, 0), x, y, checked, false);
    }

    static void centered(PoseStack pose, Font font, String text, int centerX, int y, int color) {
        font.draw(pose, text, centerX - font.width(text) / 2.0F, y, color);
    }

    // ------------------------------------------------------------ 新签名（GuiGraphics 封装）
    static void fillRounded(GuiGraphics graphics, int x, int y, int w, int h, int radius, int color) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int r = Math.max(0, Math.min(radius, Math.min(w, h) / 2));
        if (r == 0) {
            graphics.fill(x, y, x + w, y + h, color);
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
                graphics.fill(x + inset, y + i, x + w - inset, y + i + 1, color);
            }
        }
    }

    private static int insetFor(int r, int i) {
        int dy = r - 1 - i;
        int v = (int) Math.floor(Math.sqrt((double) (r * r - dy * dy)));
        return Math.max(0, r - v);
    }

    /** 圆角盒子：外圈 borderColor，内缩 1px 填 fillColor。 */
    static void box(GuiGraphics graphics, int x, int y, int w, int h, int radius,
                    int fillColor, int borderColor) {
        fillRounded(graphics, x, y, w, h, radius, borderColor);
        fillRounded(graphics, x + 1, y + 1, Math.max(0, w - 2), Math.max(0, h - 2),
                Math.max(0, radius - 1), fillColor);
    }

    /** 柔和的圆角投影：在盒子下方偏移 2px。 */
    static void dropShadow(GuiGraphics graphics, int x, int y, int w, int h, int radius) {
        fillRounded(graphics, x, y + 2, w, h, radius, SHADOW);
    }

    static void panel(GuiGraphics graphics, int x, int y, int w, int h) {
        dropShadow(graphics, x, y, w, h, 5);
        box(graphics, x, y, w, h, 5, PANEL_BG, PANEL_BORDER);
    }

    static void separator(GuiGraphics graphics, int x1, int x2, int y) {
        graphics.fill(x1, y, x2, y + 1, SEPARATOR);
    }

    static void checkBox(GuiGraphics graphics, int x, int y, boolean checked) {
        checkBox(graphics, x, y, checked, false);
    }

    /** 手绘复选框：partial = 只画中间一横（半选状态）。 */
    static void checkBox(GuiGraphics graphics, int x, int y, boolean checked, boolean partial) {
        fillRounded(graphics, x, y, CHECK_SIZE, CHECK_SIZE, 2, CHECK_BORDER);
        fillRounded(graphics, x + 1, y + 1, CHECK_SIZE - 2, CHECK_SIZE - 2, 1, CHECK_INNER);
        if (partial) {
            graphics.fill(x + 2, y + CHECK_SIZE / 2, x + CHECK_SIZE - 2, y + CHECK_SIZE / 2 + 1,
                    CHECK_MARK);
            return;
        }
        if (checked) {
            for (int[] p : CHECK_PIXELS) {
                graphics.fill(x + 1 + p[0], y + 1 + p[1], x + 2 + p[0], y + 2 + p[1], CHECK_MARK);
            }
        }
    }

    static int checkSize() {
        return CHECK_SIZE;
    }

    /** 超宽截断加省略号。 */
    static String clamp(Font font, String text, int maxWidth) {
        if (text == null) {
            return "";
        }
        if (maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String dots = "…";
        int room = maxWidth - font.width(dots);
        if (room <= 0) {
            return dots;
        }
        return font.plainSubstrByWidth(text, room) + dots;
    }

    /** 无阴影居中文字：阴影会把深色底上的彩色字糊掉。 */
    static void centered(GuiGraphics graphics, Font font, String text, int centerX, int y, int color) {
        graphics.drawString(font, text, centerX - font.width(text) / 2, y, color, false);
    }

    /** 列表裁剪：1.17.1 没有 GuiGraphics 的 scissor 封装，这里手动换算成窗口坐标。 */
    static void enableScissor(Minecraft mc, int x, int y, int w, int h) {
        double scale = mc.getWindow().getGuiScale();
        int sx = (int) (x * scale);
        int sy = (int) (mc.getWindow().getHeight() - (y + h) * scale);
        RenderSystem.enableScissor(sx, sy, (int) (w * scale), (int) (h * scale));
    }

    static void disableScissor() {
        RenderSystem.disableScissor();
    }
}
