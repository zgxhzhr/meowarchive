package io.github.zgxhzhr.meowarchive.exporter;

import com.mojang.brigadier.arguments.StringArgumentType;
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
import net.minecraft.network.chat.TextComponent;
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
            ensureCommands();
            ExportService.get().tick();
            AutoExport.tick();
            VoidEntityCapture.INSTANCE.onClientTick();
            io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().tick();
            io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get().tick();
        });
        WorldRenderEvents.AFTER_TRANSLUCENT.register(context -> {
            if (!io.github.zgxhzhr.meowarchive.exporter.SelectionMode.isActive()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen != null) {
                return;
            }
            var consumers = context.consumers();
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

    /**
     * 1.17.1 的 fabric-command-api-v1 没有 ClientCommandRegistrationCallback，
     * 直接往 ClientCommandManager.DISPATCHER 注册；断线重连后分发器可能被重建，所以每 tick 检查一次。
     */
    private static void ensureCommands() {
        try {
            if (ClientCommandManager.DISPATCHER.getRoot().getChild("meowarchive") != null) {
                return;
            }
            ClientCommandManager.DISPATCHER.register(
                    ClientCommandManager.literal("meowarchive")
                            .executes(context -> {
                                Minecraft.getInstance().setScreen(new ExporterScreen());
                                return 1;
                            })
                            .then(ClientCommandManager.literal("entity")
                                    .executes(context -> {
                                        SingleEntityPicker.openForCrosshair();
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
        } catch (Throwable t) {
            ExporterLog.LOG.warn("注册 /meowarchive 命令失败: {}", t.toString());
        }
    }
}
