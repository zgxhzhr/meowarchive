package io.github.zgxhzhr.meowarchive.exporter.recipe;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportProvider;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 分帧配方导出：与具体助手模组无关，只面向 {@link RecipeExportProvider}。
 *
 * <p>整批一次性渲染会独占渲染线程导致假死，因此拆成"枚举一次 + 每帧处理固定条数"，
 * 界面保持响应并可显示进度。
 */
public final class RecipeBatchExport {

    private static Session session;

    private RecipeBatchExport() {
    }

    private static final class Session {
        private final RecipeExportProvider provider;
        private final List<?> queue;
        private final List<RecipeRecord> records = new ArrayList<>();
        private boolean animBusy;
        /** 0=扫描图案 1=采集底图 2=渲染配方。 */
        private int phase;
        private int scanCursor;
        private final java.util.Map<String, Object> patterns = new java.util.LinkedHashMap<>();
        private final List<Object> bgQueue = new ArrayList<>();
        private int bgCursor;
        /** 计划采集的图案数量（按布局去重），仅用于进度加权。 */
        private int bgPlanned;
        private final AssetTable assets = new AssetTable();
        private final String namespace;
        private final Path root;
        private int cursor;
        private int failed;

        private Session(RecipeExportProvider provider, List<?> queue, String namespace, Path root) {
            this.provider = provider;
            this.queue = queue;
        if (queue != null) {
            java.util.Map<String, Integer> byCat = new java.util.LinkedHashMap<>();
            for (Object e : queue) {
                String k = "?";
                try {
                    Object cat = e.getClass().getMethod("category").invoke(e);
                    k = String.valueOf(cat.getClass().getMethod("getRecipeType")
                            .invoke(cat));
                } catch (Throwable ignored) {
                    // 取不到就归类为 ?
                }
                byCat.merge(k, 1, Integer::sum);
            }
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                    "QUEUE|total={}|{}", queue.size(), byCat);
        }
            this.namespace = namespace;
            this.root = root;
        }
    }

    public static boolean active() {
        return session != null;
    }

    public static int processed() {
        if (session == null) {
            return 0;
        }
        // 计数跟随当前阶段：扫描看条目、采集看图案、导出看配方
        if (session.phase == 0) {
            return session.scanCursor;
        }
        if (session.phase == 1) {
            return Math.min(session.bgCursor, session.bgQueue.size());
        }
        return session.cursor;
    }

    public static int total() {
        if (session == null) {
            return 0;
        }
        if (session.phase == 0) {
            return session.queue.size();
        }
        if (session.phase == 1) {
            return Math.max(1, session.bgQueue.size());
        }
        return Math.max(1, session.queue.size());
    }

    /** 0..1 的总体进度：扫描 0~10%，采集 10~40%，配方 40~100%。 */
    public static double progressFraction() {
        if (session == null) {
            return 0.0;
        }
        if (session.phase == 0) {
            return session.queue.isEmpty() ? 0.0
                    : 0.10 * Math.min(1.0, session.scanCursor / (double) session.queue.size());
        }
        double cap = session.bgQueue.isEmpty() ? 1.0
                : Math.min(1.0, (session.bgCursor
                        + (session.phase == 1 ? session.provider.captureFraction() : 0.0))
                        / (double) session.bgQueue.size());
        if (session.phase == 1) {
            return 0.10 + 0.30 * cap;
        }
        double recipe = session.queue.isEmpty() ? 1.0
                : Math.min(1.0, session.cursor / (double) session.queue.size());
        if (session.bgQueue.isEmpty()) {
            // 没有底图阶段（提供方不支持跨帧）：配方独占 0~1，避免开局跳到 40%
            return recipe;
        }
        return 0.40 + 0.60 * recipe;
    }

    /** 当前阶段名，用于界面上说明"为什么这么慢"。 */
    public static String phaseLabel() {
        if (session == null) {
            return "";
        }
        if (session.phase == 0) {
            return "扫描图案 " + session.scanCursor + "/" + session.queue.size();
        }
        if (session.phase == 1) {
            return String.format("采集底图 %d/%d（本张 %.0f%%）",
                    Math.min(session.bgCursor, session.bgQueue.size()), session.bgQueue.size(),
                    session.provider.captureFraction() * 100.0);
        }
        return "导出配方 " + session.cursor + "/" + session.queue.size();
    }

    /** 枚举待处理条目；返回是否成功开始。 */
    public static boolean begin(String namespace, Path root, int limit) {
        RecipeExportProvider provider = RecipeExportApi.provider();
        if (provider == null || !provider.isAvailable()) {
            return false;
        }
        // 命名空间必须传给提供方，否则过滤失效、会导出全部配方
        provider.setNamespace(namespace);
        List<?> queue;
        try {
            queue = provider.enumerate(limit);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("配方枚举失败: {}", t.toString());
            return false;
        }
        if (queue == null || queue.isEmpty()) {
            return false;
        }
        io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.setOutputRoot(root);
        io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.setExportNamespace(namespace);
        session = new Session(provider, queue, namespace, root);
        // 阶段 0：先扫描全部图案（只渲染静态），得到精确的采集数量
        if (provider.supportsFrames()) {
            session.phase = 0;
        }
        ExporterLog.LOG.info("配方导出开始：{} 条（分帧，来源 {}）", queue.size(), provider.id());
        return true;
    }

    /** 处理一批；返回 true 表示全部处理完。 */
    public static boolean step(int batch) {
        if (session == null) {
            return true;
        }
        RecipeCollector collector = new RecipeCollector() {
            @Override
            public void accept(RecipeRecord record) {
                session.records.add(record);
            }

            @Override
            public AssetTable assets() {
                return session.assets;
            }
        };
        // 阶段 0：扫描图案（只渲染静态，很快）
        if (session.phase == 0) {
            int scanEnd = Math.min(session.queue.size(), session.scanCursor + 64);
            for (int i = session.scanCursor; i < scanEnd; i++) {
                Object entry = session.queue.get(i);
                String key = session.provider.scanPattern(entry, session.assets);
                if (key != null && !key.isBlank()) {
                    session.patterns.putIfAbsent(key, entry);
                }
            }
            session.scanCursor = scanEnd;
            if (session.scanCursor >= session.queue.size()) {
                session.bgQueue.addAll(session.patterns.values());
                session.phase = 1;
            }
            return false;
        }

        // 阶段 1：逐个图案采底图（含动图），一条一条推进
        if (session.phase == 1) {
            io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.setBackgroundPhase(true);
            if (session.animBusy) {
                if (session.provider.nextFrame(collector)) {
                    session.animBusy = false;
                    session.bgCursor++;
                }
            } else if (session.bgCursor < session.bgQueue.size()) {
                if (session.provider.beginFrames(session.bgQueue.get(session.bgCursor), collector)) {
                    session.bgCursor++;
                } else {
                    session.animBusy = true;
                }
            }
            if (session.bgCursor >= session.bgQueue.size() && !session.animBusy) {
                session.phase = 2;
                io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                        .setBackgroundPhase(false);
            }
            return false;
        }

        // 动图模式：一次只处理一条，逐帧采集（每帧推进一次游戏渲染）
        // 配方导出同样走逐帧入口：提供方内部会判断「该图案是否已采过动图」，
        // 已采过就直接渲染，未采过才补采
        if (session.provider.supportsFrames()) {
            if (session.animBusy) {
                if (session.provider.nextFrame(collector)) {
                    session.animBusy = false;
                    session.cursor++;
                }
            } else if (session.cursor < session.queue.size()) {
                if (session.provider.beginFrames(session.queue.get(session.cursor), collector)) {
                    session.cursor++;
                } else {
                    session.animBusy = true;
                }
            }
            return session.cursor >= session.queue.size() && !session.animBusy;
        }

        int end = Math.min(session.queue.size(), session.cursor + Math.max(1, batch));
        for (int i = session.cursor; i < end; i++) {
            try {
                session.provider.renderOne(session.queue.get(i), collector);
            } catch (Throwable t) {
                session.failed++;
                ExporterLog.LOG.warn("配方渲染失败: {}", t.toString());
            }
        }
        session.cursor = end;
        return session.cursor >= session.queue.size();
    }

    /** 写出产物并结束会话。 */
    public static String finish() {
        if (session == null) {
            return "无导出会话";
        }
        Session s = session;
        session = null;
        try {
            RecipeArchiveWriter.Result written = RecipeArchiveWriter.write(
                    s.root, s.namespace, s.records, s.assets, Layout.INLINE);
            if (!written.ok()) {
                ExporterLog.LOG.warn("配方导出遇到 {} 个问题，首个问题为 {}", written.errors().size(), written.errors().getFirst());
            }
            if (!written.warnings().isEmpty()) {
                ExporterLog.LOG.warn("配方导出警告 {} 条，首条为 {}", written.warnings().size(), written.warnings().getFirst());
            }
            String issues = written.ok() ? "" : "，数据或写入错误 " + written.errors().size() + " 个，详见日志";
            if (written.recipesFile() == null) {
                return "配方底图导出结束" + issues;
            }
            Path preview = RecipePreviewWriter.write(
                    s.root, s.namespace, written.records(), s.assets, Layout.INLINE);
            int skipped = 0;
            try {
                skipped = s.provider.skipped();
            } catch (Throwable ignored) {
            }
            String msg = "配方导出完成：%d 条（跳过 %d，失败 %d），%d 字节，预览 %s"
                    .formatted(written.recipeCount(), skipped, s.failed,
                            written.totalBytes(), preview.getFileName()) + issues;
            ExporterLog.LOG.info(msg);
            return msg;
        } catch (Exception e) {
            ExporterLog.LOG.error("配方导出写出失败", e);
            return "写出失败：" + e;
        }
    }
}

