package io.github.zgxhzhr.meowarchive.exporter.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService;
import net.minecraft.client.Minecraft;
import net.minecraft.command.CommandSource;
import net.minecraft.command.Commands;
import net.minecraft.util.text.TextComponentString;

/**
 * 命令 /meowarchive：打开导出界面；/meowarchive entity：对准实体打开单实体渲染界面；
 * /meowarchive selection：进入选区模式；/meowarchive structure [biome|dimension] <命名空间>：直接导出结构/群系/维度。
 * 1.13 使用 Brigadier，命令注册在集成服务器上。
 */
public final class CommandMeowArchive {

    private CommandMeowArchive() {
    }

    public static void register(CommandDispatcher<CommandSource> dispatcher) {
        dispatcher.register(Commands.literal("meowarchive").executes(context -> {
            CommandSource source = context.getSource();
            if (Minecraft.getInstance().player == null) {
                source.sendErrorMessage(new TextComponentString("请先进入一个世界"));
                return 0;
            }
            Minecraft.getInstance().addScheduledTask(() ->
                    Minecraft.getInstance().displayGuiScreen(new ExporterScreen()));
            return 1;
        }).then(Commands.literal("entity").executes(context -> {
            CommandSource source = context.getSource();
            if (Minecraft.getInstance().player == null) {
                source.sendErrorMessage(new TextComponentString("请先进入一个世界"));
                return 0;
            }
            Minecraft.getInstance().addScheduledTask(SingleEntityPicker::openForCrosshair);
            return 1;
        })).then(Commands.literal("selection").executes(context -> {
            CommandSource source = context.getSource();
            if (Minecraft.getInstance().player == null) {
                source.sendErrorMessage(new TextComponentString("请先进入一个世界"));
                return 0;
            }
            Minecraft.getInstance().addScheduledTask(() -> {
                SelectionMode.begin();
                Minecraft.getInstance().displayGuiScreen(null);
            });
            return 1;
        })).then(Commands.literal("structure").executes(context -> {
            context.getSource().sendErrorMessage(new TextComponentString(
                    "用法：/meowarchive structure [biome|dimension] <命名空间>"));
            return 0;
        }).then(Commands.literal("biome").then(Commands.argument("namespace", StringArgumentType.word())
                .executes(context -> startExport(context.getSource(),
                        StructureExportService.Job.BIOME,
                        StringArgumentType.getString(context, "namespace")))))
                .then(Commands.literal("dimension").then(Commands.argument("namespace", StringArgumentType.word())
                        .executes(context -> startExport(context.getSource(),
                                StructureExportService.Job.DIMENSION,
                                StringArgumentType.getString(context, "namespace")))))
                .then(Commands.argument("namespace", StringArgumentType.word())
                        .executes(context -> startExport(context.getSource(),
                                StructureExportService.Job.STRUCTURE,
                                StringArgumentType.getString(context, "namespace"))))));
    }

    /** 在主线程启动结构/群系/维度导出，并把启动结果回给命令源。 */
    private static int startExport(CommandSource source, StructureExportService.Job job, String ns) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            source.sendErrorMessage(new TextComponentString("请先进入一个世界"));
            return 0;
        }
        mc.addScheduledTask(() -> {
            String error = StructureExportService.get().start(job, ns);
            source.sendFeedback(new TextComponentString(error == null
                    ? "已开始" + job.label + "导出：" + ns : error), false);
        });
        return 1;
    }
}
