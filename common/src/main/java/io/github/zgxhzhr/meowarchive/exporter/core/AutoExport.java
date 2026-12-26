package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Locale;
import java.util.List;
import java.util.ArrayList;
import java.util.function.Function;

/**
 * 开发/回归用自动导出。存在 config/meowarchive-auto.json 时，进入世界后自动跑一次。
 * 这不是 agent 协议，只是用来在没有输入设备的情况下验证导出链路。
 */
public final class AutoExport {
    /** 自动流程退出码：0 成功，1 导出失败，2 进世界失败，3 超时，4 预检失败。 */
    private static final int EXIT_OK = 0;
    private static final int EXIT_EXPORT_FAILED = 1;
    private static final int EXIT_ENTRY_FAILED = 2;
    private static final int EXIT_TIMEOUT = 3;
    private static final int EXIT_PREFLIGHT_FAILED = 4;
    private static final String EVENTS_FILE = "events.jsonl";

    private static final Gson GSON = new Gson();
    private static final long RUN_ID = System.currentTimeMillis();
    private static boolean loaded;
    private static boolean autoConfirm = true;
    /** 自动导出可覆盖的手动选项：类型与尺寸。 */
    private static String[] autoTargets = {"items", "entities", "effects", "fluids"};
    private static int[] autoSizes = {32, 128};

    private static String namespace = "";

