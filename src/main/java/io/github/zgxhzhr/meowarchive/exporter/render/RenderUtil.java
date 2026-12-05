package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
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
        Minecraft mc = Minecraft.getMinecraft();
        mc.getFramebuffer().bindFramebuffer(true);

        ScaledResolution sr = new ScaledResolution(mc);
        GlStateManager.matrixMode(GL11.GL_PROJECTION);
        GlStateManager.loadIdentity();
        GlStateManager.ortho(0.0D, sr.getScaledWidth(), sr.getScaledHeight(), 0.0D, 1000.0D, 3000.0D);
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.loadIdentity();
        GlStateManager.translate(0.0F, 0.0F, -2000.0F);

        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.enableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.depthMask(true);
        GlStateManager.colorMask(true, true, true, true);
        GlStateManager.disableDepth();
        GlStateManager.bindTexture(0);
    }

    /**
     * 复位共享的 Tessellator/BufferBuilder。渲染器中途抛异常时可能停在
     * “正在构建”状态，之后任何绘制都会抛 Already building；部分模组渲染器
     * 也会往共享缓冲写入几何却不 draw，残留内容会被下一次离屏绘制一起读走。
     * 1.12.2 没有公开的 isDrawing 查询/丢弃接口，只能反射清掉这个标志。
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
