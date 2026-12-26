package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;

/**
 * 离屏渲染后的状态复位：重新绑定主帧缓冲，并把投影、颜色、混合等恢复成 HUD 阶段的样子，
 * 否则后续 HUD 元素会画到错误的位置或带着上一轮的深度/纹理状态。
 */
final class RenderUtil {

    private RenderUtil() {
    }

    static void restoreGuiState() {
        Minecraft mc = Minecraft.getInstance();
        mc.getFramebuffer().bindFramebuffer(true);

        GlStateManager.matrixMode(GL11.GL_PROJECTION);
        GlStateManager.loadIdentity();
        GlStateManager.ortho(0.0D, mc.mainWindow.getScaledWidth(), mc.mainWindow.getScaledHeight(), 0.0D,
                1000.0D, 3000.0D);
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.loadIdentity();
        GlStateManager.translatef(0.0F, 0.0F, -2000.0F);

        GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.enableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.enableBlend();
        GlStateManager.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.disableDepthTest();
        GlStateManager.bindTexture(0);
    }

    /**
     * 复位共享的 Tessellator/BufferBuilder。渲染器中途抛异常时可能停在
     * “正在构建”状态，之后任何绘制都会抛 Already building；渲染器异常时也要丢弃未提交的绘制，
     * 避免残留几何被下一次离屏绘制读走。
     */
    static void resetTessellator() {
        try {
            BufferBuilder builder = Tessellator.getInstance().getBuffer();
            builder.reset();
            // 开发环境是 MCP 名，生产环境被重混淆成 SRG 名，两个都要试
            for (String name : new String[]{"isDrawing", "field_179010_r"}) {
                try {
                    Field drawing = BufferBuilder.class.getDeclaredField(name);
                    drawing.setAccessible(true);
                    drawing.setBoolean(builder, false);
                    break;
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