    /** job 里的 {@code datapack} 字段：非空时走数据包导出。 */
    private static String datapack = "";
    private static String world = "";
    private static boolean exitWhenDone;
    /** 预检可选的硬性要求；requiredMods 为空、loader 为空、minMemoryMb 为 0 时跳过对应检查。 */
    private static String[] requiredMods = new String[0];
    /** job/auto 里的 structures 字段：要顺带导出的结构命名空间，图标导出跑完后依次执行。 */
    private static String[] structureNamespaces = new String[0];
    /** job/auto 里的 biomes / dimensions 字段：同理，排在结构之后。 */
    private static String[] biomeNamespaces = new String[0];
    private static String[] dimensionNamespaces = new String[0];
    /** 三类任务按顺序摊平后的队列，元素为 {类型, 命名空间}。 */
    private static final java.util.List<String[]> structureTasks = new ArrayList<>();
    private static int structureIndex;
    private static boolean awaitingStructure;
    private static String structureError = "";
    private static String expectedLoader = "";
    private static int minMemoryMb = 1024;
    private static boolean preflightOk = true;
    private static boolean started;
    private static boolean finished;
    private static boolean exitEmitted;
    private static int exitCode = EXIT_OK;
    private static boolean worldAttempted;
    private static boolean tickLogged;
    private static boolean worldDiagLogged;
    private static int worldDiagTicks;
    private static int worldWaitTicks;
    private static int waitLogTicks;
    private static long finishedAt;
    private static int waitTicks;
    /** 配置来源：auto=config/meowarchive-auto.json，job=-Dmeowarchive.job 指定的文件。 */
    private static String configSource = "auto";
    private static String jobPath = "";
    private static String configError = "";
    /** 硬超时，0 表示不启用；心跳间隔，0 表示不写 heartbeat。 */
    private static int timeoutSeconds;
    private static int heartbeatSeconds = 30;
    private static long runStartedAt;
    private static long lastHeartbeatAt;
    private static boolean timeoutEmitted;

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
        if (namespace.isBlank() && world.isBlank() && datapack.isBlank()
                && structureTasks.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!preflightOk) {
            // 预检失败：无人值守模式下按退出码 4 收尾，否则只停用自动流程、保留客户端
            if (exitWhenDone) {
                markFinished(EXIT_PREFLIGHT_FAILED);
                maybeExit(mc);
            }
            return;
        }
        checkHeartbeat(mc);
        if (checkTimeout(mc)) {
            return;
        }
        if (mc.level == null) {
            if (!worldDiagLogged && ++worldDiagTicks > 100) {
                worldDiagLogged = true;
                ExporterLog.LOG.info("AutoExport 等待中：screen={}, overlay={}",
                        mc.screen == null ? "null" : mc.screen.getClass().getName(),
                        mc.getOverlay() == null ? "null" : mc.getOverlay().getClass().getName());
            }
            openWorldIfIdle(mc);
            maybeExit(mc);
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
            if (namespace.isBlank() && datapack.isBlank()) {
                // 只配置了 world（或只配了结构/群系/维度）时先只负责进世界，
                // 结构任务由下面的收尾分支依次启动，不会被这里提前结束掉
                started = true;
                maybeExit(mc);
                return;
            }
            started = true;
            ExporterLog.LOG.info("自动导出启动：namespace={}, targets={}", namespace, ExportService.get().total());
            ExportRequest request = new ExportRequest(ExportMode.FULL);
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
            request.entityRenderMode = EntityRenderMode.byId(ExporterConfig.get().entityRenderMode);
            request.itemRenderMode = ItemRenderMode.byId(ExporterConfig.get().itemRenderMode);
            if (!datapack.isBlank()) {
                // 显式 datapack 仍表示只导数据包，沿用 job 指定的尺寸和渲染方式。
                request.namespaces.clear();
                request.kinds.clear();
                request.kinds.add(Target.Kind.ITEM);
                request.datapackNamespaces.add(datapack);
            } else if (request.kinds.contains(Target.Kind.ITEM)) {
                request.datapackNamespaces.add(namespace);
            }
            String error = ExportService.get().start(request);
            if (error != null) {
                ExporterLog.LOG.error("自动导出启动失败: {}", error);
                JsonObject detail = new JsonObject();
                detail.addProperty("error", error);
                event("export_failed", detail);
                markFinished(EXIT_EXPORT_FAILED);
            } else {
                JsonObject detail = new JsonObject();
                detail.addProperty("namespace", datapack.isBlank() ? namespace : datapack);
                JsonArray kinds = new JsonArray();
                for (Target.Kind kind : request.kinds) {
                    kinds.add(kind.name().toLowerCase(Locale.ROOT));
                }
                detail.add("targets", kinds);
                JsonArray sizes = new JsonArray();
                for (int size : request.sizes) {
                    sizes.add(size);
                }
                detail.add("sizes", sizes);
                event("export_start", detail);
            }
            return;
        }
        if (!finished && !ExportService.get().isRunning()
                && !io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get()
                        .isRunning()) {
            if (awaitingStructure) {
                awaitingStructure = false;
                if (io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().lastFailed()) {
                    structureError = io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().lastResult();
                    ExporterLog.LOG.error("自动导出失败：{}", structureError);
                }
            }
            if (ExportService.get().cancelled()) {
                finish(EXIT_EXPORT_FAILED);
            } else if (structureIndex < structureTasks.size()) {
                // 图标导出跑完接着导结构/群系/维度，一个命名空间一个任务
                String[] task = structureTasks.get(structureIndex++);
                String ns = task[1];
                io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.Job job =
                        switch (task[0]) {
                            case "biome" ->
                                    io.github.zgxhzhr.meowarchive.exporter.structure
                                            .StructureExportService.Job.BIOME;
                            case "dimension" ->
                                    io.github.zgxhzhr.meowarchive.exporter.structure
                                            .StructureExportService.Job.DIMENSION;
                            default ->
                                    io.github.zgxhzhr.meowarchive.exporter.structure
                                            .StructureExportService.Job.STRUCTURE;
                        };
                String error = io.github.zgxhzhr.meowarchive.exporter.structure
                        .StructureExportService.get().start(job, ns);
                if (error != null) {
                    structureError = job.label + "导出启动失败 " + ns + "：" + error;
                    ExporterLog.LOG.error("自动{}导出启动失败 {}: {}", job.label, ns, error);
                } else {
                    awaitingStructure = true;
                    JsonObject detail = new JsonObject();
                    detail.addProperty("namespace", ns);
                    detail.addProperty("kind", task[0]);
                    event("structure_start", detail);
                }
            } else {
                boolean iconFailed = !ExportService.get().error().isEmpty();
                finish(iconFailed || !structureError.isEmpty() ? EXIT_EXPORT_FAILED : EXIT_OK);
            }
        }
        maybeExit(mc);
    }

    /** 追加一行 events.jsonl。写失败只记日志，绝不影响导出。 */
    static void event(String name, JsonObject detail) {
        event(null, name, detail);
    }

    /** 已启动的批次使用本轮输出目录，避免配置变动后把同一任务的日志分散到不同位置。 */
    static void event(Path output, String name, JsonObject detail) {
        JsonObject line = new JsonObject();
        line.addProperty("ts", Instant.now().toString());
        line.addProperty("run", RUN_ID);
        line.addProperty("event", name);
        line.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
        if (detail != null) {
            for (String key : detail.keySet()) {
                line.add(key, detail.get(key));
            }
        }
        try {
            Path dir = output != null ? output : ExporterConfig.get().outputPath();
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(EVENTS_FILE), GSON.toJson(line) + System.lineSeparator(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) {
            ExporterLog.LOG.warn("写入 events.jsonl 失败: {}", e.toString());
        }
    }

    /** 定期写 heartbeat，供外部 supervisor 判断进程是否卡死。 */
    private static void checkHeartbeat(Minecraft mc) {
        if (heartbeatSeconds <= 0 || runStartedAt == 0L) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastHeartbeatAt < heartbeatSeconds * 1000L) {
            return;
        }
        lastHeartbeatAt = now;
        JsonObject detail = new JsonObject();
        detail.addProperty("elapsedSeconds", (now - runStartedAt) / 1000L);
        detail.addProperty("state", currentState(mc));
        detail.addProperty("namespace", namespace);
        detail.addProperty("world", world);
        detail.addProperty("exportRunning", ExportService.get().isRunning());
        event("heartbeat", detail);
    }

    /** 硬超时：到时取消导出并走退出码 3。返回 true 表示本次 tick 已处理超时。 */
    private static boolean checkTimeout(Minecraft mc) {
        if (timeoutSeconds <= 0 || runStartedAt == 0L || finished) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - runStartedAt < timeoutSeconds * 1000L) {
            return false;
        }
        if (!timeoutEmitted) {
            timeoutEmitted = true;
            JsonObject detail = new JsonObject();
            detail.addProperty("seconds", timeoutSeconds);
            detail.addProperty("started", Instant.ofEpochMilli(runStartedAt).toString());
            detail.addProperty("elapsedSeconds", (now - runStartedAt) / 1000L);
            event("timeout", detail);
            ExporterLog.LOG.warn("自动导出超时（{} 秒），取消导出", timeoutSeconds);
            try {
                ExportService.get().cancel();
            } catch (Throwable ignored) {
            }
            if (awaitingStructure) {
                io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get().cancel();
            }
            markFinished(EXIT_TIMEOUT);
        }
        maybeExit(mc);
        return true;
    }

    private static String currentState(Minecraft mc) {
        if (finished) {
            return "finished";
        }
        if (!started) {
            return mc.level == null ? "waiting_world" : "waiting_ready";
        }
        return ExportService.get().isRunning() || awaitingStructure ? "exporting" : "finishing";
    }

    /** 收尾后统一决定退出码；只有 exitWhenDone 为真才真正关闭客户端。 */
    private static void maybeExit(Minecraft mc) {
        if (!finished || !exitWhenDone || exitEmitted) {
            return;
        }
        if (System.currentTimeMillis() - finishedAt <= 3000L) {
            return;
        }
        exitEmitted = true;
        JsonObject detail = new JsonObject();
        detail.addProperty("code", exitCode);
        event("exit", detail);
        ExporterLog.LOG.info("自动导出结束，关闭客户端（exit={}）", exitCode);
        try {
            mc.stop();
        } finally {
            System.exit(exitCode);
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
        if (mc.screen instanceof GenericDirtMessageScreen) {
            return;
        }
        if (++worldWaitTicks < 20) {
            return;
        }
        worldAttempted = true;
        try {
            if (mc.getLevelSource().levelExists(world)) {
                ExporterLog.LOG.info("自动打开世界：{}", world);
                JsonObject detail = new JsonObject();
                detail.addProperty("action", "load");
                detail.addProperty("world", world);
                event("world", detail);
                mc.createWorldOpenFlows().loadLevel(new TitleScreen(), world);
                return;
            }
            LevelSettings settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.NORMAL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            Function<RegistryAccess, WorldDimensions> dims = ra ->
                    ra.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT)
                            .value().createWorldDimensions();
            ExporterLog.LOG.info("自动新建超平坦创造世界：{}", world);
            JsonObject detail = new JsonObject();
            detail.addProperty("action", "create");
            detail.addProperty("world", world);
            event("world", detail);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, WorldOptions.defaultWithRandomSeed(), dims);
        } catch (Throwable t) {
            ExporterLog.LOG.error("自动进入世界失败: {}", t.toString());
            JsonObject detail = new JsonObject();
            detail.addProperty("world", world);
            detail.addProperty("error", t.toString());
            event("world_failed", detail);
            markFinished(EXIT_ENTRY_FAILED);
        }
    }

    private static void finish(int code) {
        if (finished) {
            return;
        }
        markFinished(code);
        JsonObject detail = new JsonObject();
        detail.addProperty("state", code == EXIT_OK ? "DONE" : "FAILED");
        detail.addProperty("cancelled", ExportService.get().cancelled());
        detail.addProperty("failed", ExportService.get().failed());
        detail.addProperty("noVisual", ExportService.get().noVisual());
        detail.addProperty("suspect", ExportService.get().suspect());
        detail.addProperty("message", structureError.isEmpty() ? ExportService.get().lastResult() : structureError);
        event("export_done", detail);
    }

    private static void markFinished(int code) {
        if (finished) {
            return;
        }
        finished = true;
        exitCode = code;
        finishedAt = System.currentTimeMillis();
    }

    private static void load() {
        loaded = true;
        AutoConfirmScreens.reset();
        Path autoPath = Services.PLATFORM.gameDir().resolve("config").resolve("meowarchive-auto.json");
        String job = System.getProperty("meowarchive.job", "").trim();
        boolean jobMode = !job.isEmpty();
        JsonObject json = null;
        if (jobMode) {
            configSource = "job";
            Path jobFile = Path.of(job);
            if (!jobFile.isAbsolute()) {
                jobFile = Services.PLATFORM.gameDir().resolve(jobFile);
            }
            jobPath = jobFile.toString();
            try {
                json = GSON.fromJson(Files.readString(jobFile, StandardCharsets.UTF_8), JsonObject.class);
                if (json == null) {
                    throw new IllegalArgumentException("job 文件为空");
                }
            } catch (Exception e) {
                configError = "job 文件不可用: " + jobFile + " (" + e + ")";
                exitWhenDone = true;
            }
            ExporterLog.LOG.info("AutoExport 读取 job 文件 {}（可用={}）", jobFile, configError.isEmpty());
        } else if (Files.isRegularFile(autoPath)) {
            ExporterLog.LOG.info("AutoExport 读取配置 {}（存在=true）", autoPath);
            try {
                json = GSON.fromJson(Files.readString(autoPath, StandardCharsets.UTF_8), JsonObject.class);
            } catch (Exception e) {
                ExporterLog.LOG.warn("读取 meowarchive-auto.json 失败: {}", e.toString());
            }
        }
        if (json != null) {
            applyConfig(json, jobMode);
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
        String propMods = System.getProperty("meowarchive.requiredMods", "");
        if (!propMods.isBlank()) {
            List<String> values = new ArrayList<>();
            for (String value : propMods.split(",")) {
                if (!value.isBlank()) {
                    values.add(value.trim());
                }
            }
            requiredMods = values.toArray(new String[0]);
        }
        String propLoader = System.getProperty("meowarchive.loader", "");
        if (!propLoader.isBlank()) {
            expectedLoader = propLoader.trim();
        }
        String propMemory = System.getProperty("meowarchive.minMemoryMb", "");
        if (!propMemory.isBlank()) {
            try {
                minMemoryMb = Math.max(0, Integer.parseInt(propMemory.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        String propTimeout = System.getProperty("meowarchive.timeoutSeconds", "");
        if (!propTimeout.isBlank()) {
            try {
                timeoutSeconds = Math.max(0, Integer.parseInt(propTimeout.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        String propHeartbeat = System.getProperty("meowarchive.heartbeatSeconds", "");
        if (!propHeartbeat.isBlank()) {
            try {
                heartbeatSeconds = Math.max(0, Integer.parseInt(propHeartbeat.trim()));
            } catch (NumberFormatException ignored) {
            }
        }

        if (!configError.isEmpty()) {
            JsonObject detail = new JsonObject();
            detail.addProperty("namespace", namespace);
            detail.addProperty("world", world);
            detail.addProperty("source", configSource);
            if (!jobPath.isEmpty()) {
                detail.addProperty("job", jobPath);
            }
            JsonArray problems = new JsonArray();
            problems.add(configError);
            detail.add("problems", problems);
            event("preflight_failed", detail);
            ExporterLog.LOG.error("自动导出配置失败：{}", configError);
            preflightOk = false;
            return;
        }

        if (!namespace.isBlank() || !world.isBlank() || !datapack.isBlank()
                || !structureTasks.isEmpty()) {
            runStartedAt = System.currentTimeMillis();
            lastHeartbeatAt = runStartedAt;
            ExporterLog.LOG.info("自动导出已配置：namespace={}, world={}, exit={}, source={}",
                    namespace, world, exitWhenDone, configSource);
            JsonObject detail = new JsonObject();
            detail.addProperty("namespace", namespace);
            detail.addProperty("world", world);
            detail.addProperty("exitWhenDone", exitWhenDone);
            detail.addProperty("source", configSource);
            if (!jobPath.isEmpty()) {
                detail.addProperty("job", jobPath);
            }
            detail.addProperty("timeoutSeconds", timeoutSeconds);
            detail.addProperty("heartbeatSeconds", heartbeatSeconds);
            JsonArray targets = new JsonArray();
            for (String target : autoTargets) {
                targets.add(target);
            }
            detail.add("targets", targets);
            JsonArray sizes = new JsonArray();
            for (int size : autoSizes) {
                sizes.add(size);
            }
            detail.add("sizes", sizes);
            event("config", detail);
            preflightOk = Preflight.run(namespace, world, exitWhenDone,
                    expectedLoader, requiredMods, minMemoryMb);
        }
    }

    /** 把 auto/job JSON 的字段应用到本次运行；job 模式下 exitWhenDone 默认 true。 */
    private static void applyConfig(JsonObject json, boolean jobMode) {
        namespace = json.has("namespace") ? json.get("namespace").getAsString() : "";
        datapack = json.has("datapack") ? json.get("datapack").getAsString() : "";
        if (namespace.isBlank() && !datapack.isBlank()) {
            namespace = datapack;
        }
        autoConfirm = !json.has("autoConfirm") || json.get("autoConfirm").getAsBoolean();
        world = json.has("world") ? json.get("world").getAsString() : "";
        autoTargets = targetsFrom(json);
        autoSizes = sizesFrom(json);
        applyExportOverrides(json);
        exitWhenDone = json.has("exitWhenDone") ? json.get("exitWhenDone").getAsBoolean() : jobMode;
        requiredMods = stringsFrom(json, "requiredMods");
        structureNamespaces = stringsFrom(json, "structures");
        biomeNamespaces = stringsFrom(json, "biomes");
        dimensionNamespaces = stringsFrom(json, "dimensions");
        structureTasks.clear();
        for (String ns : structureNamespaces) {
            structureTasks.add(new String[]{"structure", ns});
        }
        for (String ns : biomeNamespaces) {
            structureTasks.add(new String[]{"biome", ns});
        }
        for (String ns : dimensionNamespaces) {
            structureTasks.add(new String[]{"dimension", ns});
        }
        expectedLoader = json.has("loader") ? json.get("loader").getAsString().trim() : "";
        if (json.has("minMemoryMb")) {
            minMemoryMb = Math.max(0, json.get("minMemoryMb").getAsInt());
        }
        if (json.has("timeoutSeconds")) {
            timeoutSeconds = Math.max(0, json.get("timeoutSeconds").getAsInt());
        }
        if (json.has("heartbeatSeconds")) {
            heartbeatSeconds = Math.max(0, json.get("heartbeatSeconds").getAsInt());
        }
    }

    /** 读取 auto 配置里的字符串数组；缺省返回空数组。 */
    private static String[] stringsFrom(JsonObject json, String key) {
        if (!json.has(key) || !json.get(key).isJsonArray()) {
            return new String[0];
        }
        JsonArray array = json.getAsJsonArray(key);
        List<String> values = new ArrayList<>();
        for (JsonElement element : array) {
            if (element != null && !element.isJsonNull()) {
                String value = element.getAsString().trim();
                if (!value.isEmpty()) {
                    values.add(value);
                }
            }
        }
        return values.toArray(new String[0]);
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
        if (json.has("animatedFormat")) {
            config.animatedFormat = ExporterConfig.normalizeAnimatedFormat(json.get("animatedFormat").getAsString());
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
        if (json.has("resume")) {
            config.resume = json.get("resume").getAsBoolean();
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
