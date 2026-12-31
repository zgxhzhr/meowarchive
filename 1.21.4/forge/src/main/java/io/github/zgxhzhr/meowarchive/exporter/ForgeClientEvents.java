package io.github.zgxhzhr.meowarchive.exporter;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.blaze3d.framegraph.FramePass;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.AddFramePassEvent;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

public final class ForgeClientEvents {
    private ForgeClientEvents() {
    }

    public static void register(IEventBus bus) {
        // 虚空实体拍照后端：安装后实体图标导出走游戏内完整渲染
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        bus.addListener(ForgeClientEvents::clientSetup);
        bus.addListener(ForgeClientEvents::addOverlayLayers);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::clientTickPre);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::clientTick);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::addFramePass);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::registerClientCommands);
    }

    /**
     * Forge 1.21.4 移除了 RenderLevelStageEvent，世界渲染改由帧图（FrameGraph）编排。
     * 这里在全部原版 pass 之后追加选区框线 pass。
     */
    private static void addFramePass(AddFramePassEvent event) {
        // 选区模式的世界空间框线：帧图最后一个 pass 结束后直接画到主目标上
        FramePass selection = event.createPass(
                ResourceLocation.fromNamespaceAndPath("meowarchive", "selection_outline"));
        selection.disableCulling();
        var main = selection.readsAndWrites(event.getBundle().main);
        selection.executes(() -> {
            if (!io.github.zgxhzhr.meowarchive.exporter.SelectionMode.isActive()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen != null) {
                return;
            }
            var target = main.get();
            if (target == null) {
                return;
            }
            target.bindWrite(false);
            var poseStack = new com.mojang.blaze3d.vertex.PoseStack();
            var buffers = mc.renderBuffers().bufferSource();
            io.github.zgxhzhr.meowarchive.exporter.SelectionMode.renderWorld(
                    poseStack, buffers, mc.gameRenderer.getMainCamera().getPosition());
            buffers.endBatch(net.minecraft.client.renderer.RenderType.lines());
        });
    }

    private static void clientSetup(FMLClientSetupEvent event) {
        ExporterConfig.load();
        ExporterLog.LOG.info("Meow Archive Exporter ready (Forge)");
    }

    private static void addOverlayLayers(AddGuiOverlayLayersEvent event) {
        // 1.21.5 的 HUD 换成分层绘制，追加一层用于推进导出任务
        event.getLayeredDraw().add((graphics, deltaTracker) -> {
            ExportService.get().onHudRender(graphics);
            io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get()
                    .onHudRender(graphics);
            io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get()
                    .onHudRender(graphics);
            io.github.zgxhzhr.meowarchive.exporter.SelectionMode.render(graphics);
        });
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
                .then(Commands.argument("namespace", com.mojang.brigadier.arguments.StringArgumentType.word())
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
                        }))));
    }
}
