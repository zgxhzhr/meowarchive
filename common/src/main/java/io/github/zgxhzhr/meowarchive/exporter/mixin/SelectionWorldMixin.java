package io.github.zgxhzhr.meowarchive.exporter.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Forge 1.21.8 没有世界渲染阶段事件，在世界渲染（帧图执行完）之后直接补画
 * 选区模式的世界空间框线；Fabric / NeoForge 由各自的渲染事件负责，这里跳过。
 */
@Mixin(LevelRenderer.class)
public class SelectionWorldMixin {

    @Inject(method = "renderLevel", at = @At("TAIL"))
    private void meowarchive$renderSelection(GraphicsResourceAllocator allocator, DeltaTracker delta,
            boolean renderBlockOutline, Camera camera, Matrix4f projection, Matrix4f modelView,
            GpuBufferSlice fogBuffer, Vector4f fogColor, boolean renderBlockOutline2, CallbackInfo ci) {
        if (!"forge".equals(Services.PLATFORM.loaderName())) {
            return;
        }
        if (!SelectionMode.isActive()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) {
            return;
        }
        PoseStack pose = new PoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        SelectionMode.renderWorld(pose, buffers, mc.gameRenderer.getMainCamera().getPosition());
        buffers.endBatch(RenderType.lines());
    }
}
