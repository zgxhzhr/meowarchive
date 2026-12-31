package io.github.zgxhzhr.meowarchive.exporter;

import com.mojang.brigadier.arguments.StringArgumentType;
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

    private static boolean modCheckInstalled;

    /** 只检查「导出界面能列出的模组」；目标是这些之外的一律不管。 */
    private static void installModCheckOnce() {
        if (modCheckInstalled) {
            return;
        }
        modCheckInstalled = true;
        io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.setModCheck(
                (namespace, linked, candidates) -> {
                    java.util.Set<String> allowed = new java.util.HashSet<>();
                    // 导出器自身与 MC/加载器永远放行，不能被要求移除
                    allowed.add("meowarchive");
                    allowed.add("minecraft");
                    allowed.add("neoforge");
                    allowed.add("forge");
                    if (namespace != null) {
                        allowed.add(namespace.toLowerCase(java.util.Locale.ROOT));
                    }
                    for (String mod : linked) {
                        allowed.add(mod.toLowerCase(java.util.Locale.ROOT));
                    }
                    java.util.Set<String> loaded = new java.util.HashSet<>();
                    for (var info : net.neoforged.fml.ModList.get().getMods()) {
                        loaded.add(info.getModId().toLowerCase(java.util.Locale.ROOT));
                    }
                    java.util.List<String> extra = new java.util.ArrayList<>();
                    for (String candidate : candidates) {
                        String id = candidate.toLowerCase(java.util.Locale.ROOT);
                        if (loaded.contains(id) && !allowed.contains(id)) {
                            extra.add(candidate);
                        }
                    }
                    java.util.Collections.sort(extra);
                    return extra;
                });
    }

    private void clientTick(ClientTickEvent.Post event) {
        installModCheckOnce();
        io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                .installStarter(MeowArchiveExporterNeoForge::requestRecipeExport);
        // 带联动模组的启动：白名单已由 RecipeExportApi 写进提供方，这里只需开始导出
        io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                .installStarterWithMods((ns, mods) -> requestRecipeExport(ns));
        ExportService.get().tick();
        io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().tick();
        io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get().tick();
        triggerReiExportIfRequested();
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
        if (pendingExport && forceVanillaDelay > 0) {
            forceVanillaDelay--;
            return;
        }
        if (!pendingExport && !io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.active()) {
            restorePacks();
        }
        if (pendingExport) {
            var root = io.github.zgxhzhr.meowarchive.exporter.platform.Services.PLATFORM
                    .gameDir().resolve(io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig.get().outputDir);
            if (io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport
                    .begin(pendingNamespace, root, pendingLimit)) {
                pendingExport = false;
                pendingTries = 0;
            } else if (++pendingTries > 900) {
                // JEI runtime 一直没就绪：放弃并提示，避免无限重试
                pendingExport = false;
                pendingTries = 0;
                var mc0 = net.minecraft.client.Minecraft.getInstance();
                if (mc0.player != null) {
                    mc0.player.displayClientMessage(net.minecraft.network.chat.Component
                            .literal("JEI 配方枚举为空（runtime 未就绪或该命名空间无配方）"), false);
                }
            }
        }
        if (io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.active()) {
            // 每帧固定条数，界面保持响应
            boolean done = io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.step(3);
            drawBatchProgress(event.getGuiGraphics());
            if (done) {
                String msg = io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.finish();
                var mc = net.minecraft.client.Minecraft.getInstance();
                if (mc.player != null) {
                    mc.player.displayClientMessage(
                            net.minecraft.network.chat.Component.literal(msg), false);
                }
            }
        }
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
        root.then(Commands.literal("rei")
                .then(Commands.argument("namespace", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .executes(context -> {
                            String ns = com.mojang.brigadier.arguments.StringArgumentType
                                    .getString(context, "namespace");
                            var root0 = io.github.zgxhzhr.meowarchive.exporter.platform.Services.PLATFORM
                                    .gameDir().resolve(
                                            io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig.get().outputDir);
                            if (io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                                    .start(ns)) {
                                context.getSource().sendSuccess(() -> net.minecraft.network.chat
                                        .Component.literal("已开始配方导出：" + ns), false);
                            } else {
                                context.getSource().sendFailure(net.minecraft.network.chat
                                        .Component.literal("没有可用的配方导出提供方"));
                            }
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

    private static boolean reiTriggerChecked;
    private static boolean pendingExport;

    /** 强制原版纹理：导出期间临时停用所有资源包，结束后恢复。 */
    private static java.util.List<String> savedPacks;
    private static java.util.List<String> savedIncompatible;
    private static int forceVanillaDelay;
    private static boolean forceVanillaApplied;
    private static int pendingTries;
    private static String pendingNamespace = "create";
    private static int pendingLimit = -1;

    /**
     * 无界面触发：游戏目录放 {@code rei_export.txt}（首行命名空间，次行可选条数上限）。
     * 与 REI fork 的调试触发同思路，避免依赖键盘输入。
     */
    /** 供界面调用：对指定命名空间启动配方导出（走同一套分帧流程）。 */
    public static void requestRecipeExport(String namespace) {
        pendingNamespace = namespace;
        pendingLimit = -1;
        pendingExport = true;
        applyForceVanilla();
    }

    /** 停用所有资源包（含模组提供的替换原版纹理的包），只留内置原版。 */
    private static void applyForceVanilla() {
        // 可用 -Dmeowarchive.forceVanilla=false 关闭，用于排查贴图异常的来源
        if (!Boolean.parseBoolean(System.getProperty("meowarchive.forceVanilla", "true"))) {
            return;
        }
        if (forceVanillaApplied) {
            return;
        }
        var mc = net.minecraft.client.Minecraft.getInstance();
        savedPacks = new java.util.ArrayList<>(mc.options.resourcePacks);
        savedIncompatible = new java.util.ArrayList<>(mc.options.incompatibleResourcePacks);
        if (savedPacks.isEmpty() && savedIncompatible.isEmpty()) {
            return;   // 本来就只有原版
        }
        mc.options.resourcePacks.clear();
        mc.options.incompatibleResourcePacks.clear();
        mc.reloadResourcePacks();
        forceVanillaApplied = true;
        forceVanillaDelay = 60;   // 约 3 秒等资源重载完成，再开始导出
    }

    /** 导出结束后恢复用户原来的资源包选择。 */
    private static void restorePacks() {
        if (!forceVanillaApplied) {
            return;
        }
        forceVanillaApplied = false;
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (savedPacks != null) {
            mc.options.resourcePacks.clear();
            mc.options.resourcePacks.addAll(savedPacks);
        }
        if (savedIncompatible != null) {
            mc.options.incompatibleResourcePacks.clear();
            mc.options.incompatibleResourcePacks.addAll(savedIncompatible);
        }
        mc.reloadResourcePacks();
    }

    private static void triggerReiExportIfRequested() {

        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }

        java.io.File trigger = new java.io.File(mc.gameDirectory, "jei_export.txt");
        if (!trigger.isFile()) {
            return;
        }
        String ns = "create";
        int limit = -1;
        java.util.Set<String> linked = new java.util.LinkedHashSet<>();
        try {
            var lines = java.nio.file.Files.readAllLines(trigger.toPath());
            if (!lines.isEmpty() && !lines.get(0).isBlank()) {
                ns = lines.get(0).trim();
            }
            if (lines.size() > 1 && !lines.get(1).isBlank()) {
                limit = Integer.parseInt(lines.get(1).trim());
            }
            if (lines.size() > 3 && lines.get(3).trim().equalsIgnoreCase("gui")) {
                io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.setGuisOnly(true);
            } else {
                io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.setGuisOnly(false);
            }
            if (lines.size() > 2 && !lines.get(2).isBlank()) {
                for (String part : lines.get(2).split(",")) {
                    String t = part.trim();
                    if (!t.isEmpty()) {
                        linked.add(t);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        // 注册表可能还没重建（刚进世界时 categories=0），保留触发文件等下一 tick

        trigger.delete();
        // 图标渲染必须在帧内（RenderGuiEvent），帧外读回的 framebuffer 是空的
        pendingNamespace = ns;
        pendingLimit = limit;
        var provider = io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.provider();
        if (provider != null) {
            provider.setAllowedNamespaces(linked);
        }
        pendingExport = true;
    }

    /** 导出进度条：分帧期间每帧绘制。 */
    private static void drawBatchProgress(net.minecraft.client.gui.GuiGraphics graphics) {
        int done = io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.processed();
        int total = io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.total();
        if (total <= 0) {
            return;
        }
        // 用精确进度（含"当前这张动图"的采集比例），否则采集阶段一直是 0%
        double fraction = io.github.zgxhzhr.meowarchive.exporter.core.ExportService.get()
                .progressFraction();
        io.github.zgxhzhr.meowarchive.exporter.gui.ExportHud.draw(graphics, 10, 10, 260,
                "导出中：配方", fraction,
                io.github.zgxhzhr.meowarchive.exporter.gui.ExportHud.detail(done, total, fraction,
                        io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.phaseLabel()));
    }
}










