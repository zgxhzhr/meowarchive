package io.github.zgxhzhr.meowarchive.exporter.render;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** 由客户端 tick 推进实体同步，出图由 HUD 中的导出队列触发。 */
public final class VoidCaptureEvents {

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        VoidEntityCapture.INSTANCE.onClientTick();
    }
}
