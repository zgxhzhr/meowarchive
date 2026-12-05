package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;

public final class NeoForgeClientEvents {
    private NeoForgeClientEvents() {
    }

    public static void register(IEventBus bus) {
        // 虚空实体拍照后端：安装后实体图标导出走游戏内完整渲染
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        bus.addListener(NeoForgeClientEvents::clientSetup);
        bus.addListener(NeoForgeClientEvents::registerGuiLayers);
        NeoForge.EVENT_BUS.addListener(NeoForgeClientEvents::clientTickPre);
        NeoForge.EVENT_BUS.addListener(NeoForgeClientEvents::clientTick);
        NeoForge.EVENT_BUS.addListener(NeoForgeClientEvents::renderLevelStage);
        NeoForge.EVENT_BUS.addListener(NeoForgeClientEvents::registerClientCommands);
    }

    private static void clientSetup(FMLClientSetupEvent event) {
        ExporterConfig.load();
        ExporterLog.LOG.info("Meow Archive Exporter ready (NeoForge)");
    }

    private static void registerGuiLayers(RegisterGuiLayersEvent event) {
        // HUD 分层绘制：追加一层用于推进导出任务
        event.registerAboveAll(
                new ResourceLocation("meowarchive", "export_hud"),
                (graphics, partialTick) -> ExportService.get().onHudRender(graphics));
    }

    /** 必须早于原版处理选取方块，才能吞掉中键点击。 */
    private static void clientTickPre(ClientTickEvent.Pre event) {
        SingleEntityPicker.tick();
    }

    private static void clientTick(ClientTickEvent.Post event) {
        ExportService.get().tick();
        AutoExport.tick();
        VoidEntityCapture.INSTANCE.onClientTick();
    }

    /** 把世界渲染阶段转发给虚空拍照实现（AFTER_SKY / AFTER_ENTITIES / AFTER_LEVEL）。 */
    private static void renderLevelStage(RenderLevelStageEvent event) {
        VoidEntityCapture.Stage stage;
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            stage = VoidEntityCapture.Stage.BEFORE_ENTITIES;
        } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            stage = VoidEntityCapture.Stage.AFTER_ENTITIES;
        } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            stage = VoidEntityCapture.Stage.AFTER_LEVEL;
        } else {
            return;
        }
        VoidEntityCapture.INSTANCE.onRenderStage(stage);
    }

    private static void registerClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("meowarchive").executes(context -> {
            Minecraft.getInstance().setScreen(new ExporterScreen());
            return 1;
        }).then(Commands.literal("entity").executes(context -> {
            Minecraft.getInstance().execute(SingleEntityPicker::openForCrosshair);
            return 1;
        })));
    }
}
