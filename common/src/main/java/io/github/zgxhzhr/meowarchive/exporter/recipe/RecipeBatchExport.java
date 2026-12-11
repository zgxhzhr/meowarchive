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
        private boolean backgroundPhase;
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
        // 分母用「计划采集的图案数」，不能用 bgQueue（那是全部条目，会翻倍）
        int bgDone = session.backgroundPhase
                ? Math.min(session.bgCursor, session.bgPlanned)
                : session.bgPlanned;
        return bgDone + session.cursor;
    }

    public static int total() {
        if (session == null) {
            return 0;
        }
        return session.queue.size() + session.bgPlanned;
    }

    /** 0..1 的总体进度：把当前这帧动画采集的耗时也算进去，进度条不会卡住。 */
    public static double progressFraction() {
        if (session == null) {
            return 0.0;
        }
        int total = total();
        if (total <= 0) {
            return 0.0;
        }
        // 底图采集慢（每张可达数十秒），配方渲染快：
        // 按权重给进度，否则采集阶段几乎不动
        double bgPart = Math.min(1.0,
                (Math.min(session.bgCursor, session.bgPlanned)
                        + (session.backgroundPhase ? session.provider.captureFraction() : 0.0))
                        / (double) session.bgPlanned);
        double recipePart = session.queue.isEmpty() ? 0.0
                : Math.min(1.0, session.cursor / (double) session.queue.size());
        double value = 0.4 * bgPart + 0.6 * recipePart;
        return Math.min(1.0, value);
    }

    /** 当前阶段名，用于界面上说明"为什么这么慢"。 */
    public static String phaseLabel() {
        if (session == null) {
            return "";
        }
        if (session.backgroundPhase) {
            return String.format("采集底图 %d/%d（本张 %.0f%%）",
                    Math.min(session.bgCursor, session.bgPlanned), session.bgPlanned,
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
        session = new Session(provider, queue, namespace, root);
        // 阶段 A：由提供方内部遍历，收集全部「底图图案」并逐个采动画；
        // 这里只需一个入口，不再按顺序触发（顺序会导致缺哪张随机）
        if (provider.supportsFrames()) {
            session.bgQueue.addAll(queue);
            // 只统计类别数（不建布局），避免大模组下枚举阶段本身变慢
            java.util.Set<String> seenCat = new java.util.LinkedHashSet<>();
            for (Object entry : queue) {
                String key = provider.categoryIdOf(entry);
                if (key != null) {
                    seenCat.add(key);
                }
            }
            session.bgPlanned = Math.max(1, seenCat.size());
            session.backgroundPhase = !session.bgQueue.isEmpty();
        }
        ExporterLog.LOG.info("配方导出开始：{} 条，{} 个布局（分帧，来源 {}）",
                queue.size(), session.bgQueue.size(), provider.id());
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
        // 阶段 A：逐类别采底图（含动图），一条一条推进
        if (session.backgroundPhase) {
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
                session.backgroundPhase = false;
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
            Path preview = RecipePreviewWriter.write(
                    s.root, s.namespace, written.records(), s.assets, Layout.INLINE);
            int skipped = 0;
            try {
                skipped = s.provider.skipped();
            } catch (Throwable ignored) {
            }
            String msg = "配方导出完成：%d 条（跳过 %d，失败 %d），%d 字节，预览 %s"
                    .formatted(written.recipeCount(), skipped, s.failed,
                            written.totalBytes(), preview.getFileName());
            ExporterLog.LOG.info(msg);
            return msg;
        } catch (Exception e) {
            ExporterLog.LOG.error("配方导出写出失败", e);
            return "写出失败：" + e;
        }
    }
}

