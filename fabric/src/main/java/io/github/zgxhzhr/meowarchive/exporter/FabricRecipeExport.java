package io.github.zgxhzhr.meowarchive.exporter;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.network.chat.TextComponent;

/**
 * Fabric 端的配方导出驱动：与 Forge 端同一套分帧流程，只是事件来源换成 Fabric 的 tick / HUD 回调。
 *
 * <p>配方枚举与界面绘制由助手模组注册的 {@code RecipeExportProvider} 提供；没有注册时
 * {@link RecipeExportApi#available()} 为 false，界面不显示入口，这里也什么都不会做。
 */
final class FabricRecipeExport {

    private static boolean pendingExport;
    /** 强制原版纹理：导出期间临时停用所有资源包，结束后恢复。 */
    private static java.util.List<String> savedPacks;
    private static java.util.List<String> savedIncompatible;
    private static int forceVanillaDelay;
    private static boolean forceVanillaApplied;
    private static int pendingTries;
    private static String pendingNamespace = "create";
    private static int pendingLimit = -1;
    private static boolean modCheckInstalled;

    private FabricRecipeExport() {
    }

    /** 每个客户端 tick 调用：安装回调 + 读触发文件。 */
    static void tick() {
        installModCheckOnce();
        RecipeExportApi.installStarter(FabricRecipeExport::request);
        // 带联动模组的启动：白名单已由 RecipeExportApi 写进提供方，这里只需开始导出
        RecipeExportApi.installStarterWithMods((ns, mods) -> request(ns));
        triggerIfRequested();
    }

    /** 每帧 HUD 绘制时调用：推进分帧导出并画进度条。 */
    static void render(PoseStack pose) {
        if (pendingExport && forceVanillaDelay > 0) {
            forceVanillaDelay--;
            return;
        }
        if (!pendingExport && !RecipeBatchExport.active()) {
            restorePacks();
        }
        if (pendingExport) {
            var root = io.github.zgxhzhr.meowarchive.exporter.platform.Services.PLATFORM
                    .gameDir().resolve(io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig
                            .get().outputDir);
            if (RecipeBatchExport.begin(pendingNamespace, root, pendingLimit)) {
                pendingExport = false;
                pendingTries = 0;
            } else if (++pendingTries > 900) {
                // 配方提供方的 runtime 一直没就绪：放弃并提示，避免无限重试
                pendingExport = false;
                pendingTries = 0;
                var mc = Minecraft.getInstance();
                if (mc.player != null) {
                    mc.player.displayClientMessage(new TextComponent(
                            "配方枚举为空（runtime 未就绪或该命名空间无配方）"), false);
                }
            }
        }
        if (!RecipeBatchExport.active()) {
            return;
        }
        // 每帧固定条数，界面保持响应
        boolean done = RecipeBatchExport.step(3);
        drawBatchProgress(pose);
        if (done) {
            String msg = RecipeBatchExport.finish();
            var mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(new TextComponent(msg), false);
            }
        }
    }

    /** 只检查「导出界面能列出的模组」；目标是这些之外的一律不管。 */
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
            allowed.add("fabricloader");
            if (namespace != null) {
                allowed.add(namespace.toLowerCase(java.util.Locale.ROOT));
            }
            for (String mod : linked) {
                allowed.add(mod.toLowerCase(java.util.Locale.ROOT));
            }
            java.util.Set<String> loaded = new java.util.HashSet<>();
            FabricLoader.getInstance().getAllMods()
                    .forEach(mod -> loaded.add(mod.getMetadata().getId()
                            .toLowerCase(java.util.Locale.ROOT)));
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

    /** 供界面调用：对指定命名空间启动配方导出（走同一套分帧流程）。 */
    static void request(String namespace) {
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
        var mc = Minecraft.getInstance();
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
        var mc = Minecraft.getInstance();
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

    /**
     * 无界面触发：游戏目录放 {@code jei_export.txt}（首行命名空间，次行可选条数上限，
     * 第三行联动模组，第四行写 gui 表示只导底图）。读取后即删除，一次文件只触发一次。
     */
    private static void triggerIfRequested() {
        var mc = Minecraft.getInstance();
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
                RecipeExportApi.setGuisOnly(true);
            } else {
                RecipeExportApi.setGuisOnly(false);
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
        trigger.delete();
        // 图标渲染必须在帧内（HUD 回调），帧外读回的 framebuffer 是空的
        pendingNamespace = ns;
        pendingLimit = limit;
        var provider = RecipeExportApi.provider();
        if (provider != null) {
            provider.setAllowedNamespaces(linked);
        }
        pendingExport = true;
    }

    /** 导出进度条：分帧期间每帧绘制。 */
    private static void drawBatchProgress(PoseStack pose) {
        int done = RecipeBatchExport.processed();
        int total = RecipeBatchExport.total();
        if (total <= 0) {
            return;
        }
        var font = Minecraft.getInstance().font;
        int x = 10;
        int y = 10;
        int w = 220;
        int barH = 10;
        int panelH = 34;
        // 固定底板：避免与游戏 HUD 交替绘制导致闪烁
        GuiComponent.fill(pose, x - 6, y - 6, x + w + 6, y + panelH, 0xE0101418);
        GuiComponent.fill(pose, x - 6, y - 6, x + w + 6, y - 5, 0xFF3A4450);
        font.draw(pose, "喵呜档案 · 配方导出", x, y, 0xFFB8C4D0);
        int barY = y + 14;
        GuiComponent.fill(pose, x, barY, x + w, barY + barH, 0xFF1B2129);
        // 用精确进度（含"当前这张动图"的采集比例），否则采集阶段一直是 0%
        double fraction = ExportService.get().progressFraction();
        int filled = (int) Math.round(w * fraction);
        GuiComponent.fill(pose, x, barY, x + filled, barY + barH, 0xFF4CAF50);
        String pct = String.format("%.2f%%", fraction * 100.0);
        String phase = RecipeBatchExport.phaseLabel();
        String text = done + "/" + total + "  " + pct + (phase.isEmpty() ? "" : "  · " + phase);
        font.draw(pose, text, x, barY + barH + 2, 0xFFD0D8E0);
    }
}
