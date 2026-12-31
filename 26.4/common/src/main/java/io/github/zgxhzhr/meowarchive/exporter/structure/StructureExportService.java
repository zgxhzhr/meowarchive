package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExportHud;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * 结构导出编排：枚举 → 模板直读或游戏生成 → 模型与资源合成 → JSON 和单文件 HTML。
 *
 * <p>服务端工作通过 {@code server.submit} 异步跑，客户端每个 tick 检查一次结果，
 * 不阻塞主线程；每个结构一帧，界面始终可用。
 */
public final class StructureExportService {
    private static final StructureExportService INSTANCE = new StructureExportService();

    private enum Phase {
        IDLE, LIST, CAPTURE, BUILD
    }

    /** 三类导出任务：共用同一套抓取→烘焙→落盘流程，只是枚举源与输出目录不同。 */
    public enum Job {
        STRUCTURE("结构", "structures", "_structures"),
        BIOME("群系", "biomes", "_biomes"),
        DIMENSION("维度", "dimensions", "_dimensions");

        public final String label;
        /** 预览页与 json 落的子目录。 */
        final String folder;
        /** 汇总 jsonl 的后缀：<命名空间>_biomes.jsonl 之类。 */
        final String suffix;

        Job(String label, String folder, String suffix) {
            this.label = label;
            this.folder = folder;
            this.suffix = suffix;
        }
    }

    private record Task(Job job, String namespace) {
    }

    /** 一次枚举的任务快照：整体/裸模板列表、直接追加记录、最终追加模板 ID 列表与拼接计划。 */
    private record Listing(List<Identifier> ids, List<InjectedParts.Injection> direct, LinkedParts.Plan parts) {
    }

    private Phase phase = Phase.IDLE;
    private boolean running;
    private boolean cancelRequested;
    private String lastResult = "";
    private long lastResultAt;
    private boolean lastFailed;
    private Job job = Job.STRUCTURE;
    private String namespace = "";
    private CompletableFuture<Listing> listFuture;
    private CompletableFuture<StructureData> captureFuture;
    private CompletableFuture<TerrainSurvey> surveyFuture;
    private TerrainSurvey survey;
    private StructureData terrainFallback;
    private List<Identifier> ids = new ArrayList<>();
    /** true = 整体结构（worldgen/structure 展开），false = 裸模板（structures/*.nbt）。 */
    private boolean wholeStructure = true;
    private boolean fallbackTried;
    /** 整体结构跑完后接着导出的「被追加进现有池子」的部件。 */
    private LinkedParts.Plan parts = LinkedParts.Plan.EMPTY;
    /** 本次任务快照中的直接追加记录；与最终模板 ID 列表分开保存，不共享可变状态。 */
    private List<InjectedParts.Injection> direct = List.of();
    private boolean partMode;
    private boolean partsTried;
    private int index;
    private String current = "";
    private String message = "";
    private final List<String> failures = new ArrayList<>();
    private final List<String[]> written = new ArrayList<>();
    private int doneCount;
    private long startedAt;
    private Path output;
    private StructureData data;
    /** 26.x 的图标回读是异步的：烘焙拆成跨帧的状态机，正在等的那一份放在这里。 */
    private StructureModelBuilder.Build build;
    private StructureData buildData;
    /** 勾选结构/群系/维度导出时，等图标导出跑完再依次开始的任务队列。 */
    private final ArrayDeque<Task> pending = new ArrayDeque<>();
    /** 汇总 jsonl 先写临时文件，完整结束后原子替换，取消时保留旧文件。 */
    private StructureSummary summary;
    private static final com.google.gson.Gson GSON =
            new com.google.gson.GsonBuilder().disableHtmlEscaping().create();

    private StructureExportService() {
    }

    public static StructureExportService get() {
        return INSTANCE;
    }

    public synchronized boolean isRunning() {
        return running;
    }

    /** 是否还有排队的结构 / 群系 / 维度任务等待执行。 */
    public synchronized boolean hasPending() {
        return !pending.isEmpty();
    }

    /** 最近一次结束的结果（完成 / 中断 / 失败），供导出界面空闲时展示。 */
    public synchronized String lastResult() {
        return lastResult;
    }

    public synchronized long lastResultAt() {
        return lastResultAt;
    }

