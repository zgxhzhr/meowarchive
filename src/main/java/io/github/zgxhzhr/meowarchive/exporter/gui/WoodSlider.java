package io.github.zgxhzhr.meowarchive.exporter.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;

import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 靛蓝滑条：上行标签+数值，下行轨道+手柄。拖动时实时回调。
 * 1.12.2 的界面没有 PoseStack，字体直接收 String，绘制走固定管线。
 */
class WoodSlider extends GuiButton {

    private final float min;
    private final float max;
    private final Function<Float, String> format;
    private final Consumer<Float> onChange;
    private float value;
    private boolean dragging;

    WoodSlider(int id, int x, int y, int width, String label, float min, float max, float value,
               Function<Float, String> format, Consumer<Float> onChange) {
        super(id, x, y, width, 22, label);
        this.min = min;
        this.max = max;
        this.value = clamp(value);
        this.format = format;
        this.onChange = onChange;
    }

    @Override
    public void drawButton(Minecraft mc, int mouseX, int mouseY, float partialTicks) {
        if (!this.visible) {
            return;
        }
        mc.fontRenderer.drawString(MeowArchiveStyle.clamp(mc.fontRenderer, this.displayString,
                Math.max(4, width - 36)), this.x, this.y, MeowArchiveStyle.TEXT_COLOR, false);
        String text = format.apply(value);
        mc.fontRenderer.drawString(text, this.x + width - mc.fontRenderer.getStringWidth(text),
                this.y, MeowArchiveStyle.SUBTEXT_COLOR, false);

        int trackY = this.y + 12;
        int trackH = 6;
        int trackW = width;
        MeowArchiveStyle.box(this.x, trackY, trackW, trackH, 2,
                MeowArchiveStyle.TRACK_BG, MeowArchiveStyle.TRACK_BORDER);
        float t = (value - min) / (max - min);
        int handleX = this.x + Math.round(t * (trackW - 1));
        MeowArchiveStyle.fill(this.x + 1, trackY + 1, handleX + 1, trackY + trackH - 1,
                MeowArchiveStyle.ACCENT);
        boolean hovered = MeowArchiveStyle.inRect(this.x, this.y, width, height, mouseX, mouseY);
        MeowArchiveStyle.box(handleX - 2, trackY - 2, 5, trackH + 4, 2,
                hovered || dragging ? MeowArchiveStyle.PRIMARY_BG_HOVER : MeowArchiveStyle.ACCENT,
                MeowArchiveStyle.PRIMARY_BORDER);
    }

    @Override
    public boolean mousePressed(Minecraft mc, int mouseX, int mouseY) {
        if (this.enabled && this.visible
                && MeowArchiveStyle.inRect(this.x, this.y, width, height, mouseX, mouseY)) {
            dragging = true;
            applyMouse(mouseX);
            return true;
        }
        return false;
    }

    /** 由界面的 mouseClickMove 转发，拖动时实时更新。 */
    boolean mouseDragged(int mouseX) {
        if (dragging) {
            applyMouse(mouseX);
            return true;
        }
        return false;
    }

    @Override
    public void mouseReleased(int mouseX, int mouseY) {
        dragging = false;
    }

    private void applyMouse(int mouseX) {
        double t = width <= 1 ? 0.0 : (mouseX - this.x) / (width - 1.0);
        t = Math.max(0.0, Math.min(1.0, t));
        float next = clamp((float) (min + (max - min) * t));
        if (next != value) {
            value = next;
            onChange.accept(value);
        }
    }

    /** 外部（如拖动预览）更新数值时使用，只移动手柄、不触发回调。 */
    void setValueSilently(float v) {
        value = clamp(v);
    }

    private float clamp(float v) {
        return Math.max(min, Math.min(max, v));
    }
}
