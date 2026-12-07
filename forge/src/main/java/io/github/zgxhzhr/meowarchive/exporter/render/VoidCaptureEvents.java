package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 把 Forge 的客户端 tick / 世界渲染阶段转发给 common 的虚空拍照实现，
 * 使拍照逻辑本身与加载器无关（Fabric 侧有对应的转发）。
 */
public final class VoidCaptureEvents {

    @SubscribeEvent
    public void onRenderStage(RenderLevelStageEvent event) {
        VoidEntityCapture.Stage stage;
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            stage = VoidEntityCapture.Stage.BEFORE_ENTITIES;
        } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            stage = VoidEntityCapture.Stage.AFTER_ENTITIES;
        } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_WEATHER) {
            // 1.19.4 的 Forge 阶段表没有 AFTER_LEVEL，AFTER_WEATHER 是最后一个世界阶段
            stage = VoidEntityCapture.Stage.AFTER_LEVEL;
        } else {
            return;
        }
        VoidEntityCapture.INSTANCE.onRenderStage(stage);
    }
}