    public synchronized boolean lastFailed() {
        return lastFailed;
    }

    /** 中断当前任务，同时清空尚未开始的排队任务。 */
    public synchronized void cancel() {
        boolean hadPending = !pending.isEmpty();
        pending.clear();
        if (running) {
            cancelRequested = true;
        } else if (hadPending) {
            lastResult = "已中断排队中的结构 / 群系 / 维度导出";
            lastResultAt = System.currentTimeMillis();
        }
    }

    /** 启动一次结构导出；返回错误信息，成功返回 null。 */
    public synchronized String start(String ns) {
        return start(Job.STRUCTURE, ns);
    }

    /** 启动一次指定类型的导出（结构 / 群系 / 维度）。 */
    public synchronized String start(Job type, String ns) {
        if (running) {
            return "已有导出任务在运行";
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return "请先进入一个世界";
        }
        if (mc.getSingleplayerServer() == null) {
            return "结构导出需要单人游戏（借助集成服务器放置结构）";
        }
        if (ns == null || ns.isBlank()) {
            return "请指定要导出的命名空间";
        }
        job = type;
        namespace = ns;
        running = true;
        closeSummary();
        cancelRequested = false;
        phase = Phase.LIST;
        listFuture = null;
        captureFuture = null;
        surveyFuture = null;
        survey = null;
        terrainFallback = null;
        ids = new ArrayList<>();
        wholeStructure = true;
        fallbackTried = false;
        parts = LinkedParts.Plan.EMPTY;
        direct = List.of();
        partMode = false;
        partsTried = false;
        written.clear();
        failures.clear();
        index = 0;
        doneCount = 0;
        build = null;
        buildData = null;
        current = "";
        message = "正在枚举" + job.label + "…";
        startedAt = System.currentTimeMillis();
        output = ExporterConfig.get().outputPath();
        ExporterLog.LOG.info("{}导出开始：{}", job.label, namespace);
        return null;
    }

