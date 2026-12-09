package io.github.zgxhzhr.meowarchive.exporter.recipe.jei;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable;
import io.github.zgxhzhr.meowarchive.exporter.recipe.Layout;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeArchiveWriter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipePreviewWriter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeRecord;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 分帧配方导出。
 *
 * <p>整批一次性渲染会把渲染线程独占几分钟，界面假死。这里把工作拆成
 * "枚举一次 + 每帧处理固定条数"，界面保持响应，进度可显示。
 */
public final class JeiBatchExport {

    private static Session session;

    private JeiBatchExport() {
    }

    public static final class Session {
        private final List<JeiRecipeProvider.Entry> queue;
        private final JeiRecipeProvider provider = new JeiRecipeProvider();
        private final List<RecipeRecord> records = new ArrayList<>();
        private final AssetTable assets = new AssetTable();
        private final String namespace;
        private final Path root;
        private int cursor;
        private int failed;

        private Session(String namespace, Path root, List<JeiRecipeProvider.Entry> queue) {
            this.namespace = namespace;
            this.root = root;
            this.queue = queue;
            this.provider.setNamespace(namespace);
            // 图片必须走资产表，否则底图与物品图层都会丢
            this.provider.setImageSink(image -> JeiExportService.storeImage(assets, image));
            // 图片必须走资产表，否则底图与物品图层都会丢
            this.provider.setImageSink(image -> JeiExportService.storeImage(assets, image));
        }
    }

    public static boolean active() {
        return session != null;
    }

    public static int processed() {
        return session == null ? 0 : session.cursor;
    }

    public static int total() {
        return session == null ? 0 : session.queue.size();
    }

    /** 枚举待处理配方；返回是否成功开始。 */
    public static boolean begin(String namespace, Path root, int limit) {
        JeiRecipeProvider provider = new JeiRecipeProvider();
        provider.setNamespace(namespace);
        List<JeiRecipeProvider.Entry> queue;
        try {
            queue = provider.enumerate(limit);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("JEI 配方枚举失败: {}", t.toString());
            return false;
        }
        if (queue.isEmpty()) {
            return false;
        }
        session = new Session(namespace, root, queue);
        ExporterLog.LOG.info("JEI 导出开始：{} 条（分帧）", queue.size());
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
        int end = Math.min(session.queue.size(), session.cursor + Math.max(1, batch));
        for (int i = session.cursor; i < end; i++) {
            try {
                RecipeRecord record = session.provider.renderOne(session.queue.get(i), collector);
                if (record != null) {
                    session.records.add(record);
                }
            } catch (Throwable t) {
                session.failed++;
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
            String msg = "JEI 配方导出完成：%d 条（跳过 %d，失败 %d），%d 字节，预览 %s"
                    .formatted(written.recipeCount(), s.provider.skipped, s.failed,
                            written.totalBytes(), preview.getFileName());
            ExporterLog.LOG.info(msg);
            return msg;
        } catch (Exception e) {
            ExporterLog.LOG.error("JEI 配方导出写出失败", e);
            return "写出失败：" + e;
        }
    }
}


