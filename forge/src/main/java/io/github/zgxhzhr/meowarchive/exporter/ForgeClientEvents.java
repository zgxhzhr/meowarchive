package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.ClientChatEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

public final class ForgeClientEvents {
    private ForgeClientEvents() {
    }

    public static void register(IEventBus bus) {
        bus.addListener(ForgeClientEvents::clientSetup);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::clientTick);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::renderGui);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::renderWorldLast);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::clientChat);
        // 虚空实体拍照后端：安装后实体图标导出走游戏内完整渲染
        EntityCapture.install(VoidEntityCapture.INSTANCE);
    }

    private static void clientSetup(FMLClientSetupEvent event) {
        ExporterConfig.load();
        ExporterLog.LOG.info("Meow Archive Exporter ready (Forge)");
    }

    private static void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            SingleEntityPicker.tick();
            return;
        }
        ExportService.get().tick();
        AutoExport.tick();
        VoidEntityCapture.INSTANCE.onClientTick();
    }

    /**
     * 1.15.2 的 Forge 只有 RenderWorldLastEvent。common 里的兜底路径会在这个阶段
     * 清屏并手动重绘目标实体，再读回帧缓冲。
     */
    private static void renderWorldLast(RenderWorldLastEvent event) {
        VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.AFTER_LEVEL,
                event.getMatrixStack(), event.getPartialTicks());
    }

    private static void renderGui(RenderGameOverlayEvent.Post event) {
        // 1.18.2 只有 RenderGameOverlayEvent，逐个元素触发；只在 ALL 阶段画一次
        if (event.getType() != RenderGameOverlayEvent.ElementType.ALL) {
            return;
        }
        ExportService.get().onHudRender();
    }

    /**
     * 1.15.2 的 Forge 没有客户端命令注册事件，也没有客户端命令系统，
     * 拦截客户端聊天在发送前截获 /meowarchive。
     */
    private static void clientChat(ClientChatEvent event) {
        String text = event.getMessage().trim();
        if ("/meowarchive".equals(text)) {
            event.setCanceled(true);
            Minecraft.getInstance().execute(
                    () -> Minecraft.getInstance().setScreen(new ExporterScreen()));
        } else if ("/meowarchive entity".equals(text)) {
            event.setCanceled(true);
            Minecraft.getInstance().execute(SingleEntityPicker::openForCrosshair);
        }
    }
}
