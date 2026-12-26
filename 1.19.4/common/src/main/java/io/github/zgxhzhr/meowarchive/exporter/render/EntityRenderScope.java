package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;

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
        target = new OffscreenTarget(size);
    }

    @Override
    public void close() {
        // 成功路径已在读回前 endBatch。渲染失败时丢弃未完成的批次，不重放出错的绘制。
        try {
            buffers.discardBatch();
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
