package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.command.ExportCommand;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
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
        ExportCommand.register();
        FabricItemGroupBuilder.create(new ResourceLocation(ModItems.MOD_ID, "main"))
                .icon(() -> new ItemStack(ModItems.MIAO_WU_JI))
                .appendItems(stacks -> stacks.add(new ItemStack(ModItems.MIAO_WU_JI)))
                .build();
        // 中键拾取必须在原版处理按键之前判断，因此放在 START 阶段；
        // 导出服务与自动导出沿用原来的 END 阶段。
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            SingleEntityPicker.tick();
            ExportService.get().tick();
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> AutoExport.tick());
        HudRenderCallback.EVENT.register((pose, tickDelta) -> ExportService.get().onHudRender(pose));
        ExporterLog.LOG.info("Meow Archive Exporter ready");
    }
}
