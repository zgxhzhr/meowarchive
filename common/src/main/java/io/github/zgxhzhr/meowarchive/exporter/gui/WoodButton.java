package io.github.zgxhzhr.meowarchive.exporter.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

/**
 * 按钮：白底 + 靛蓝描边 + 深色字（无阴影），可选在左侧带一个手绘复选框。
 */
class WoodButton extends AbstractButton {

    private final Runnable action;
    private boolean checkBox;
    private boolean checked;

    WoodButton(int x, int y, int width, int height, Component message, Runnable action) {
        super(x, y, width, height, message);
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

    @Override
    public void onPress() {
        this.action.run();
    }

    @Override
    public void renderButton(PoseStack pose, int mouseX, int mouseY, float partialTick) {
        GuiGraphics graphics = new GuiGraphics(pose, 0, 0);
        boolean hovered = isHovered() || isFocused();
        MeowArchiveStyle.box(graphics, x, y, width, height, 3,
                hovered ? MeowArchiveStyle.BUTTON_BG_HOVER : MeowArchiveStyle.BUTTON_BG,
                hovered ? MeowArchiveStyle.ACCENT_SOFT : MeowArchiveStyle.BUTTON_BORDER);

        Font font = Minecraft.getInstance().font;
        int color = active ? MeowArchiveStyle.TEXT_COLOR : MeowArchiveStyle.SUBTEXT_COLOR;
        if (checkBox && checked) {
            color = MeowArchiveStyle.ACCENT;
        }
        int textLeft = x;
        int textRight = x + width;
        if (checkBox) {
            int size = MeowArchiveStyle.checkSize();
            MeowArchiveStyle.checkBox(graphics, x + 5, y + (height - size) / 2, checked);
            textLeft += 5 + size + 4;
        }
        int textWidth = font.width(getMessage());
        int tx = textLeft + (textRight - textLeft - textWidth) / 2;
        int ty = y + (height - 8) / 2;
        graphics.drawString(font, getMessage().getString(), tx, ty, color, false);
    }

    @Override
    public void updateNarration(NarrationElementOutput output) {
        this.defaultButtonNarrationText(output);
    }
}
