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
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

public final class MeowArchiveExporter implements ModInitializer, ClientModInitializer {

    @Override
    public void onInitialize() {
        ModItems.register();
        ModCreativeTabs.register();
        CreativeModeTabEvents.modifyOutputEvent(ModCreativeTabs.MAIN)
                .register(output -> output.accept(new ItemStack(ModItems.MIAO_WU_JI)));
    }

    @Override
    public void onInitializeClient() {
        ExporterConfig.load();
        ClientTickEvents.START_CLIENT_TICK.register(client -> SingleEntityPicker.tick());
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ExportService.get().tick();
            AutoExport.tick();
            VoidEntityCapture.INSTANCE.onClientTick();
            io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().tick();
            io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get().tick();
            FabricRecipeExport.onClientTick(client);
        });
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        LevelRenderEvents.END_MAIN.register(context -> VoidEntityCapture.INSTANCE.onLevelRendered());
        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath(ModItems.MOD_ID, "export_hud"),
                (graphics, deltaTracker) -> {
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
