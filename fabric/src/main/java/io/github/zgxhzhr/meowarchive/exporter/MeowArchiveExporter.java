package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.client.command.v1.ClientCommandManager;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Minecraft;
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
        FabricItemGroupBuilder.create(new ResourceLocation(ModItems.MOD_ID, "main"))
                .icon(() -> ModItems.createStack())
                .appendItems(stacks -> stacks.add(ModItems.createStack()))
                .build();
        ClientTickEvents.START_CLIENT_TICK.register(client -> SingleEntityPicker.tick());
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ExportService.get().tick();
            FabricRecipeExport.tick();
            AutoExport.tick();
            VoidEntityCapture.INSTANCE.onClientTick();
        });
        WorldRenderEvents.BEFORE_ENTITIES.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.BEFORE_ENTITIES));
        WorldRenderEvents.AFTER_ENTITIES.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.AFTER_ENTITIES));
        WorldRenderEvents.LAST.register(context ->
                VoidEntityCapture.INSTANCE.onRenderStage(VoidEntityCapture.Stage.AFTER_LEVEL));
        HudRenderCallback.EVENT.register((pose, tickDelta) -> {
            ExportService.get().onHudRender(pose);
            // 配方导出必须在帧内渲染，逐帧推进
            FabricRecipeExport.render(pose);
        });
        ClientCommandManager.DISPATCHER.register(ClientCommandManager.literal("meowarchive")
                .executes(context -> {
                    Minecraft.getInstance().setScreen(new ExporterScreen());
                    return 1;
                })
                .then(ClientCommandManager.literal("entity").executes(context -> {
                    Minecraft.getInstance().execute(SingleEntityPicker::openForCrosshair);
                    return 1;
                })));
        ExporterLog.LOG.info("Meow Archive Exporter ready");
    }
}
