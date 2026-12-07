package io.github.zgxhzhr.meowarchive.exporter.command;

import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import net.fabricmc.fabric.api.client.command.v1.ClientCommandManager;
import net.minecraft.client.Minecraft;

/**
 * 客户端指令：/meowarchive 打开导出界面，/meowarchive entity 对准实体打开单实体渲染界面。
 */
public final class ExportCommand {
    private ExportCommand() {
    }

    public static void register() {
        ClientCommandManager.DISPATCHER.register(ClientCommandManager.literal("meowarchive")
                .executes(context -> {
                    Minecraft.getInstance().execute(
                            () -> Minecraft.getInstance().setScreen(new ExporterScreen()));
                    return 1;
                })
                .then(ClientCommandManager.literal("entity").executes(context -> {
                    Minecraft.getInstance().execute(SingleEntityPicker::openForCrosshair);
                    return 1;
                })));
    }
}
