package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.List;
import java.util.ArrayList;

/**
 * 开发/回归用自动导出。存在 config/meowarchive-auto.json 时，进入世界后自动跑一次。
 * 这不是 agent 协议，只是用来在没有输入设备的情况下验证导出链路。
 */
public final class AutoExport {
    private static final Gson GSON = new Gson();
    private static boolean loaded;
    private static boolean autoConfirm = true;
    /** 自动导出可覆盖的手动选项：类型与尺寸。 */
    private static String[] autoTargets = {"items", "entities", "effects", "fluids"};
    private static int[] autoSizes = {32, 128};

    private static String namespace = "";
    private static String world = "";
    private static boolean exitWhenDone;
    private static boolean started;
    private static boolean finished;
    private static boolean worldAttempted;
    private static boolean tickLogged;
    private static boolean worldDiagLogged;
    private static int worldDiagTicks;
    private static int worldWaitTicks;
    private static int waitLogTicks;
    private static long finishedAt;
    private static int waitTicks;

    private AutoExport() {
    }

    public static void tick() {
        if (!loaded) {
            load();
        }
        AutoConfirmScreens.onClientTick(Minecraft.getInstance());
        if (!tickLogged) {
            tickLogged = true;
            Minecraft first = Minecraft.getInstance();
            ExporterLog.LOG.info("AutoExport tick 首次调用：screen={}, level={}",
                    first.screen == null ? "null" : first.screen.getClass().getName(),
                    first.level != null);
        }
        if (namespace.isBlank() && world.isBlank()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            if (!worldDiagLogged && ++worldDiagTicks > 100) {
                worldDiagLogged = true;
                ExporterLog.LOG.info("AutoExport 等待中：screen={}, overlay={}",
                        mc.screen == null ? "null" : mc.screen.getClass().getName(),
                        mc.getOverlay() == null ? "null" : mc.getOverlay().getClass().getName());
            }
            openWorldIfIdle(mc);
            return;
        }
        if (!started) {
            // 无输入设备启动时窗口常失去焦点，单人游戏会每帧弹暂停界面，先关掉再继续判断
            if (mc.screen instanceof PauseScreen) {
                mc.setScreen(null);
            }
            if (mc.player == null || mc.screen != null) {
                if (++waitLogTicks % 100 == 0) {
                    ExporterLog.LOG.info("AutoExport 等待可导出状态：screen={}, player={}",
                            mc.screen == null ? "null" : mc.screen.getClass().getName(),
                            mc.player != null);
                }
                return;
            }
            if (++waitTicks < 40) {
                return;
            }
            started = true;
            // 自动导出是无人值守流程，放开鼠标，避免把光标锁在游戏窗口里
            mc.mouseHandler.releaseMouse();
            ExporterLog.LOG.info("自动导出启动：namespace={}, targets={}", namespace, ExportService.get().total());
            ExportRequest request = new ExportRequest(ExportMode.FULL);
            request.entityRenderMode = EntityRenderMode.byId(ExporterConfig.get().entityRenderMode);
            request.itemRenderMode = ItemRenderMode.byId(ExporterConfig.get().itemRenderMode);
            request.namespaces.add(namespace);
            for (String target : autoTargets) {
                Target.Kind kind = kindOf(target);
                if (kind != null) {
                    request.kinds.add(kind);
                }
            }
            for (int size : autoSizes) {
                request.sizes.add(size);
            }
            String error = ExportService.get().start(request);
            if (error != null) {
                ExporterLog.LOG.error("自动导出启动失败: {}", error);
                finish();
            }
            return;
        }
        if (!finished && !ExportService.get().isRunning()) {
            finish();
        }
        if (finished && exitWhenDone && System.currentTimeMillis() - finishedAt > 3000L) {
            ExporterLog.LOG.info("自动导出结束，关闭客户端");
            mc.stop();
        }
    }

    /**
     * quickPlay 在没有真实会话 / 某些加载器下会被跳过，这里做兜底：
     * 停在标题界面或“世界不存在”界面时，直接用 WorldOpenFlows 打开指定存档。
     */
    private static void openWorldIfIdle(Minecraft mc) {
        if (world.isBlank() || worldAttempted) {
            return;
        }
        if (mc.screen == null || mc.getOverlay() != null) {
            return;
        }
        if (mc.screen instanceof GenericMessageScreen) {
            return;
        }
        if (++worldWaitTicks < 20) {
            return;
        }
        worldAttempted = true;
        if (!mc.getLevelSource().levelExists(world)) {
            ExporterLog.LOG.warn("自动世界不存在: {}", world);
            return;
        }
        ExporterLog.LOG.info("自动打开世界 {}（当前界面 {}）", world, mc.screen.getClass().getSimpleName());
        mc.createWorldOpenFlows().openWorld(world, () -> mc.setScreen(new TitleScreen()));
    }

    private static void finish() {
        finished = true;
        finishedAt = System.currentTimeMillis();
    }

