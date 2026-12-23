package io.github.zgxhzhr.meowarchive.exporter.gui;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiComponent;

/**
 * 1.15.2 没有 GuiGraphics / PoseStack，这里用固定管线提供等价的最小绘制封装：
 * 统一填充 / 字体 / 裁剪，缩放通过 RenderSystem 的矩阵栈实现。
 */
final class GuiGraphics {

    /** 极简 Pose 替身：只支持新版界面用到的压栈、等比缩放、出栈。 */
    static final class Pose {
        void pushPose() {
            GlStateManager.pushMatrix();
        }

        void scale(float x, float y, float z) {
            GlStateManager.scalef(x, y, z);
        }

        void popPose() {
            GlStateManager.popMatrix();
        }
    }

    private final Pose pose = new Pose();
    private final int guiWidth;
    private final int guiHeight;

    GuiGraphics(int guiWidth, int guiHeight) {
        this.guiWidth = guiWidth;
        this.guiHeight = guiHeight;
    }

    Pose pose() {
        return pose;
    }

    int guiWidth() {
        return guiWidth;
    }

    int guiHeight() {
        return guiHeight;
    }

    void fill(int x1, int y1, int x2, int y2, int color) {
        GuiComponent.fill(x1, y1, x2, y2, color);
    }

    void drawString(Font font, String text, int x, int y, int color, boolean shadow) {
        if (shadow) {
            font.drawShadow(text, x, y, color);
        } else {
            font.draw(text, x, y, color);
        }
    }

    void drawCenteredString(Font font, String text, int centerX, int y, int color) {
        font.drawShadow(text, centerX - font.width(text) / 2.0F, y, color);
    }

    void enableScissor(int x1, int y1, int x2, int y2) {
        MeowArchiveStyle.enableScissor(Minecraft.getInstance(), x1, y1, x2 - x1, y2 - y1);
    }

    void disableScissor() {
        MeowArchiveStyle.disableScissor();
    }
}
