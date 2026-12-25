package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.command.ExportCommand;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;

public final class MeowArchiveExporter implements ModInitializer, ClientModInitializer {

    @Override
    public void onInitialize() {
        ModItems.register();
        ModCreativeTabs.register();
    }

    @Override
    public void onInitializeClient() {
        ExporterLog.LOG.info("Meow Archive Exporter client init: gameDir={}",
                io.github.zgxhzhr.meowarchive.exporter.platform.Services.PLATFORM.gameDir());
        ExporterConfig.load();
        // 虚空实体拍照后端：与其它加载器共用 common 实现，这里只转发 Fabric 的事件
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        ClientTickEvents.START_CLIENT_TICK.register(client -> SingleEntityPicker.tick());
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ExportService.get().tick();
            AutoExport.tick();
            VoidEntityCapture.INSTANCE.onClientTick();
            io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().tick();
            io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get().tick();
            FabricRecipeExport.onClientTick(client);
        });
        WorldRenderEvents.BEFORE_ENTITIES.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.BEFORE_ENTITIES));
        WorldRenderEvents.AFTER_ENTITIES.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.AFTER_ENTITIES));
        WorldRenderEvents.LAST.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.AFTER_LEVEL));
        WorldRenderEvents.AFTER_TRANSLUCENT.register(context -> {
            if (!io.github.zgxhzhr.meowarchive.exporter.SelectionMode.isActive()) {
                return;
            }
            var mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.screen != null) {
                return;
            }
            var consumers = context.consumers();
            if (consumers == null) {
                return;
            }
            io.github.zgxhzhr.meowarchive.exporter.SelectionMode.renderWorld(
                    context.matrixStack(), consumers, context.camera().getPosition());
            if (consumers instanceof net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers) {
                buffers.endBatch(net.minecraft.client.renderer.RenderType.lines());
            }
        });
        HudRenderCallback.EVENT.register((graphics, tickDelta) -> {
            ExportService.get().onHudRender(graphics);
            io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get()
                    .onHudRender(graphics);
            io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get()
                    .onHudRender(graphics);
            io.github.zgxhzhr.meowarchive.exporter.SelectionMode.render(graphics);
            FabricRecipeExport.onHudRender(graphics);
        });
        ExportCommand.register();
        ExporterLog.LOG.info("Meow Archive Exporter ready");
    }
}
