package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.List;
import java.util.ArrayList;

/**
 * 自动导出：仓库面向 AI 的全自动流水线入口。存在 config/meowarchive-auto.json 时，
 * 客户端按配置自动创建/载入世界，进世界后自动跑一次导出，完成后按配置退出。
 * world 字段让无人值守流程跳过主菜单手动点击；留空则由外部流程负责把客户端送进世界。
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
    private static boolean worldRequested;
    private static int menuTicks;
    private static long finishedAt;
    private static int waitTicks;
    /** 无人值守流程的硬上限：超过后无论导出是否完成都收尾，避免客户端永远卡住。 */
    private static long deadline;
    private static int timeoutSeconds = 600;

    private AutoExport() {
    }

    public static void tick() {
        if (!loaded) {
            load();
        }
        AutoConfirmScreens.onClientTick(Minecraft.getMinecraft());
        if (namespace.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (deadline == 0L) {
            deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        }
        if (!finished && System.currentTimeMillis() > deadline) {
            ExporterLog.LOG.warn("自动导出超时（{} 秒），强制收尾：started={}, running={}",
                    timeoutSeconds, started, ExportService.get().isRunning());
            writeTimeoutStatus();
            finish();
            return;
        }
        if (!started) {
            if (mc.world == null) {
                launchWorldIfConfigured(mc);
                return;
            }
            if (mc.player == null) {
                return;
            }
            if (mc.currentScreen != null) {
                // 失焦自动暂停会弹开游戏菜单并把集成服务器暂停，这里主动关掉，保证导出能继续
                if (mc.currentScreen instanceof net.minecraft.client.gui.GuiIngameMenu) {
                    mc.displayGuiScreen(null);
                }
                return;
            }
            if (++waitTicks < 40) {
                return;
            }
            started = true;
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
            mc.shutdown();
        }
    }

    /** 一次性诊断：确认资源管理器对各资源路径的可见性差异（定位语言文件读不到的原因）。 */
    private static void probeResources(Minecraft mc) {
        try {
            java.util.List<String> domains = new java.util.ArrayList<>(
                    mc.getResourceManager().getResourceDomains());
            ExporterLog.LOG.info("PROBE domains={} hasMeow={}", domains.size(),
                    domains.contains("meowarchive"));
        } catch (Throwable e) {
            ExporterLog.LOG.info("PROBE domains error: {}", e.toString());
        }
        probeOne(mc, "models/item/miao_wu_ji.json");
        probeOne(mc, "textures/items/miao_wu_ji.png");
        probeOne(mc, "lang/zh_cn.lang");
        try {
            ExporterLog.LOG.info("PROBE i18n={}", net.minecraft.util.text.translation.I18n
                    .translateToLocal("item.meowarchive.miao_wu_ji.name"));
        } catch (Throwable e) {
            ExporterLog.LOG.info("PROBE i18n error: {}", e.toString());
        }
    }

    private static void probeOne(Minecraft mc, String path) {
        try {
            boolean ok = mc.getResourceManager().getResource(
                    new net.minecraft.util.ResourceLocation("meowarchive", path)) != null;
            ExporterLog.LOG.info("PROBE {} -> {}", path, ok);
        } catch (Throwable e) {
            ExporterLog.LOG.info("PROBE {} error: {}", path, e.toString());
        }
    }

    private static void finish() {
        finished = true;
        finishedAt = System.currentTimeMillis();
    }

    /** 超时时补一份 FAILED 状态，外部自动化流程读取 status.json 即可判定失败，而不是无期限等待。 */
    private static void writeTimeoutStatus() {
        try {
            JsonObject o = new JsonObject();
            o.addProperty("state", "FAILED");
            o.addProperty("message", "自动导出超时（" + timeoutSeconds + " 秒）"
                    + (started ? "，导出未能在时限内完成" : "，未能进入世界或启动导出"));
            o.addProperty("timeoutSeconds", timeoutSeconds);
            o.addProperty("started", started);
            Path dir = io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig.get().outputPath();
            Files.createDirectories(dir);
            Files.write(dir.resolve("status.json"), GSON.toJson(o).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            ExporterLog.LOG.warn("写入超时状态失败: {}", e.toString());
        }
    }

    /** 配置了 world 且停在主菜单时，自动创建（不存在则新建）并进入该存档，全程创造模式避免被打断。 */
    private static void launchWorldIfConfigured(Minecraft mc) {
        if (world.isEmpty() || worldRequested) {
            return;
        }
        if (!(mc.currentScreen instanceof GuiMainMenu)) {
            return;
        }
        if (++menuTicks < 40) {
            return;
        }
        worldRequested = true;
        ExporterLog.LOG.info("自动创建/载入世界：{}", world);
        mc.launchIntegratedServer(world, world,
                new WorldSettings(0L, GameType.CREATIVE, true, false, WorldType.DEFAULT));
    }

    private static void load() {
        loaded = true;
        AutoConfirmScreens.reset();
        Path path = ClientPlatform.configDir().resolve("meowarchive-auto.json");
        if (Files.isRegularFile(path)) {
            try {
                String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                JsonObject json = GSON.fromJson(text, JsonObject.class);
                if (json != null) {
                    namespace = json.has("namespace") ? json.get("namespace").getAsString() : "";
                    autoConfirm = !json.has("autoConfirm") || json.get("autoConfirm").getAsBoolean();
                    world = json.has("world") ? json.get("world").getAsString() : "";
                    autoTargets = targetsFrom(json);
                    autoSizes = sizesFrom(json);
                    applyExportOverrides(json);

                    exitWhenDone = json.has("exitWhenDone") && json.get("exitWhenDone").getAsBoolean();
                    if (json.has("timeoutSeconds")) {
                        timeoutSeconds = Math.max(10, json.get("timeoutSeconds").getAsInt());
                    }
                }
            } catch (Exception e) {
                ExporterLog.LOG.warn("读取 meowarchive-auto.json 失败: {}", e.toString());
            }
        }
        String prop = System.getProperty("meowarchive.autoNamespace", "");
        if (!prop.isEmpty()) {
            namespace = prop;
            exitWhenDone = Boolean.getBoolean("meowarchive.autoExit");
        }
        String timeoutProp = System.getProperty("meowarchive.autoTimeoutSeconds", "");
        if (!timeoutProp.isEmpty()) {
            try {
                timeoutSeconds = Math.max(10, Integer.parseInt(timeoutProp.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        String propWorld = System.getProperty("meowarchive.autoWorld", "");
        if (!propWorld.isEmpty()) {
            world = propWorld;
        }
        String propConfirm = System.getProperty("meowarchive.autoConfirm", "");
        if (!propConfirm.isEmpty()) {
            autoConfirm = Boolean.parseBoolean(propConfirm);
        }
        if (!namespace.isEmpty()) {
            ExporterLog.LOG.info("自动导出已配置：namespace={}, exit={}, timeout={}s",
                    namespace, exitWhenDone, timeoutSeconds);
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
