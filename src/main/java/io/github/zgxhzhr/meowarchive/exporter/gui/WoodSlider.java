package io.github.zgxhzhr.meowarchive.exporter.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;

import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 靛蓝滑条：上行标签+数值，下行轨道+手柄。拖动时实时回调。
 * 1.8.9 没有可复用的滑条控件，按本界面的靛蓝风格自绘。
 */
class WoodSlider {

    private final int x;
    private final int y;
    private final int width;
    private final int height = 22;
    private final String label;
    private final float min;
    private final float max;
    private final Function<Float, String> format;
    private final Consumer<Float> onChange;
    private float value;
    private boolean dragging;

    WoodSlider(int x, int y, int width, String label, float min, float max, float value,
               Function<Float, String> format, Consumer<Float> onChange) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.label = label;
        this.min = min;
        this.max = max;
        this.value = clamp(value);
        this.format = format;
        this.onChange = onChange;
    }

    void draw(Minecraft mc, int mouseX, int mouseY) {
        FontRenderer font = mc.fontRendererObj;
        font.drawString(MeowArchiveStyle.clamp(font, label, Math.max(4, width - 36)), x, y,
                MeowArchiveStyle.TEXT_COLOR, false);
        String text = format.apply(value);
        font.drawString(text, x + width - font.getStringWidth(text), y,
                MeowArchiveStyle.SUBTEXT_COLOR, false);

        int trackY = y + 12;
        int trackH = 6;
        MeowArchiveStyle.box(x, trackY, width, trackH, 2,
                MeowArchiveStyle.TRACK_BG, MeowArchiveStyle.TRACK_BORDER);
        float t = (value - min) / (max - min);
        int handleX = x + Math.round(t * (width - 5));
        if (handleX > x + 1) {
            MeowArchiveStyle.fill(x + 1, trackY + 1, handleX + 1, trackY + trackH - 1,
                    MeowArchiveStyle.ACCENT);
        }
        boolean hovered = MeowArchiveStyle.inRect(x, y, width, height, mouseX, mouseY);
        MeowArchiveStyle.box(handleX - 2, trackY - 2, 5, trackH + 4, 2,
                hovered || dragging ? MeowArchiveStyle.PRIMARY_BG_HOVER : MeowArchiveStyle.ACCENT,
                MeowArchiveStyle.PRIMARY_BORDER);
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

    /** 外部（如拖动预览）更新数值时使用，只移动手柄、不触发回调。 */
    void setValueSilently(float v) {
        value = clamp(v);
    }

    private void applyMouse(int mouseX) {
        float t = width <= 1 ? 0.0F : (mouseX - x - 2.0F) / (float) Math.max(1, width - 5);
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
