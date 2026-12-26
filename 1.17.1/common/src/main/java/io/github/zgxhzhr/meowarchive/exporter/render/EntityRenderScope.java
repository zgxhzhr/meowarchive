package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Matrix4f;
import net.minecraft.client.Minecraft;

/** 一次离屏绘制独占的资源，退出后恢复调用方的投影和着色。 */
final class EntityRenderScope implements AutoCloseable {
    private final Minecraft mc;
    private final boolean panoramic;
    private final Matrix4f projection = new Matrix4f(RenderSystem.getProjectionMatrix());
    private final float[] color = RenderSystem.getShaderColor().clone();
    final OrderedBufferSource buffers = new OrderedBufferSource();
    final OffscreenTarget target;

    EntityRenderScope(Minecraft mc, int size) {
        this.mc = mc;
        panoramic = mc.gameRenderer.isPanoramicMode();
        // 上一轮可能还有未提交的批次，先冲到当前主目标，避免串进本次离屏纹理
        try {
            mc.renderBuffers().bufferSource().endBatch();
        } catch (Throwable ignored) {
        }
        target = new OffscreenTarget(size);
        target.begin();
    }

    @Override
    public void close() {
        // 渲染失败时丢弃未完成的批次，不重放出错的绘制。
        try {
            try {
                buffers.discardBatch();
            } catch (Throwable ignored) {
            }
        } finally {
            try {
                target.close();
            } finally {
                mc.gameRenderer.setPanoramicMode(panoramic);
                mc.getMainRenderTarget().bindWrite(true);
                RenderSystem.setProjectionMatrix(projection);
                RenderSystem.setShaderColor(color[0], color[1], color[2], color[3]);
            }
        }
    }
}
