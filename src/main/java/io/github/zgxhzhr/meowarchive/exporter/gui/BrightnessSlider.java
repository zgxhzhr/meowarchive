package io.github.zgxhzhr.meowarchive.exporter.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * 简易亮度滑条：上行标签+数值，下行轨道+手柄。旧版没有可复用的滑条控件，
 * 这里按本界面的木色风格自绘；按住轨道或手柄左右拖动即可调值。
 */
class BrightnessSlider {

    private final int x;
    private final int y;
    private final int width;
    private final int height = 22;
    private final float min;
    private final float max;
    private final Consumer<Float> onChange;
    private float value;
    private boolean dragging;

    BrightnessSlider(int x, int y, int width, float min, float max, float value, Consumer<Float> onChange) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.min = min;
        this.max = max;
        this.value = clamp(value);
        this.onChange = onChange;
    }

    void draw(Minecraft mc, int mouseX, int mouseY) {
        FontRenderer font = mc.fontRendererObj;
        font.drawString("图标亮度", x, y, MeowArchiveStyle.TEXT_COLOR, false);
        String text = String.format(Locale.ROOT, "%.2f×", value);
        font.drawString(text, x + width - font.getStringWidth(text), y,
                MeowArchiveStyle.SUBTEXT_COLOR, false);

        int trackY = y + 12;
        int trackH = 6;
        MeowArchiveStyle.fill(x, trackY, x + width, trackY + trackH, 0xFF1A1510);
        MeowArchiveStyle.outline(x, trackY, width, trackH, 0x558B5A2B);
        float t = (value - min) / (max - min);
        int handleX = x + Math.round(t * (width - 1));
        MeowArchiveStyle.fill(x, trackY, handleX + 1, trackY + trackH, MeowArchiveStyle.ACCENT);
        boolean hovered = MeowArchiveStyle.inRect(x, y, width, height, mouseX, mouseY);
        int handleColor = hovered || dragging ? 0xFFFFE082 : MeowArchiveStyle.PANEL_BORDER;
        MeowArchiveStyle.fill(handleX - 1, trackY - 1, handleX + 2, trackY + trackH + 1, handleColor);
    }

    boolean mousePressed(int mouseX, int mouseY) {
        if (!MeowArchiveStyle.inRect(x, y, width, height, mouseX, mouseY)) {
            return false;
        }
        dragging = true;
        applyMouse(mouseX);
        return true;
    }

    void mouseDragged(int mouseX) {
        if (dragging) {
            applyMouse(mouseX);
        }
    }

    void mouseReleased() {
        dragging = false;
    }

    /** 外部（如「默认」按钮）更新数值时使用，只移动手柄、不触发回调。 */
    void setValueSilently(float v) {
        value = clamp(v);
    }

    private void applyMouse(int mouseX) {
        float t = width <= 1 ? 0.0F : (mouseX - x) / (float) (width - 1);
        t = Math.max(0.0F, Math.min(1.0F, t));
        float next = clamp(min + (max - min) * t);
        if (next != value) {
            value = next;
            onChange.accept(value);
        }
    }

    private float clamp(float v) {
        return Math.max(min, Math.min(max, v));
    }
}
