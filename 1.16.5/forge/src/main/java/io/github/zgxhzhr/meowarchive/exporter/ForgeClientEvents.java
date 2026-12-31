package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi;
import net.minecraft.client.Minecraft;
import net.minecraft.command.Commands;
import net.minecraft.util.text.StringTextComponent;
import net.minecraftforge.client.event.ClientChatEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.forgespi.language.IModInfo;

public final class ForgeClientEvents {
    private ForgeClientEvents() {
    }

    public static void register(IEventBus bus) {
        bus.addListener(ForgeClientEvents::clientSetup);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::clientTick);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::renderGui);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::renderWorldLast);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::registerClientCommands);
        MinecraftForge.EVENT_BUS.addListener(ForgeClientEvents::clientChat);
        // 虚空实体拍照后端：安装后实体图标导出走游戏内完整渲染
        io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture
                .install(io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture.INSTANCE);
    }

    private static void clientSetup(FMLClientSetupEvent event) {
        ExporterConfig.load();
        ExporterLog.LOG.info("Meow Archive Exporter ready (Forge)");
    }

    private static void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            // 中键拾取必须在原版处理按键之前判断
            SingleEntityPicker.tick();
            return;
        }
        installModCheckOnce();
        ExportService.get().tick();
        AutoExport.tick();
        io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture.INSTANCE.onClientTick();
        io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().tick();
        io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get().tick();
    }

    /** 只检查“导出界面能列出的模组”；目标是这些之外的一律不管。 */
    private static boolean modCheckInstalled;

    private static void installModCheckOnce() {
        if (modCheckInstalled) {
            return;
        }
        modCheckInstalled = true;
        RecipeExportApi.setModCheck((namespace, linked, candidates) -> {
            java.util.Set<String> allowed = new java.util.HashSet<>();
            // 导出器自身与 MC/加载器永远放行，不能被要求移除
            allowed.add("meowarchive");
            allowed.add("minecraft");
            allowed.add("forge");
            if (namespace != null) {
                allowed.add(namespace.toLowerCase(java.util.Locale.ROOT));
            }
            for (String mod : linked) {
                allowed.add(mod.toLowerCase(java.util.Locale.ROOT));
            }
            java.util.Set<String> loaded = new java.util.HashSet<>();
            for (IModInfo info : ModList.get().getMods()) {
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
        // 界面点“导出配方”时先切原版资源包，等重载完成后跑同一段同步导出
        RecipeExportApi.installStarter(ForgeClientEvents::requestRecipeExport);
    }

    private static void renderWorldLast(net.minecraftforge.client.event.RenderWorldLastEvent event) {
        if (!SelectionMode.isActive()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null && mc.level != null) {
            net.minecraft.client.renderer.IRenderTypeBuffer.Impl buffers =
                    mc.renderBuffers().bufferSource();
            SelectionMode.renderWorld(event.getMatrixStack(), buffers,
                    mc.gameRenderer.getMainCamera().getPosition());
            buffers.endBatch(net.minecraft.client.renderer.RenderType.lines());
        }
    }

    private static void renderGui(RenderGameOverlayEvent.Post event) {
        // 1.18.2 只有 RenderGameOverlayEvent，逐个元素触发；只在 ALL 阶段画一次
        if (event.getType() != RenderGameOverlayEvent.ElementType.ALL) {
            return;
        }
        ExportService.get().onHudRender(event.getMatrixStack());
        io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get()
                .onHudRender(event.getMatrixStack());
        io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService.get()
                .onHudRender(event.getMatrixStack());
        SelectionMode.render(event.getMatrixStack());
        if (forceVanillaDelay > 0) {
            // 约 3 秒等资源包重载完成，再开始导出
            forceVanillaDelay--;
            return;
        }
        if (pendingNamespace != null) {
            String result = runPendingExport();
            if (result != null) {
                ExporterLog.LOG.info("配方导出：{}", result);
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    mc.player.displayClientMessage(new StringTextComponent(result), false);
                }
            }
        }
        restorePacks();
    }

    /** 强制原版纹理：导出期间临时停用所有资源包，结束后恢复。 */
    private static java.util.List<String> savedPacks;
    private static java.util.List<String> savedIncompatible;
    private static int forceVanillaDelay;
    private static boolean forceVanillaApplied;
    private static String pendingNamespace;

    /** 供界面调用：对指定命名空间启动配方导出（先切原版资源包，重载完成后再导出）。 */
    public static String requestRecipeExport(String namespace) {
        pendingNamespace = namespace;
        applyForceVanilla();
        if (!forceVanillaApplied) {
            // 本来就只有原版资源：不用等重载，直接同步导出（保持原来的即时反馈）
            return runPendingExport();
        }
        return "已请求配方导出：" + namespace + "（等待资源包重载…）";
    }

    /** 跑一次挂起的同步配方导出；没有挂起任务时返回 null。 */
    private static String runPendingExport() {
        String namespace = pendingNamespace;
        pendingNamespace = null;
        if (namespace == null) {
            return null;
        }
        return RecipeExportApi.exportNow(namespace);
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
        Minecraft mc = Minecraft.getInstance();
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
        Minecraft mc = Minecraft.getInstance();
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

    private static void registerClientCommands(RegisterCommandsEvent event) {
        // 1.16.5 没有独立的客户端指令事件，用通用指令事件注册；切界面必须回主线程。
        event.getDispatcher().register(Commands.literal("meowarchive").executes(context -> {
            Minecraft.getInstance().execute(() -> Minecraft.getInstance().setScreen(new ExporterScreen()));
            return 1;
        }).then(Commands.literal("entity").executes(context -> {
            Minecraft.getInstance().execute(SingleEntityPicker::openForCrosshair);
            return 1;
        })));
    }

    private static void clientChat(ClientChatEvent event) {
        String message = event.getMessage().trim();
        if ("/meowarchive selection".equals(message)) {
            event.setCanceled(true);
            SelectionMode.begin();
            return;
        }
        if (message.startsWith("/meowarchive structure ")) {
            event.setCanceled(true);
            String ns = message.substring("/meowarchive structure ".length()).trim();
            if (ns.isEmpty()) {
                return;
            }
            String err = io.github.zgxhzhr.meowarchive.exporter.structure
                    .StructureExportService.get().start(ns);
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(new StringTextComponent(
                        err != null ? err : "已开始结构导出：" + ns), false);
            }
            return;
        }
        if (message.startsWith("/meowarchive biome ") || message.startsWith("/meowarchive dimension ")) {
            // 指定单个群系 / 维度导出：/meowarchive biome|dimension <namespace:path>（旧版 Forge 无命令注册事件）
            event.setCanceled(true);
            boolean biome = message.startsWith("/meowarchive biome ");
            String raw = message.substring((biome ? "/meowarchive biome " : "/meowarchive dimension ").length()).trim();
            if (raw.isEmpty()) {
                return;
            }
            String err = io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get()
                    .startTarget(biome
                                    ? io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.Job.BIOME
                                    : io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.Job.DIMENSION,
                            raw);
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(new StringTextComponent(err != null ? err : "已开始" + (biome ? "群系" : "维度") + "导出：" + raw), false);
            }
            return;
        }
    }
}