    /**
     * 只导出指定的单个群系或维度（对应游戏内指令 /meowarchive biome|dimension &lt;id&gt;）。
     * 不经过命名空间枚举，直接把目标放进抓取队列；其余抓取、地貌扩展、建模与落盘流程与批量导出完全相同。
     * 目标是否存在按与批量导出相同的枚举结果判断（群系注册表 / 维度表与已加载维度）。
     */
    public synchronized String startTarget(Job type, Identifier target) {
        if (running) {
            return "已有导出任务在运行";
        }
        if (type == Job.STRUCTURE) {
            return "指定单个结构请使用 /meowarchive structure <namespace>";
        }
        if (target == null) {
            return "请指定要导出的" + type.label + " ID";
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return "请先进入一个世界";
        }
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return "导出需要单人游戏（借助集成服务器采样地貌）";
        }
        try {
            if (type == Job.BIOME
                    && !WorldCapture.listBiomes(server, target.getNamespace()).contains(target)) {
                return "群系不存在：" + target;
            }
            if (type == Job.DIMENSION
                    && !WorldCapture.listDimensions(server, target.getNamespace()).contains(target)) {
                return "维度不存在：" + target;
            }
        } catch (RuntimeException failure) {
            return "无法读取注册表：" + failure.getMessage();
        }
        job = type;
        namespace = target.getNamespace();
        running = true;
        cancelRequested = false;
        // 跳过 LIST：目标已确定，直接进入抓取阶段。
        phase = Phase.CAPTURE;
        listFuture = null;
        captureFuture = null;
        surveyFuture = null;
        survey = null;
        terrainFallback = null;
        direct = List.of();
        build = null;
        buildData = null;
        closeSummary();
        ids = new ArrayList<>();
        ids.add(target);
        wholeStructure = true;
        fallbackTried = false;
        parts = LinkedParts.Plan.EMPTY;
        partMode = false;
        partsTried = false;
        written.clear();
        failures.clear();
        index = 0;
        doneCount = 0;
        current = target.toString();
        message = "正在导出" + job.label + "：" + target;
        startedAt = System.currentTimeMillis();
        output = ExporterConfig.get().outputPath();
        ExporterLog.LOG.info("{}导出开始：{}", job.label, target);
        return null;
    }

    /** 指令入口：接受 命名空间:路径 形式的字符串，解析失败时返回错误提示。 */
    public synchronized String startTarget(Job type, String raw) {
        if (type == Job.STRUCTURE) {
            return "指定单个结构请使用 /meowarchive structure <namespace>";
        }
        if (raw == null || raw.trim().isEmpty()) {
            return "请指定要导出的" + type.label + " ID";
        }
        Identifier target = Identifier.tryParse(raw.trim());
        if (target == null) {
            return "无效的 ID，格式应为 命名空间:路径";
        }
        return startTarget(type, target);
    }

    /** 排队：图标导出结束后，按 jobs 的顺序把这些命名空间排成任务依次执行。 */
    public synchronized void queueAfterIcons(Collection<String> namespaces, Collection<Job> jobs) {
        pending.clear();
        for (Job type : jobs) {
            for (String ns : namespaces) {
                pending.add(new Task(type, ns));
            }
        }
    }

    /** 按任务类型分别排队：每类只导出实际提供该内容的命名空间。 */
    public synchronized void queueAfterIcons(
            java.util.Map<Job, ? extends Collection<String>> jobsByType) {
        pending.clear();
        for (var entry : jobsByType.entrySet()) {
            for (String ns : entry.getValue()) {
                pending.add(new Task(entry.getKey(), ns));
            }
        }
    }

    public synchronized void tick() {
        if (!running) {
            // 图标导出还在跑就等它跑完，再接着导结构
            if (!pending.isEmpty() && !ExportService.get().isRunning()) {
                Task next = pending.poll();
                if (next != null) {
                    String error = start(next.job(), next.namespace());
                    if (error != null) {
                        ExporterLog.LOG.warn("{}导出启动失败 {}: {}", next.job().label,
                                next.namespace(), error);
                        lastResult = next.job().label + "导出无法开始：" + error;
                        lastResultAt = System.currentTimeMillis();
                    }
                }
            }
            return;
        }
        if (cancelRequested) {
            finish(job.label + "导出已中断（已完成 " + doneCount + " 个）");
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            finish("服务器已停止，结构导出中止");
            return;
        }
        try {
            switch (phase) {
                case LIST -> tickList(server);
                case CAPTURE -> tickCapture(server);
                // BUILD 需要离屏渲染，挪到渲染阶段（onHudRender）做
                default -> {
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.error("{}导出异常", job.label, t);
            finish(job.label + "导出失败：" + t.getMessage());
        }
    }

    private void tickList(MinecraftServer server) {
        if (listFuture == null) {
            Job type = job;
            String ns = namespace;
            boolean whole = wholeStructure;
            listFuture = server.submit(() -> {
                List<Identifier> listed = switch (type) {
                    case STRUCTURE -> whole
                            ? StructureCapture.listStructures(server, ns)
                            : StructureCapture.listTemplates(server, ns);
                    case BIOME -> WorldCapture.listBiomes(server, ns);
                    case DIMENSION -> WorldCapture.listDimensions(server, ns);
                };
                if (type != Job.STRUCTURE || (whole && listed.isEmpty())) {
                    return new Listing(listed, List.of(), LinkedParts.Plan.EMPTY);
                }
                List<InjectedParts.Injection> found;
                try {
                    found = InjectedParts.scan(server, ns);
                } catch (Throwable t) {
                    ExporterLog.LOG.warn("{}追加部件扫描失败，跳过：{}", ns, t.toString());
                    found = List.of();
                }
                for (InjectedParts.Injection injection : found) {
                    ExporterLog.LOG.info("追加部件：{} +{} {}", injection.pool(),
                            injection.count(), injection.template());
                }
                try {
                    return new Listing(listed, found, LinkedParts.expand(server, found));
                } catch (RuntimeException | LinkageError failure) {
                    ExporterLog.LOG.warn("追加部件连接扫描失败，保留直接追加项", failure);
                    var roots = found.stream().map(InjectedParts.Injection::template).distinct().toList();
                    return new Listing(listed, found, new LinkedParts.Plan(roots, java.util.Map.of()));
                }
            });
            return;
        }
        if (!listFuture.isDone()) {
            return;
        }
        Listing listing = listFuture.join();
        listFuture = null;
        parts = listing.parts();
        direct = listing.direct();
        ids = wholeStructure ? listing.ids() : parts.standalone(listing.ids());
        if (ids.isEmpty() && parts.templates().isEmpty()) {
            if (job == Job.STRUCTURE && wholeStructure && !fallbackTried) {
                // 没有 worldgen 定义的模组只能退回到裸模板
                fallbackTried = true;
                wholeStructure = false;
                message = "没有整体结构定义，改用裸模板";
                return;
            }
            finish("命名空间 " + namespace + " 里没有可导出的" + job.label);
            return;
        }
        message = switch (job) {
            case STRUCTURE -> wholeStructure ? "共 " + ids.size() + " 个整体结构"
                    : "共 " + ids.size() + " 个裸模板";
            case BIOME -> "共 " + ids.size() + " 个群系";
            case DIMENSION -> "共 " + ids.size() + " 个维度";
        };
        phase = Phase.CAPTURE;
    }

    private void tickCapture(MinecraftServer server) {
        if (index >= ids.size()) {
            if (job != Job.STRUCTURE) {
                finish(job.label + "导出完成：" + doneCount + " 个 → " + output, true);
                return;
            }
            if (wholeStructure && !partMode && doneCount == 0 && !fallbackTried) {
                // 自定义 worldgen 和模板可能不同名。仅在整体结构一条都没产出时，
                // 以模板自身的 ID 另行导出，避免把无关模板冒充为某座结构。
                fallbackTried = true;
                wholeStructure = false;
                index = 0;
                phase = Phase.LIST;
                message = "整体结构生成失败，尝试直接读取模板";
                return;
            }
            if (!partsTried) {
                partsTried = true;
                List<Identifier> queue = parts.queue();
                if (!wholeStructure) queue.removeAll(ids);
                if (!queue.isEmpty()) {
                    // 整体结构不动，追加件单独成页
                    partMode = true;
                    ids = queue;
                    index = 0;
                    message = "共 " + queue.size() + " 个追加部件";
                    phase = Phase.CAPTURE;
                    return;
                }
            }
            finish(job.label + "导出完成：" + doneCount + " 个 → " + output, true);
            return;
        }
        if (surveyFuture != null) {
            if (!surveyFuture.isDone()) return;
            survey = surveyFuture.join();
            if (survey != null) terrainFallback = data;
            surveyFuture = null;
            if (survey == null) {
                phase = Phase.BUILD;
                return;
            }
        }
        if (survey != null && captureFuture == null) {
            message = survey.progress();
            captureFuture = server.submit(survey::step);
            return;
        }
        if (captureFuture == null) {
            current = ids.get(index).toString();
            Identifier id = ids.get(index);
            boolean whole = wholeStructure && !partMode;
            var join = partMode ? parts.joins().get(id) : null;
            Job type = job;
            captureFuture = server.submit(() -> switch (type) {
                case STRUCTURE -> {
                    if (whole) yield StructureCapture.captureStructure(server, id);
                    if (join != null) {
                        try {
                            yield join.assemble(id, server.getStructureTemplateManager()::get,
                                    server.registryAccess().lookupOrThrow(
                                            net.minecraft.core.registries.Registries.BLOCK));
                        } catch (RuntimeException | LinkageError failure) {
                            ExporterLog.LOG.warn("街道 {} 与 {} 拼接失败，分别导出", join.street(), id, failure);
                        }
                    }
                    yield StructureCapture.captureTemplate(server, id);
                }
                case BIOME -> WorldCapture.captureBiome(server, id);
                case DIMENSION -> WorldCapture.captureDimension(server, id);
            });
            return;
        }
        if (!captureFuture.isDone()) {
            return;
        }
        try {
            data = captureFuture.join();
            captureFuture = null;
            if (survey != null) {
                if (data == null) return;
                survey = null;
            } else if (job != Job.STRUCTURE && !data.terrainMissing) {
                StructureData small = data;
                boolean dimension = job == Job.DIMENSION;
                surveyFuture = server.submit(() -> {
                    try {
                        return TerrainSurvey.begin(server, small, dimension);
                    } catch (RuntimeException | LinkageError failure) {
                        ExporterLog.LOG.warn("地貌扩展失败 {}，保留中心切片", small.id, failure);
                        return null;
                    }
                });
                return;
            }
            phase = Phase.BUILD;
        } catch (Throwable t) {
            captureFuture = null;
            survey = null;
            terrainFallback = null;
            failures.add(current + "：" + rootMessage(t));
            ExporterLog.LOG.warn("{}抓取失败 {}: {}", job.label, current, rootMessage(t));
            if (job == Job.STRUCTURE) {
                writeFailedSummaryLine(ids.get(index));
            }
            index++;
            phase = Phase.CAPTURE;
        }
    }

    private void tickBuild() throws Exception {
        StructureModelBuilder.Result result;
        try {
            if (data != null) {
                buildData = data;
                data = null;
                build = StructureModelBuilder.start(buildData);
            }
            if (build == null || buildData == null) {
                phase = Phase.CAPTURE;
                return;
            }
            result = build.tick();
        } catch (RuntimeException | LinkageError failure) {
            if (job != Job.STRUCTURE || buildData == null) throw failure;
            // 丢弃本次失败的半成品，重新构造图集与面片，不复用上条记录或磁盘旧文件。
            build = null;
            ExporterLog.LOG.warn("结构 {} 模型构建失败，改从资源合成", current, failure);
            result = StructureModelBuilder.fromResources(buildData, Minecraft.getInstance().getResourceManager());
        }
        if (result == null) {
            return;
        }
        StructureData snapshot = buildData;
        build = null;
        buildData = null;
        try {
            Path dir = output.resolve(namespace).resolve(job.folder);
            String rel = partMode
                    ? "parts/" + snapshot.id.getNamespace() + "/"
                            + snapshot.id.getPath().replace('/', '_') + ".html"
                    : snapshot.id.getPath().replace('/', '_') + ".html";
            String name = rel.substring(0, rel.length() - ".html".length());
            Path html = dir.resolve(rel);
            String payload = StructureHtmlWriter.writePacked(html, dir.resolve(name + ".json"), result);
            if (result.json.has("missingModels")) {
                ExporterLog.LOG.warn("结构 {} 有 {} 个状态缺少几何，已保留坐标和状态数据", snapshot.id,
                        result.json.getAsJsonArray("missingModels").size());
            }
            boolean summarized = writeSummaryLine(snapshot, payload);
            if (partMode && summarized) parts.afterWrite(ids, snapshot);
            String source = snapshot.meta != null && snapshot.meta.has("terrainSource")
                    && snapshot.meta.getAsJsonObject("terrainSource").has("label")
                    ? " · " + snapshot.meta.getAsJsonObject("terrainSource").get("label").getAsString() : "";
            boolean inactive = snapshot.templateSource != null && snapshot.templateSource.has("registered")
                    && !snapshot.templateSource.get("registered").getAsBoolean();
            if (snapshot.generation != null && snapshot.generation.has("possiblyIncomplete")) {
                source += " · 可能不完整";
            }
            if (snapshot.templateSource != null && snapshot.templateSource.has("marker")) source += " · 标记触发，按主体模板预览";
        if (snapshot.templateSource != null && snapshot.templateSource.has("missingBlocks")) {
                source += " · 缺失方块 " + snapshot.templateSource.getAsJsonObject("missingBlocks").size() + " 格";
            }
            written.add(new String[]{rel, snapshot.id.toString(),
                    snapshot.terrainMissing
                            ? job.label + "定义（无地形样本）"
                            : snapshot.sizeX + " × " + snapshot.sizeY + " × " + snapshot.sizeZ
                                    + " · " + snapshot.nonAirCount + " 方块" + source
                                    + (inactive ? " · 未注册，仅模板预览" : "")});
            doneCount++;
        } catch (Throwable t) {
            failures.add(current + "：" + rootMessage(t));
            ExporterLog.LOG.warn("{}写入失败 {}: {}", job.label, current, rootMessage(t));
        }
        index++;
        phase = Phase.CAPTURE;
        progressHint();
    }

    /** 单个结构烘焙失败只跳过这一条，记录失败并继续后面的结构，不终止整批导出。 */
    private void failBuild(Throwable t) {
        Identifier failed = index < ids.size() ? ids.get(index) : null;
        String label = failed == null ? current : failed.toString();
        failures.add(label + "：" + rootMessage(t));
        ExporterLog.LOG.warn("{}失败：{}", job.label, label + "：" + rootMessage(t), t);
        if (job == Job.STRUCTURE && failed != null) {
            writeFailedSummaryLine(failed);
        }
        build = null;
        buildData = null;
        data = null;
        index++;
        phase = Phase.CAPTURE;
        progressHint();
    }

    /**
     * 追加一行汇总 jsonl：名称、英文名、注册名、类别，外加这份内容自身的 json。
     *
     * <p>逐条写盘，不缓存整张表；单条含内联图集，结构大时可能几 MB，
     * 边生成边写能避免峰值内存翻倍。
     */
    private boolean writeSummaryLine(StructureData snapshot, String payload) {
        try {
            if (summary == null) {
                // 和 _items.json / _entities.json 放在同一层，方便按命名空间整体取用
                summary = new StructureSummary(output.resolve(namespace).resolve(namespace + job.suffix + ".jsonl"));
            }
            com.google.gson.JsonObject line = new com.google.gson.JsonObject();
            line.addProperty("name", localizedName(snapshot.id));
            line.addProperty("Englishname", snapshot.id.getPath());
            line.addProperty("registerName", snapshot.id.toString());
            // 区分来源：整体结构 / 拼图结构 / 裸模板 / 附加部件 / 群系 / 维度
            String kind = kindOf(snapshot);
            line.addProperty("kind", kind);
            line.addProperty("kindName", KIND_NAMES.getOrDefault(kind, kind));
            // 结构沿用 structure 键，群系与维度用 data，避免和方块体素混淆
            line.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
            StructureSummary.addPayload(line, job == Job.STRUCTURE, payload);
            summary.append(line);
            return true;
        } catch (Exception e) {
            ExporterLog.LOG.warn("{}汇总 jsonl 写入失败 {}: {}", job.label, snapshot.id, e.toString());
            return false;
        }
    }

    /** 结构抓取或展开失败时也占一行汇总，保留名称与注册名，后续字段留空。 */
    private void writeFailedSummaryLine(Identifier id) {
        try {
            if (summary == null) {
                summary = new StructureSummary(output.resolve(namespace).resolve(namespace + job.suffix + ".jsonl"));
            }
            com.google.gson.JsonObject line = new com.google.gson.JsonObject();
            line.addProperty("name", localizedName(id));
            line.addProperty("Englishname", id.getPath());
            line.addProperty("registerName", id.toString());
            line.addProperty("kind", "");
            line.addProperty("kindName", "");
            line.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
            line.add("structure", new com.google.gson.JsonObject());
            summary.append(line);
        } catch (Exception e) {
            ExporterLog.LOG.warn("{}汇总 jsonl 写入失败 {}: {}", job.label, id, e.toString());
        }
    }

    /** kind 的中文可读名，机器筛选用 kind，人看用 kindName。 */
    private static final java.util.Map<String, String> KIND_NAMES = java.util.Map.of(
            "structure", "结构",
            "jigsaw", "拼图结构",
            "template", "模板",
            "part", "附加部件",
            "biome", "群系",
            "dimension", "维度");

    /** 判定这一条属于哪一类：拼图结构、普通结构、裸模板、附加部件、群系、维度。 */
    private String kindOf(StructureData snapshot) {
        if (job == Job.BIOME) {
            return "biome";
        }
        if (job == Job.DIMENSION) {
            return "dimension";
        }
        if (partMode) {
            return "part";
        }
        if (!wholeStructure) {
            return "template";
        }
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null) {
            net.minecraft.world.level.levelgen.structure.Structure structure = server.registryAccess()
                    .lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE)
                    .getValue(snapshot.id);
            if (structure != null
                    && structure.type() == net.minecraft.world.level.levelgen.structure.StructureType.JIGSAW) {
                return "jigsaw";
            }
        }
        return "structure";
    }

    /**
     * 官方译名：结构查 `structure.<路径>`，群系查 `biome.<命名空间>.<路径>`，
     * 维度查 `dimension.<命名空间>.<路径>`；查不到退回路径。
     */
    private String localizedName(Identifier id) {
        String path = id.getPath();
        String key = switch (job) {
            case STRUCTURE -> "structure." + path.replace('/', '.');
            case BIOME -> "biome." + id.getNamespace() + "." + path.replace('/', '.');
            case DIMENSION -> "dimension." + id.getNamespace() + "." + path.replace('/', '.');
        };
        try {
            String value = net.minecraft.locale.Language.getInstance().getOrDefault(key);
            return value.equals(key) ? path : value;
        } catch (Throwable t) {
            return path;
        }
    }

    private void closeSummary() {
        try (StructureSummary pending = summary) {
            // 未完整结束时直接丢弃临时文件，旧汇总保持原样。
        } catch (Exception e) {
            ExporterLog.LOG.warn("汇总 jsonl 关闭失败: {}", e.toString());
        }
        summary = null;
    }

    /** 底栏/动作栏提示当前进度。 */
    private void progressHint() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        mc.player.sendOverlayMessage(Component.literal(
                job.label + "导出 " + doneCount + "/" + ids.size() + "：" + current));
    }

    private void finish(String text) {
        finish(text, false);
    }

    private void finish(String text, boolean completed) {
        try (StructureSummary pendingSummary = summary) {
            if (completed && pendingSummary != null) {
                pendingSummary.commit();
            }
        } catch (Exception e) {
            completed = false;
            text = job.label + "汇总处理失败：" + e.getMessage();
            ExporterLog.LOG.error(text, e);
        }
        summary = null;
        if (completed) {
            try {
                StructureHtmlWriter.updateIndex(output, namespace, job, written);
            } catch (Exception e) {
                ExporterLog.LOG.warn("{}索引页写入失败: {}", job.label, e.toString());
            }
        }
        message = text;
        lastFailed = !completed || !failures.isEmpty();
        String suffix = failures.isEmpty() ? "" : "，失败 " + failures.size() + " 个";
        lastResult = text + suffix;
        lastResultAt = System.currentTimeMillis();
        running = false;
        cancelRequested = false;
        phase = Phase.IDLE;
        build = null;
        buildData = null;
        data = null;
        listFuture = null;
        captureFuture = null;
        parts = LinkedParts.Plan.EMPTY;
        direct = List.of();

        surveyFuture = null;
        survey = null;
        terrainFallback = null;
        ids = new ArrayList<>();
        index = 0;
        ExporterLog.LOG.info("{}导出结束：{}，失败 {} 个，耗时 {} ms", job.label, text,
                failures.size(), System.currentTimeMillis() - startedAt);
        for (String failure : failures) {
            ExporterLog.LOG.warn("{}失败：{}", job.label, failure);
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendSystemMessage(Component.literal(text + suffix));
        }
    }

    private static String rootMessage(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    /** 进度 0~1，供界面状态栏与 HUD 共用。 */
    public synchronized double progressFraction() {
        int total = ids.size();
        double partial = survey != null ? survey.fraction() : terrainFallback != null ? 0.9 : 0.0;
        return total <= 0 ? 0 : Math.min(1.0, (index + partial) / total);
    }

    public synchronized int done() {
        return doneCount;
    }

    public synchronized int total() {
        return ids.size();
    }

    /** 当前正在处理的结构；还没轮到具体结构时退回阶段说明。 */
    public synchronized String currentLabel() {
        return current.isEmpty() ? message : current;
    }

    /** 状态栏里「· 」后面的阶段说明。 */
    public synchronized String phaseText() {
        return message;
    }

    /**
     * 结构烘焙放在渲染阶段：方块实体渲染器要真的走一遍离屏绘制，
     * 而在 tick 阶段读回的 framebuffer 是空的，只能在这一帧里做。
     */
    public synchronized void onHudRender(GuiGraphicsExtractor graphics) {
        if (!running) {
            return;
        }
        if (phase == Phase.BUILD) {
            try {
                tickBuild();
            } catch (Throwable t) {
                ExporterLog.LOG.error("{}构建失败 {}: {}", job.label, current, t.toString(), t);
                failBuild(t);
            }
            if (!running) {
                return;
            }
        }
        // 界面里已经画了同一条状态栏，别再叠一层 HUD
        if (Minecraft.getInstance().gui.screen() != null) {
            return;
        }
        double fraction = progressFraction();
        ExportHud.draw(graphics, 10, 10, 320, "导出中：" + currentLabel(), fraction,
                ExportHud.detail(doneCount, ids.size(), fraction, message));
    }
}
