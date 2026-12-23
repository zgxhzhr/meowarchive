package io.github.zgxhzhr.meowarchive.exporter.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.network.chat.Component;

/**
 * 1.17.1 没有原版的 GuiGraphics，这里做一个等价的最小绘制封装：
 * 把 PoseStack + 字体 / 填充 / 裁剪接口统一起来，供新版界面代码复用。
 */
final class GuiGraphics {
    private final PoseStack pose;
    private final int guiWidth;
    private final int guiHeight;

    GuiGraphics(PoseStack pose, int guiWidth, int guiHeight) {
        this.pose = pose;
        this.guiWidth = guiWidth;
        this.guiHeight = guiHeight;
    }

    PoseStack pose() {
        return pose;
    }

    int guiWidth() {
        return guiWidth;
    }

    int guiHeight() {
        return guiHeight;
    }

    void fill(int x1, int y1, int x2, int y2, int color) {
        GuiComponent.fill(pose, x1, y1, x2, y2, color);
    }

    void drawString(Font font, String text, int x, int y, int color, boolean shadow) {
        if (shadow) {
            font.drawShadow(pose, text, x, y, color);
        } else {
            font.draw(pose, text, x, y, color);
        }
    }

    void drawCenteredString(Font font, String text, int centerX, int y, int color) {
        font.drawShadow(pose, text, centerX - font.width(text) / 2.0F, y, color);
    }

    void drawCenteredString(Font font, Component text, int centerX, int y, int color) {
        drawCenteredString(font, text.getString(), centerX, y, color);
    }

    void enableScissor(int x1, int y1, int x2, int y2) {
        MeowArchiveStyle.enableScissor(Minecraft.getInstance(), x1, y1, x2 - x1, y2 - y1);
    }

    void disableScissor() {
        MeowArchiveStyle.disableScissor();
    }
}
