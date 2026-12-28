package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.TextComponentString;

import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 结构/群系/维度导出编排（1.13.2 旧架构版）。
 *
 * <p>旧版没有数据驱动的世界生成结构注册表与可放置结构的服务端接口，
 * 结构导出退化为读取资源包/模组 jar 里的 {@code assets/<ns>/structures/*.nbt} 裸模板；
 * 群系与维度则枚举注册表并按定义拼出合成地形切片。每个 tick 处理一个条目。
 */
public final class StructureExportService {
    private static final StructureExportService INSTANCE = new StructureExportService();

    /** 三类导出任务：共用同一套抓取→烘焙→落盘流程，只是枚举源与输出目录不同。 */
    public enum Job {
        STRUCTURE("结构", "structures", "_structures"),
        BIOME("群系", "biomes", "_biomes"),
        DIMENSION("维度", "dimensions", "_dimensions");

        public final String label;
        final String folder;
        final String suffix;

        Job(String label, String folder, String suffix) {
            this.label = label;
            this.folder = folder;
            this.suffix = suffix;
        }
    }

    private static final class Task {
        final Job job;
        final String namespace;

        Task(Job job, String namespace) {
            this.job = job;
            this.namespace = namespace;
        }
    }

    private boolean running;
    private boolean cancelRequested;
    private Job job = Job.STRUCTURE;
    private String namespace = "";
    private List<ResourceLocation> ids = new ArrayList<>();
    private int index;
    private String current = "";
    private String message = "";
    private String lastResult = "";
    private long lastResultAt;
    private final List<String> failures = new ArrayList<>();
    private final List<String[]> written = new ArrayList<>();
    private int doneCount;
    private long startedAt;
    private Path output;
    /** 勾选结构/群系/维度导出时，等图标导出跑完再依次开始的任务队列。 */
    private final ArrayDeque<Task> pending = new ArrayDeque<>();
    /** 汇总 jsonl：写入临时文件，整批完成后再原子替换。 */
    private StructureSummary summary;
    private boolean lastFailed;
    /** kind 的中文可读名，机器筛选用 kind，人看用 kindName。 */
    private static final Map<String, String> KIND_NAMES = new HashMap<>();

    static {
        KIND_NAMES.put("structure", "结构");
        KIND_NAMES.put("jigsaw", "拼图结构");
        KIND_NAMES.put("template", "模板");
        KIND_NAMES.put("part", "附加部件");
        KIND_NAMES.put("biome", "群系");
        KIND_NAMES.put("dimension", "维度");
    }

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

    /** 上一次任务是否未正常完成或存在失败条目。 */
    public synchronized boolean lastFailed() {
        return lastFailed;
    }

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
        if (mc == null || mc.world == null || mc.player == null) {
            return "请先进入一个世界";
        }
        if (ns == null || ns.trim().isEmpty()) {
            return "请指定要导出的命名空间";
        }
        job = type;
        namespace = ns.trim();
        running = true;
        closeSummary();
        cancelRequested = false;
        lastFailed = false;
        written.clear();
        failures.clear();
        index = 0;
        doneCount = 0;
        current = "";
        message = "正在枚举" + job.label + "…";
        startedAt = System.currentTimeMillis();
        output = ExporterConfig.get().outputPath();
        ExporterLog.LOG.info("{}导出开始：{}", job.label, namespace);
        try {
            switch (job) {
                case STRUCTURE:
                    ids = StructureCapture.listTemplates(namespace);
                    break;
                case BIOME:
                    ids = WorldCapture.listBiomes(namespace);
                    break;
                default:
                    ids = WorldCapture.listDimensions(namespace);
                    break;
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("{}导出枚举失败 {}: {}", job.label, namespace, t.toString());
            ids = new ArrayList<>();
        }
        if (ids.isEmpty()) {
            finish("命名空间 " + namespace + " 里没有可导出的" + job.label);
            return null;
        }
        message = job == Job.STRUCTURE
                ? "共 " + ids.size() + " 个裸模板"
                : "共 " + ids.size() + " 个" + job.label;
        return null;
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

    /** 按任务类型分别排队（结构 / 群系 / 维度各自有可选命名空间）。 */
    public synchronized void queueAfterIcons(
            java.util.Map<Job, ? extends Collection<String>> jobs) {
        pending.clear();
        if (jobs == null) {
            return;
        }
        for (java.util.Map.Entry<Job, ? extends Collection<String>> entry : jobs.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            for (String ns : entry.getValue()) {
                pending.add(new Task(entry.getKey(), ns));
            }
        }
    }

    public synchronized void tick() {
        if (!running) {
            // 图标导出还在跑就等它跑完，再接着导结构
            if (!pending.isEmpty() && !ExportService.get().isRunning()
                    && !SelectionExportService.get().isRunning()) {
                Task next = pending.poll();
                if (next != null) {
                    String error = start(next.job, next.namespace);
                    if (error != null) {
                        ExporterLog.LOG.warn("{}导出启动失败 {}: {}", next.job.label,
                                next.namespace, error);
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
        if (mc.world == null || mc.player == null) {
            finish("世界已退出，" + job.label + "导出中止");
            return;
        }
        if (index >= ids.size()) {
            finish(job.label + "导出完成：" + doneCount + " 个 → " + output, true);
            return;
        }
        ResourceLocation id = ids.get(index);
        current = id.toString();
        try {
            StructureData snapshot;
            switch (job) {
                case STRUCTURE:
                    snapshot = StructureCapture.captureTemplate(id);
                    break;
                case BIOME:
                    snapshot = WorldCapture.captureBiome(id);
                    break;
                default:
                    snapshot = WorldCapture.captureDimension(id);
                    break;
            }
            if (snapshot != null) {
                writeSnapshot(snapshot);
            } else {
                failures.add(current + "：抓取返回空");
                writeSummaryFailure(id);
            }
        } catch (Throwable t) {
            failures.add(current + "：" + rootMessage(t));
            ExporterLog.LOG.warn("{}导出失败 {}: {}", job.label, current, rootMessage(t));
            writeSummaryFailure(id);
        }
        index++;
        progressHint();
    }

    private void writeSnapshot(StructureData snapshot) throws Exception {
        Path dir = output.resolve(namespace).resolve(job.folder);
        Files.createDirectories(dir);
        String rel = snapshot.id.getPath().replace('/', '_') + ".html";
        String name = rel.substring(0, rel.length() - ".html".length());
        Path html = dir.resolve(rel);
        Files.createDirectories(html.getParent());
        StructureModelBuilder.Result result = StructureModelBuilder.build(snapshot, null);
        StructureHtmlWriter.write(html, dir.resolve(name + ".json"), result);
        writeSummaryLine(snapshot, result);
        // 图集单独落一份，贴图异常时可以直接看是哪几张
        ImageIO.write(result.atlas, "png", dir.resolve(name + "_atlas.png").toFile());
        written.add(new String[]{rel, snapshot.id.toString(),
                snapshot.terrainMissing
                        ? job.label + "定义（无地形样本）"
                        : snapshot.sizeX + " × " + snapshot.sizeY + " × " + snapshot.sizeZ
                                + " · " + snapshot.nonAirCount + " 方块" + missingSuffix(snapshot)});
        doneCount++;
    }

    /** 单模板中解码为空气的未注册方块数（只提示，不改方块统计）。 */
    private static String missingSuffix(StructureData snapshot) {
        if (snapshot.templateSource == null || !snapshot.templateSource.has("missingBlocks")) {
            return "";
        }
        return " · 缺失方块 " + snapshot.templateSource.getAsJsonObject("missingBlocks").entrySet().size() + " 格";
    }

    /**
     * 追加一行汇总 jsonl：名称、英文名、注册名、类别，外加这份内容自身的 json。
     */
    private void writeSummaryLine(StructureData snapshot, StructureModelBuilder.Result result) throws Exception {
        ensureSummary();
        String kind = kindOf();
        summary.append(summaryLine(snapshot.id, kind, result.json));
    }

    /** 导出失败条目也写入汇总（内容留空对象），保持与高版本一致。 */
    private void writeSummaryFailure(ResourceLocation id) {
        try {
            ensureSummary();
            summary.append(summaryLine(id, "", new JsonObject()));
        } catch (Exception e) {
            ExporterLog.LOG.warn("{}汇总 jsonl 写入失败 {}: {}", job.label, id, e.toString());
        }
    }

    private JsonObject summaryLine(ResourceLocation id, String kind, JsonObject content) {
        JsonObject line = new JsonObject();
        line.addProperty("name", localizedName(id));
        line.addProperty("Englishname", id.getPath());
        line.addProperty("registerName", id.toString());
        line.addProperty("kind", kind);
        line.addProperty("kindName", KIND_NAMES.containsKey(kind) ? KIND_NAMES.get(kind) : kind);
        line.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
        line.add(job == Job.STRUCTURE ? "structure" : "data", content);
        return line;
    }

    private void ensureSummary() throws Exception {
        if (summary == null) {
            Path file = output.resolve(namespace).resolve(namespace + job.suffix + ".jsonl");
            summary = new StructureSummary(file);
        }
    }

    /** 判定这一条属于哪一类：旧版只有裸模板、群系、维度三类。 */
    private String kindOf() {
        if (job == Job.BIOME) {
            return "biome";
        }
        if (job == Job.DIMENSION) {
            return "dimension";
        }
        return "template";
    }

    /**
     * 官方译名：结构查 `structure.<路径>`，群系查 `biome.<命名空间>.<路径>`，
     * 维度查 `dimension.<命名空间>.<路径>`；查不到退回路径。
     */
    private String localizedName(ResourceLocation id) {
        String path = id.getPath();
        String key;
        if (job == Job.STRUCTURE) {
            key = "structure." + path.replace('/', '.');
        } else if (job == Job.BIOME) {
            key = "biome." + id.getNamespace() + "." + path.replace('/', '.');
        } else {
            key = "dimension." + id.getNamespace() + "." + path.replace('/', '.');
        }
        try {
            String value = net.minecraft.client.resources.I18n.format(key);
            return value.equals(key) ? path : value;
        } catch (Throwable t) {
            return path;
        }
    }

    private void closeSummary() {
        if (summary == null) {
            return;
        }
        try {
            summary.close();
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
        try {
            mc.player.sendStatusMessage(new TextComponentString(
                    job.label + "导出 " + doneCount + "/" + ids.size() + "：" + current), true);
        } catch (Throwable ignored) {
        }
    }

    private void finish(String text) {
        finish(text, false);
    }

    private void finish(String text, boolean completed) {
        boolean ok = completed;
        try {
            if (summary != null) {
                if (completed) {
                    summary.commit();
                } else {
                    summary.close();
                }
            }
        } catch (Exception e) {
            ok = false;
            text = job.label + "汇总处理失败：" + rootMessage(e);
            ExporterLog.LOG.error(text, e);
        }
        summary = null;
        if (ok && !written.isEmpty()) {
            try {
                Path dir = output.resolve(namespace).resolve(job.folder);
                Files.createDirectories(dir);
                StructureHtmlWriter.writeIndex(dir.resolve("index.html"), namespace,
                        job.label, written);
            } catch (Exception e) {
                ok = false;
                text = job.label + "索引页写入失败：" + rootMessage(e);
                ExporterLog.LOG.warn(text, e);
            }
        }
        lastFailed = !ok || !failures.isEmpty();
        message = text;
        lastResult = text;
        lastResultAt = System.currentTimeMillis();
        running = false;
        current = "";
        ids = new ArrayList<>();
        index = 0;
        ExporterLog.LOG.info("{}导出结束：{}，失败 {} 个，耗时 {} ms", job.label, text,
                failures.size(), System.currentTimeMillis() - startedAt);
        for (String failure : failures) {
            ExporterLog.LOG.warn("{}失败：{}", job.label, failure);
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null) {
            String suffix = failures.isEmpty() ? "" : "，失败 " + failures.size() + " 个";
            try {
                mc.player.sendMessage(new TextComponentString(text + suffix));
            } catch (Throwable ignored) {
            }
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
        return total <= 0 ? 0 : Math.min(1.0, (double) index / total);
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

    public synchronized String message() {
        return message;
    }
}
