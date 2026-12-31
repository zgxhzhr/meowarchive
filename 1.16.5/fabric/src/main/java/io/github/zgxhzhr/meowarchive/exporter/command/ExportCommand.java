package io.github.zgxhzhr.meowarchive.exporter.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import net.fabricmc.fabric.api.client.command.v1.ClientCommandManager;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.TextComponent;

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
                }))
                .then(ClientCommandManager.literal("structure")
                        .then(ClientCommandManager.argument("namespace",
                                        com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(context -> {
                                    String ns = com.mojang.brigadier.arguments.StringArgumentType
                                            .getString(context, "namespace");
                                    String err = io.github.zgxhzhr.meowarchive.exporter.structure
                                            .StructureExportService.get().start(ns);
                                    if (err != null) {
                                        context.getSource().sendError(new TextComponent(err));
                                        return 0;
                                    }
                                    context.getSource().sendFeedback(
                                            new TextComponent("已开始结构导出：" + ns));
                                    return 1;
                                })))
                // 指定单个群系 / 维度导出：/meowarchive biome|dimension <namespace:path>
                .then(ClientCommandManager.literal("biome")
                        .then(ClientCommandManager.argument("id", StringArgumentType.word())
                                .executes(context -> {
                                    String raw = StringArgumentType.getString(context, "id");
                                    String err = io.github.zgxhzhr.meowarchive.exporter.structure
                                            .StructureExportService.get().startTarget(
                                                    io.github.zgxhzhr.meowarchive.exporter.structure
                                                            .StructureExportService.Job.BIOME, raw);
                                    if (err != null) {
                                        context.getSource().sendError(new TextComponent(err));
                                        return 0;
                                    }
                                    context.getSource().sendFeedback(
                                            new TextComponent("已开始群系导出：" + raw));
                                    return 1;
                                })))
                .then(ClientCommandManager.literal("dimension")
                        .then(ClientCommandManager.argument("id", StringArgumentType.word())
                                .executes(context -> {
                                    String raw = StringArgumentType.getString(context, "id");
                                    String err = io.github.zgxhzhr.meowarchive.exporter.structure
                                            .StructureExportService.get().startTarget(
                                                    io.github.zgxhzhr.meowarchive.exporter.structure
                                                            .StructureExportService.Job.DIMENSION, raw);
                                    if (err != null) {
                                        context.getSource().sendError(new TextComponent(err));
                                        return 0;
                                    }
                                    context.getSource().sendFeedback(
                                            new TextComponent("已开始维度导出：" + raw));
                                    return 1;
                                })))
                .then(ClientCommandManager.literal("selection").executes(context -> {
                    SelectionMode.begin();
                    return 1;
                })));
    }
}
