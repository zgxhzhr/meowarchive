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
import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

public final class MeowArchiveExporter implements ModInitializer, ClientModInitializer {

    @Override
    public void onInitialize() {
        ModItems.register();
    }

    @Override
    public void onInitializeClient() {
        ExporterConfig.load();
        // 虚空实体拍照后端：与 Forge 共用 common 实现，这里只转发 Fabric 的事件
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        FabricItemGroup.builder(new ResourceLocation(ModItems.MOD_ID, "main"))
                .title(Component.translatable("itemGroup.meowarchive.main"))
                .icon(() -> ModItems.createStack())
                .displayItems((features, output, hasPermissions) -> output.accept(ModItems.createStack()))
                .build();
        ClientTickEvents.START_CLIENT_TICK.register(client -> SingleEntityPicker.tick());
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ExportService.get().tick();
            FabricRecipeExport.tick();
            AutoExport.tick();
            VoidEntityCapture.INSTANCE.onClientTick();
            io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().tick();
            io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get().tick();
        });
        WorldRenderEvents.BEFORE_ENTITIES.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.BEFORE_ENTITIES));
        WorldRenderEvents.AFTER_ENTITIES.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.AFTER_ENTITIES));
        WorldRenderEvents.LAST.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.AFTER_LEVEL));
        WorldRenderEvents.AFTER_TRANSLUCENT.register(context -> {
            if (!SelectionMode.isActive()) {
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
            SelectionMode.renderWorld(context.matrixStack(), consumers, context.camera().getPosition());
            if (consumers instanceof net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers) {
                buffers.endBatch(net.minecraft.client.renderer.RenderType.lines());
            }
        });
        HudRenderCallback.EVENT.register((pose, tickDelta) -> {
            ExportService.get().onHudRender(pose);
            io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get()
                    .onHudRender(pose);
            io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get()
                    .onHudRender(pose);
            io.github.zgxhzhr.meowarchive.exporter.SelectionMode.render(pose);
            // 配方导出必须在帧内渲染，逐帧推进
            FabricRecipeExport.render(pose);
        });
        ExportCommand.register();
        ExporterLog.LOG.info("Meow Archive Exporter ready");
    }
}
