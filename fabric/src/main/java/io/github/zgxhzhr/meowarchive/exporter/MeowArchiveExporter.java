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
import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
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
        // 虚空实体拍照后端：与其它加载器共用 common 实现，这里只转发 Fabric 的事件
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        ExportCommand.register();
        FabricItemGroupBuilder.create(new ResourceLocation(ModItems.MOD_ID, "main"))
                .icon(() -> ModItems.createStack())
                .appendItems(stacks -> stacks.add(ModItems.createStack()))
                .build();
        // 中键拾取必须在原版处理按键之前判断，因此放在 START 阶段；
        // 导出服务与自动导出沿用原来的 END 阶段。
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            SingleEntityPicker.tick();
            ExportService.get().tick();
            io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().tick();
            io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get().tick();
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            AutoExport.tick();
            VoidEntityCapture.INSTANCE.onClientTick();
        });
        WorldRenderEvents.BEFORE_ENTITIES.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.BEFORE_ENTITIES));
        WorldRenderEvents.AFTER_ENTITIES.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.AFTER_ENTITIES));
        WorldRenderEvents.LAST.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.AFTER_LEVEL,
                        context.matrixStack(), context.tickDelta()));
        WorldRenderEvents.AFTER_TRANSLUCENT.register(context -> {
            if (!io.github.zgxhzhr.meowarchive.exporter.SelectionMode.isActive()) {
                return;
            }
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.screen != null) {
                return;
            }
            net.minecraft.client.renderer.MultiBufferSource consumers = context.consumers();
            if (consumers == null) {
                return;
            }
            io.github.zgxhzhr.meowarchive.exporter.SelectionMode.renderWorld(
                    context.matrixStack(), consumers, context.camera().getPosition());
            if (consumers instanceof net.minecraft.client.renderer.MultiBufferSource.BufferSource) {
                ((net.minecraft.client.renderer.MultiBufferSource.BufferSource) consumers)
                        .endBatch(net.minecraft.client.renderer.RenderType.lines());
            }
        });
        HudRenderCallback.EVENT.register((pose, tickDelta) -> {
            ExportService.get().onHudRender(pose);
            io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().onHudRender(pose);
            io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get().onHudRender(pose);
            SelectionMode.render(pose);
        });
        ExporterLog.LOG.info("Meow Archive Exporter ready");
    }
}
