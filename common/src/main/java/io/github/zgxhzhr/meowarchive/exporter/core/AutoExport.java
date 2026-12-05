package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.Difficulty;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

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
    private static boolean worldAttempted;
    private static int worldWaitTicks;
    private static boolean started;
    private static boolean finished;
    private static long finishedAt;
    private static int waitTicks;

    private AutoExport() {
    }

    public static void tick() {
        if (!loaded) {
            load();
        }
        AutoConfirmScreens.onClientTick(Minecraft.getInstance());
        if (namespace.isBlank() && world.isBlank()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!started) {
            if (mc.level == null) {
                // quickPlay 在没有真实会话 / 从启动器直接点启动时不会生效，
                // 这里在标题界面兜底：存档存在就打开，不存在就用创造模式新建。
                openOrCreateWorld(mc);
                return;
            }
            // 失焦自动暂停会弹开暂停菜单并把集成服务器挂起，主动关掉，保证导出能继续
            if (mc.screen instanceof PauseScreen) {
                mc.setScreen(null);
                return;
            }
            if (mc.player == null || mc.screen != null) {
                return;
            }
            if (++waitTicks < 40) {
                return;
            }
            started = true;
            ExportRequest request = new ExportRequest(ExportMode.FULL);
            request.entityRenderMode = io.github.zgxhzhr.meowarchive.exporter.core.EntityRenderMode
                    .byId(ExporterConfig.get().entityRenderMode);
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
     * 停在标题界面且没有世界时自动进入：存档存在就直接读，不存在就用创造模式新建。
     * 供没有 quickPlay 参数（例如从启动器直接点启动）的无人值守导出使用。
     */
    private static void openOrCreateWorld(Minecraft mc) {
        if (world.isBlank() || worldAttempted) {
            return;
        }
        // 只在标题界面动手，避免打断加载 / 保存等过渡界面
        if (!(mc.screen instanceof TitleScreen) || mc.getOverlay() != null) {
            return;
        }
        if (++worldWaitTicks < 40) {
            return;
        }
        worldAttempted = true;
        try {
            if (mc.getLevelSource().levelExists(world)) {
                ExporterLog.LOG.info("自动打开世界：{}", world);
                mc.createWorldOpenFlows().openWorld(world, () -> mc.setScreen(new TitleScreen()));
                return;
            }
            LevelSettings settings = new LevelSettings(
                    world,
                    GameType.CREATIVE,
                    false,
                    Difficulty.NORMAL,
                    true,
                    new GameRules(FeatureFlags.VANILLA_SET),
                    WorldDataConfiguration.DEFAULT);
            ExporterLog.LOG.info("自动新建世界（创造模式）：{}", world);
            mc.createWorldOpenFlows().createFreshLevel(
                    world,
                    settings,
                    WorldOptions.defaultWithRandomSeed(),
                    WorldPresets::createNormalWorldDimensions,
                    new TitleScreen());
        } catch (Throwable t) {
            ExporterLog.LOG.error("自动进入世界失败: {}", t.toString());
        }
    }

    private static void finish() {
        finished = true;
        finishedAt = System.currentTimeMillis();
    }

    private static void load() {
        loaded = true;
        AutoConfirmScreens.reset();
        Path path = Services.PLATFORM.gameDir().resolve("config").resolve("meowarchive-auto.json");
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
            config.entityRenderMode = json.get("entityRenderMode").getAsString();
        }
        if (json.has("itemRenderMode")) {
            config.itemRenderMode = json.get("itemRenderMode").getAsString();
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
