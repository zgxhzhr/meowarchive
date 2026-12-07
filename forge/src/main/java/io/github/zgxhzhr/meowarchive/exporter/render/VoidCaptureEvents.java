package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 1.16.5 的 Forge 没有“实体渲染后”的阶段事件，只有 RenderWorldLastEvent。
 * 这里把该阶段转发给 common 的虚空拍照实现，由它清屏后手动补画目标实体再读帧。
 */
public final class VoidCaptureEvents {

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.AFTER_LEVEL,
                event.getMatrixStack(), event.getPartialTicks());
    }
}
