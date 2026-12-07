package io.github.zgxhzhr.meowarchive.exporter;

import com.mojang.blaze3d.framegraph.FramePass;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.state.LevelRenderState;
import net.minecraft.commands.Commands;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.FramePassManager;
import net.minecraftforge.client.event.AddFramePassEvent;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.bus.BusGroup;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

public final class ForgeClientEvents {
    private ForgeClientEvents() {
    }

    public static void register(BusGroup bus) {
        // 虚空实体拍照后端：安装后实体图标导出走游戏内完整渲染
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        FMLClientSetupEvent.getBus(bus).addListener(ForgeClientEvents::clientSetup);
        AddGuiOverlayLayersEvent.BUS.addListener(ForgeClientEvents::addOverlayLayers);
        TickEvent.ClientTickEvent.Pre.BUS.addListener(event -> SingleEntityPicker.tick());
        TickEvent.ClientTickEvent.Post.BUS.addListener(event -> {
            ExportService.get().tick();
            AutoExport.tick();
            VoidEntityCapture.INSTANCE.onClientTick();
        });
        AddFramePassEvent.BUS.addListener(ForgeClientEvents::addFramePass);
        RegisterClientCommandsEvent.BUS.addListener(ForgeClientEvents::registerClientCommands);
    }

    /**
     * Forge 1.21.10 的世界渲染由帧图（FrameGraph）编排。这里追加一个只做读回的 pass，
     * 依赖主目标以确保在所有原版 pass 之后执行，把“世界画面已完成”转发给拍照实现。
     */
    private static void addFramePass(AddFramePassEvent event) {
        event.addPass(ResourceLocation.fromNamespaceAndPath(ModItems.MOD_ID, "void_capture"),
                new FramePassManager.PassDefinition() {
                    @Override
                    public void targets(LevelTargetBundle targets, FramePass pass) {
                        pass.reads(targets.main);
                    }

                    @Override
                    public void executes(LevelRenderState state) {
                        VoidEntityCapture.INSTANCE.onLevelRendered();
                    }
                });
    }

    private static void clientSetup(FMLClientSetupEvent event) {
        ExporterConfig.load();
        ExporterLog.LOG.info("Meow Archive Exporter ready (Forge)");
    }

    private static void addOverlayLayers(AddGuiOverlayLayersEvent event) {
        // HUD 是分层绘制，追加一层用于推进导出任务
        event.getLayeredDraw().add(
                ResourceLocation.fromNamespaceAndPath(ModItems.MOD_ID, "export_hud"),
                (graphics, deltaTracker) -> ExportService.get().onHudRender(graphics));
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