    private static void load() {
        loaded = true;
        AutoConfirmScreens.reset();
        Path path = Services.PLATFORM.gameDir().resolve("config").resolve("meowarchive-auto.json");
        ExporterLog.LOG.info("AutoExport 读取配置 {}（存在={}）", path, Files.isRegularFile(path));
        if (Files.isRegularFile(path)) {
            try {
                JsonObject json = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), JsonObject.class);
                if (json != null) {
                    namespace = json.has("namespace") ? json.get("namespace").getAsString() : "";
                    autoConfirm = !json.has("autoConfirm") || json.get("autoConfirm").getAsBoolean();
                    world = json.has("world") ? json.get("world").getAsString() : "";
                    autoTargets = targetsFrom(json);
                    autoSizes = sizesFrom(json);
                    applyExportOverrides(json);

                    exitWhenDone = json.has("exitWhenDone") && json.get("exitWhenDone").getAsBoolean();
                }
            } catch (Exception e) {
                ExporterLog.LOG.warn("读取 meowarchive-auto.json 失败: {}", e.toString());
            }
        }
        String prop = System.getProperty("meowarchive.autoNamespace", "");
        if (!prop.isBlank()) {
            namespace = prop;
            exitWhenDone = Boolean.getBoolean("meowarchive.autoExit");
        }
        String propWorld = System.getProperty("meowarchive.autoWorld", "");
        if (!propWorld.isEmpty()) {
            world = propWorld;
        }
        String propConfirm = System.getProperty("meowarchive.autoConfirm", "");
        if (!propConfirm.isEmpty()) {
            autoConfirm = Boolean.parseBoolean(propConfirm);
        }
        if (!namespace.isBlank()) {
            ExporterLog.LOG.info("自动导出已配置：namespace={}, exit={}", namespace, exitWhenDone);
        }
    }

    /** 读取 auto 配置里的 targets；缺省时保持原来的四类。 */
    private static String[] targetsFrom(JsonObject json) {
        if (!json.has("targets") || !json.get("targets").isJsonArray()) {
            return new String[]{"items", "entities", "effects", "fluids"};
        }
        JsonArray array = json.getAsJsonArray("targets");
        List<String> values = new ArrayList<>();
        for (JsonElement element : array) {
            if (element != null && !element.isJsonNull()) {
                String value = element.getAsString().trim().toLowerCase(Locale.ROOT);
                if (!value.isEmpty()) {
                    values.add(value);
                }
            }
        }
        return values.isEmpty() ? new String[]{"items", "entities", "effects", "fluids"} : values.toArray(new String[0]);
    }

    /** 读取 auto 配置里的 sizes；缺省时保持 32 / 128。 */
    private static int[] sizesFrom(JsonObject json) {
        if (!json.has("sizes") || !json.get("sizes").isJsonArray()) {
            return new int[]{32, 128};
        }
        JsonArray array = json.getAsJsonArray("sizes");
        List<Integer> values = new ArrayList<>();
        for (JsonElement element : array) {
            if (element != null && !element.isJsonNull()) {
                int size = element.getAsInt();
                if (size > 0) {
                    values.add(size);
                }
            }
        }
        if (values.isEmpty()) {
            return new int[]{32, 128};
        }
        int[] result = new int[values.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = values.get(i);
        }
        return result;
    }

    /** 把 auto 配置里的导出选项覆盖到本次运行的 ExporterConfig（不写回磁盘）。 */
    private static void applyExportOverrides(JsonObject json) {
        ExporterConfig config = ExporterConfig.get();
        if (json.has("outputDir")) {
            config.outputDir = json.get("outputDir").getAsString();
        }
        if (json.has("effectNeutral")) {
            config.effectNeutral = json.get("effectNeutral").getAsString();
        }
        if (json.has("embedIcons")) {
            config.embedIcons = json.get("embedIcons").getAsBoolean();
        }
        if (json.has("animatedIcons")) {
            config.animatedIcons = json.get("animatedIcons").getAsBoolean();
        }
        if (json.has("iconBrightness")) {
            double value = json.get("iconBrightness").getAsDouble();
            config.iconBrightness = (float) Math.max(0.5D, Math.min(3.0D, value));
        }
        if (json.has("entityRenderMode")) {
            config.entityRenderMode = EntityRenderMode.byId(json.get("entityRenderMode").getAsString()).id;
        }
        if (json.has("itemRenderMode")) {
            config.itemRenderMode = ItemRenderMode.byId(json.get("itemRenderMode").getAsString()).id;
        }
    }

    private static Target.Kind kindOf(String name) {
        if ("items".equals(name)) {
            return Target.Kind.ITEM;
        }
        if ("entities".equals(name)) {
            return Target.Kind.ENTITY;
        }
        if ("effects".equals(name)) {
            return Target.Kind.EFFECT;
        }
        if ("fluids".equals(name)) {
            return Target.Kind.FLUID;
        }
        return null;
    }
    /** 无人值守判据：配置了 world 才代表可以自动点确认框。 */
    static boolean isUnattended() {
        return world != null && !world.isEmpty();
    }

    static boolean isAutoConfirmEnabled() {
        return autoConfirm;
    }
}
