package io.github.zgxhzhr.meowarchive.exporter;

import com.mojang.brigadier.arguments.StringArgumentType;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidCaptureEvents;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.registries.RegisterEvent;

@Mod(value = ModItems.MOD_ID, dist = Dist.CLIENT)
public final class MeowArchiveExporterNeoForge {

    public MeowArchiveExporterNeoForge(IEventBus modBus) {
        modBus.addListener(this::register);
        modBus.addListener(this::clientSetup);
        NeoForge.EVENT_BUS.addListener(this::clientTickPre);
        NeoForge.EVENT_BUS.addListener(this::clientTick);
        NeoForge.EVENT_BUS.addListener(this::renderGui);
        NeoForge.EVENT_BUS.addListener(this::renderLevel);
        NeoForge.EVENT_BUS.addListener(this::registerClientCommands);
        // 虚空实体拍照后端：安装后实体图标导出走游戏内完整渲染
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        NeoForge.EVENT_BUS.register(new VoidCaptureEvents());
    }

    private void register(RegisterEvent event) {
        event.register(Registries.ITEM, helper ->
                helper.register(ResourceLocation.fromNamespaceAndPath(ModItems.MOD_ID, "miao_wu_ji"),
                        ModItems.MIAO_WU_JI));
        event.register(Registries.CREATIVE_MODE_TAB, helper ->
                helper.register(ModCreativeTabs.MAIN, ModCreativeTabs.create()));
    }

    private void clientSetup(FMLClientSetupEvent event) {
        ExporterConfig.load();
        ExporterLog.LOG.info("Meow Archive Exporter ready (NeoForge)");
    }

    /** 必须早于原版处理选取方块，才能吞掉中键点击。 */
    private void clientTickPre(ClientTickEvent.Pre event) {
        SingleEntityPicker.tick();
    }

    private void clientTick(ClientTickEvent.Post event) {
        ExportService.get().tick();
        io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().tick();
        io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get().tick();
        AutoExport.tick();
    }

    /** 选区模式的世界空间框线：准星指向格、已选角点与整体包围盒。 */
    private void renderLevel(net.neoforged.neoforge.client.event.RenderLevelStageEvent event) {
        if (event.getStage() != net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        if (!io.github.zgxhzhr.meowarchive.exporter.SelectionMode.isActive()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) {
            return;
        }
        var buffers = mc.renderBuffers().bufferSource();
        io.github.zgxhzhr.meowarchive.exporter.SelectionMode.renderWorld(
                event.getPoseStack(), buffers, event.getCamera().getPosition());
        buffers.endBatch(net.minecraft.client.renderer.RenderType.lines());
    }

    private void renderGui(RenderGuiEvent.Post event) {
        ExportService.get().onHudRender(event.getGuiGraphics());
        io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get()
                .onHudRender(event.getGuiGraphics());
        io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get()
                .onHudRender(event.getGuiGraphics());
        io.github.zgxhzhr.meowarchive.exporter.SelectionMode.render(event.getGuiGraphics());
    }

    private void registerClientCommands(RegisterClientCommandsEvent event) {
        var root = Commands.literal("meowarchive").executes(context -> {
            Minecraft.getInstance().setScreen(new ExporterScreen());
            return 1;
        });
        root.then(Commands.literal("entity").executes(context -> {
            Minecraft.getInstance().execute(SingleEntityPicker::openForCrosshair);
            return 1;
        }));
        root.then(Commands.literal("structure")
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
                        })));
        // 指定单个群系 / 维度导出：/meowarchive biome|dimension <namespace:path>
        root.then(Commands.literal("biome")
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
                        })));
        root.then(Commands.literal("dimension")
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
                        })));
        event.getDispatcher().register(root);
    }
}
