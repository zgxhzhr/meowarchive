package io.github.zgxhzhr.meowarchive.exporter.command;

import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;

/**
 * /meowarchive 与 /meowarchive entity。
 *
 * <p>1.15.2 的 Fabric API 还没有客户端命令接口（ClientCommandManager 从 1.16 起才提供），
 * 这里注册到集成服务器；命令在服务器线程执行，打开界面切回客户端线程。
 * 单人游戏需要开启作弊，多人服务器不会注册本模组的命令。
 */
public final class ExportCommand {
    private ExportCommand() {
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, dedicated) ->
                dispatcher.register(Commands.literal("meowarchive")
                        .executes(context -> {
                            Minecraft.getInstance().execute(
                                    () -> Minecraft.getInstance().setScreen(new ExporterScreen()));
                            return 1;
                        })
                        .then(Commands.literal("entity").executes(context -> {
                            Minecraft.getInstance().execute(SingleEntityPicker::openForCrosshair);
                            return 1;
                        }))));
    }
}
