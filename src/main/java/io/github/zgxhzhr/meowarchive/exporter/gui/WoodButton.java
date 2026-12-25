package io.github.zgxhzhr.meowarchive.exporter.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;

/**
 * 靛蓝按钮：白底 + 靛蓝描边 + 深色字（无阴影），可选在左侧带一个手绘复选框。
 */
class WoodButton extends GuiButton {

    private final Runnable action;
    private boolean checkBox;
    private boolean checked;

    WoodButton(int id, int x, int y, int width, int height, String text, Runnable action) {
        super(id, x, y, width, height, text);
        this.action = action;
    }

    WoodButton withCheckBox(boolean on) {
        this.checkBox = true;
        this.checked = on;
        return this;
    }

    void setChecked(boolean on) {
        this.checked = on;
    }

    void setMessage(String text) {
        this.displayString = text;
    }

    @Override
    public void drawButton(Minecraft mc, int mouseX, int mouseY) {
        if (!this.visible) {
            return;
        }
        boolean hovered = mouseX >= this.xPosition && mouseY >= this.yPosition
                && mouseX < this.xPosition + this.width && mouseY < this.yPosition + this.height;
        int fill = hovered ? MeowArchiveStyle.BUTTON_BG_HOVER : MeowArchiveStyle.BUTTON_BG;
        if (this.checkBox && this.checked) {
            fill = MeowArchiveStyle.CHECKED_BG;
        }
        int border = (hovered || (this.checkBox && this.checked))
                ? MeowArchiveStyle.ACCENT_SOFT : MeowArchiveStyle.BUTTON_BORDER;
        MeowArchiveStyle.box(this.xPosition, this.yPosition, this.width, this.height, 3, fill, border);

        int color = this.enabled ? MeowArchiveStyle.TEXT_COLOR : MeowArchiveStyle.MUTED_COLOR;
        if (this.checkBox && this.checked) {
            color = MeowArchiveStyle.ACCENT;
        }
        int textLeft = this.xPosition;
        int textRight = this.xPosition + this.width;
        if (this.checkBox) {
            int size = MeowArchiveStyle.checkSize();
            MeowArchiveStyle.checkBox(this.xPosition + 5,
                    this.yPosition + (this.height - size) / 2, this.checked);
            textLeft += 5 + size + 4;
        }
        String label = MeowArchiveStyle.clamp(mc.fontRendererObj, this.displayString,
                Math.max(4, textRight - textLeft - 4));
        int textWidth = mc.fontRendererObj.getStringWidth(label);
        int tx = textLeft + (textRight - textLeft - textWidth) / 2;
        int ty = this.yPosition + (this.height - 8) / 2;
        mc.fontRendererObj.drawString(label, tx, ty, color, false);
    }

    @Override
    public boolean mousePressed(Minecraft mc, int mouseX, int mouseY) {
        if (super.mousePressed(mc, mouseX, mouseY)) {
            if (this.action != null) {
                this.action.run();
            }
            return true;
        }
        return false;
    }
}
