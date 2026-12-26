package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/** 一次离屏绘制独占的资源，退出后恢复调用方的投影和着色。 */
final class EntityRenderScope implements AutoCloseable {
    private final Minecraft mc;
    private final boolean panoramic;
    private final Matrix4f projection = new Matrix4f(RenderSystem.getProjectionMatrix());
    private final VertexSorting sorting = RenderSystem.getVertexSorting();
    private final float[] color = RenderSystem.getShaderColor().clone();
    final OrderedBufferSource buffers = new OrderedBufferSource();
    final TextureTarget target;
    private ByteBuffer pixels;

    EntityRenderScope(Minecraft mc, int size) {
        this.mc = mc;
        panoramic = mc.gameRenderer.isPanoramicMode();
        target = new TextureTarget(size, size, true, Minecraft.ON_OSX);
    }

    ByteBuffer allocatePixels(int size) {
        if (pixels != null) throw new IllegalStateException("Pixel buffer already allocated");
        pixels = MemoryUtil.memAlloc(Math.multiplyExact(Math.multiplyExact(size, size), 4));
        return pixels;
    }

    @Override
    public void close() {
        // 成功路径已在读回前 endBatch。渲染失败时丢弃未完成的批次，不重放出错的绘制。
        try {
            buffers.discardBatch();
        } finally {
            try {
                if (pixels != null) MemoryUtil.memFree(pixels);
                target.destroyBuffers();
            } finally {
                mc.gameRenderer.setPanoramicMode(panoramic);
                mc.getMainRenderTarget().bindWrite(true);
                RenderSystem.setProjectionMatrix(projection, sorting);
                RenderSystem.setShaderColor(color[0], color[1], color[2], color[3]);
            }
        }
    }
}
