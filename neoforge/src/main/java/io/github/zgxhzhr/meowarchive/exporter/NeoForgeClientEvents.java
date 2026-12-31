package io.github.zgxhzhr.meowarchive.exporter;

import com.mojang.brigadier.arguments.StringArgumentType;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.TickEvent;

public final class NeoForgeClientEvents {
    private NeoForgeClientEvents() {
    }

    public static void register(IEventBus bus) {
        // 虚空实体拍照后端：安装后实体图标导出走游戏内完整渲染
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        bus.addListener(NeoForgeClientEvents::clientSetup);
        NeoForge.EVENT_BUS.addListener(NeoForgeClientEvents::clientTickPre);
        NeoForge.EVENT_BUS.addListener(NeoForgeClientEvents::clientTick);
        NeoForge.EVENT_BUS.addListener(NeoForgeClientEvents::renderLevelStage);
        NeoForge.EVENT_BUS.addListener(NeoForgeClientEvents::renderGui);
        NeoForge.EVENT_BUS.addListener(NeoForgeClientEvents::registerClientCommands);
    }

    private static void clientSetup(FMLClientSetupEvent event) {
        ExporterConfig.load();
        ExporterLog.LOG.info("Meow Archive Exporter ready (NeoForge)");
    }

    /** 必须早于原版处理选取方块，才能吞掉中键点击。 */
    private static void clientTickPre(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            SingleEntityPicker.tick();
        }
    }

    private static void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        ExportService.get().tick();
        io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().tick();
        io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get().tick();
        AutoExport.tick();
        VoidEntityCapture.INSTANCE.onClientTick();
    }

    /** 选区模式的世界空间框线：准星指向格、已选角点与整体包围盒。 */
    private static void renderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            renderSelection(event);
        }
    }

    /** 选区模式的世界空间框线：准星指向格、已选角点与整体包围盒。 */
    private static void renderSelection(RenderLevelStageEvent event) {
        if (!SelectionMode.isActive()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) {
            return;
        }
        var buffers = mc.renderBuffers().bufferSource();
        SelectionMode.renderWorld(event.getPoseStack(), buffers, event.getCamera().getPosition());
        buffers.endBatch(net.minecraft.client.renderer.RenderType.lines());
    }

    private static void renderGui(RenderGuiEvent.Post event) {
        ExportService.get().onHudRender(event.getGuiGraphics());
        io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get()
                .onHudRender(event.getGuiGraphics());
        io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get()
                .onHudRender(event.getGuiGraphics());
        io.github.zgxhzhr.meowarchive.exporter.SelectionMode.render(event.getGuiGraphics());
    }

    private static void registerClientCommands(RegisterClientCommandsEvent event) {
        // 指定单个群系 / 维度导出：/meowarchive biome|dimension <namespace:path>。
        // Brigadier 会把同名根节点合并到已有的 meowarchive 上，这里单独挂两个子命令。
        event.getDispatcher().register(Commands.literal("meowarchive")
                .then(Commands.literal("biome")
                        .then(Commands.argument("id", StringArgumentType.word())
                                .executes(context -> {
                                    String raw = StringArgumentType.getString(context, "id");
                                    String err = io.github.zgxhzhr.meowarchive.exporter.structure
                                            .StructureExportService.get().startTarget(
                                                    io.github.zgxhzhr.meowarchive.exporter.structure
                                                            .StructureExportService.Job.BIOME, raw);
                                    if (err != null) {
                                        context.getSource().sendFailure(net.minecraft.network.chat.Component.literal(err));
                                        return 0;
                                    }
                                    context.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal("已开始群系导出：" + raw), false);
                                    return 1;
                                })))
                .then(Commands.literal("dimension")
                        .then(Commands.argument("id", StringArgumentType.word())
                                .executes(context -> {
                                    String raw = StringArgumentType.getString(context, "id");
                                    String err = io.github.zgxhzhr.meowarchive.exporter.structure
                                            .StructureExportService.get().startTarget(
                                                    io.github.zgxhzhr.meowarchive.exporter.structure
                                                            .StructureExportService.Job.DIMENSION, raw);
                                    if (err != null) {
                                        context.getSource().sendFailure(net.minecraft.network.chat.Component.literal(err));
                                        return 0;
                                    }
                                    context.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal("已开始维度导出：" + raw), false);
                                    return 1;
                                }))));
        event.getDispatcher().register(Commands.literal("meowarchive").executes(context -> {
            Minecraft.getInstance().setScreen(new ExporterScreen());
            return 1;
        }).then(Commands.literal("entity").executes(context -> {
            Minecraft.getInstance().execute(SingleEntityPicker::openForCrosshair);
            return 1;
        })).then(Commands.literal("structure")
                .then(Commands.argument("namespace",
                                com.mojang.brigadier.arguments.StringArgumentType.word())
                        .executes(context -> {
                            String ns = com.mojang.brigadier.arguments.StringArgumentType
                                    .getString(context, "namespace");
                            String err = io.github.zgxhzhr.meowarchive.exporter.structure
                                    .StructureExportService.get().start(ns);
                            if (err != null) {
                                context.getSource().sendFailure(net.minecraft.network.chat
                                        .Component.literal(err));
                                return 0;
                            }
                            context.getSource().sendSuccess(() -> net.minecraft.network.chat
                                    .Component.literal("已开始结构导出：" + ns), false);
                            return 1;
                        })))
                .then(Commands.literal("selection").executes(context -> {
                    io.github.zgxhzhr.meowarchive.exporter.SelectionMode.begin();
                    return 1;
                })));
    }
}
