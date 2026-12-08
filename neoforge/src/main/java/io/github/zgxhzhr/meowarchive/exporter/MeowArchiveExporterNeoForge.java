package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidCaptureEvents;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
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
        triggerReiExportIfRequested();
        AutoExport.tick();
    }

    private void renderGui(RenderGuiEvent.Post event) {
        ExportService.get().onHudRender(event.getGuiGraphics());
    }

    private void registerClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("meowarchive").executes(context -> {
            Minecraft.getInstance().setScreen(new ExporterScreen());
            return 1;
        }).then(Commands.literal("entity").executes(context -> {
            Minecraft.getInstance().execute(SingleEntityPicker::openForCrosshair);
            return 1;
        })).then(Commands.literal("rei")
                .then(Commands.argument("namespace", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .executes(context -> {
                            String ns = com.mojang.brigadier.arguments.StringArgumentType
                                    .getString(context, "namespace");
                            var root = io.github.zgxhzhr.meowarchive.exporter.platform.Services.PLATFORM
                                    .gameDir().resolve(
                                            io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig.get().outputDir);
                            var result = io.github.zgxhzhr.meowarchive.exporter.recipe.rei.ReiExportService
                                    .run(ns, root);
                            context.getSource().sendSuccess(() -> net.minecraft.network.chat.Component
                                    .literal(result.message()), false);
                            return 1;
                        }))));
    }

    private static boolean reiTriggerChecked;

    /**
     * 无界面触发：游戏目录放 {@code rei_export.txt}（首行命名空间，次行可选条数上限）。
     * 与 REI fork 的调试触发同思路，避免依赖键盘输入。
     */
    private static void triggerReiExportIfRequested() {
        if (reiTriggerChecked) {
            return;
        }
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        reiTriggerChecked = true;
        java.io.File trigger = new java.io.File(mc.gameDirectory, "jei_export.txt");
        if (!trigger.isFile()) {
            return;
        }
        String ns = "create";
        int limit = -1;
        try {
            var lines = java.nio.file.Files.readAllLines(trigger.toPath());
            if (!lines.isEmpty() && !lines.get(0).isBlank()) {
                ns = lines.get(0).trim();
            }
            if (lines.size() > 1 && !lines.get(1).isBlank()) {
                limit = Integer.parseInt(lines.get(1).trim());
            }
        } catch (Exception ignored) {
        }
        // 注册表可能还没重建（刚进世界时 categories=0），保留触发文件等下一 tick

        trigger.delete();
        var root = io.github.zgxhzhr.meowarchive.exporter.platform.Services.PLATFORM
                .gameDir().resolve(io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig.get().outputDir);
        var result = io.github.zgxhzhr.meowarchive.exporter.recipe.jei.JeiExportService.run(ns, root, limit);
        if (mc.player != null) {
            mc.player.displayClientMessage(net.minecraft.network.chat.Component.literal(result.message()), false);
        }
    }
}



