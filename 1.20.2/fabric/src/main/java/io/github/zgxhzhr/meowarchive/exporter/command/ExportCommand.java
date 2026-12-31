package io.github.zgxhzhr.meowarchive.exporter.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

public final class ExportCommand {
    private ExportCommand() {
    }

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            var root = ClientCommandManager.literal("meowarchive").executes(context -> {
                Minecraft.getInstance().setScreen(new ExporterScreen());
                return 1;
            });
            root.then(ClientCommandManager.literal("entity").executes(context -> {
                SingleEntityPicker.openForCrosshair();
                return 1;
            }));
            root.then(ClientCommandManager.literal("structure")
                    .then(ClientCommandManager.argument("namespace", StringArgumentType.word())
                            .executes(context -> {
                                String ns = StringArgumentType.getString(context, "namespace");
                                String err = io.github.zgxhzhr.meowarchive.exporter.structure
                                        .StructureExportService.get().start(ns);
                                if (err != null) {
                                    context.getSource().sendError(Component.literal(err));
                                    return 0;
                                }
                                context.getSource().sendFeedback(
                                        Component.literal("已开始结构导出：" + ns));
                                return 1;
                            })));
            // 选区导出：进入选区模式，中键点两个角点，右键确认
            root.then(ClientCommandManager.literal("selection").executes(context -> {
                SelectionMode.begin();
                return 1;
            }));
            // 指定单个群系 / 维度导出：/meowarchive biome|dimension <namespace:path>
            root.then(ClientCommandManager.literal("biome")
                    .then(ClientCommandManager.argument("id", StringArgumentType.word())
                            .executes(context -> {
                                String raw = StringArgumentType.getString(context, "id");
                                String err = io.github.zgxhzhr.meowarchive.exporter.structure
                                        .StructureExportService.get().startTarget(
                                                io.github.zgxhzhr.meowarchive.exporter.structure
                                                        .StructureExportService.Job.BIOME, raw);
                                if (err != null) {
                                    context.getSource().sendError(Component.literal(err));
                                    return 0;
                                }
                                context.getSource().sendFeedback(
                                        Component.literal("已开始群系导出：" + raw));
                                return 1;
                            })));
            root.then(ClientCommandManager.literal("dimension")
                    .then(ClientCommandManager.argument("id", StringArgumentType.word())
                            .executes(context -> {
                                String raw = StringArgumentType.getString(context, "id");
                                String err = io.github.zgxhzhr.meowarchive.exporter.structure
                                        .StructureExportService.get().startTarget(
                                                io.github.zgxhzhr.meowarchive.exporter.structure
                                                        .StructureExportService.Job.DIMENSION, raw);
                                if (err != null) {
                                    context.getSource().sendError(Component.literal(err));
                                    return 0;
                                }
                                context.getSource().sendFeedback(
                                        Component.literal("已开始维度导出：" + raw));
                                return 1;
                            })));
            dispatcher.register(root);
        });
    }
}
