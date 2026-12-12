package io.github.zgxhzhr.meowarchive.exporter.recipe.api;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable;
import io.github.zgxhzhr.meowarchive.exporter.recipe.Layout;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeArchiveWriter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipePreviewWriter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeRecord;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 配方导出 API 的注册点。
 *
 * <p>助手模组（如 fork 过的 JEI）在初始化时调用 {@link #register}，把自己的实现装进来；
 * 导出机只持有 {@link RecipeExportProvider}，不引用具体模组类型。
 *
 * <p>1.13.2 的界面走同步导出：{@link #start(String)} 直接跑完并把结果文本交给界面，
 * 因此这里不提供 1.18.2 的 installStarter 回调链。
 */
public final class RecipeExportApi {

    private static final AtomicReference<RecipeExportProvider> PROVIDER = new AtomicReference<>();

    private RecipeExportApi() {
    }

    /** 助手模组初始化时调用。后注册的覆盖先注册的。 */
    public static void register(RecipeExportProvider provider) {
        if (provider == null) {
            return;
        }
        PROVIDER.set(provider);
        ExporterLog.LOG.info("配方导出提供方已注册：{} {}", provider.id(), provider.version());
    }

    /** 是否有可用的配方导出提供方。 */
    public static boolean available() {
        RecipeExportProvider p = PROVIDER.get();
        try {
            return p != null && p.isAvailable();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 当前提供方；未注册时返回 null。 */
    public static RecipeExportProvider provider() {
        return PROVIDER.get();
    }

    /**
     * 启动一次配方导出（同步执行：枚举 → 映射 → 写盘 → 生成预览页）。
     *
     * @return 给界面显示的一句话；不可用时返回 null
     */
    public static String start(String namespace) {
        RecipeExportProvider provider = PROVIDER.get();
        if (provider == null) {
            return null;
        }
        if (!available()) {
            return null;
        }
        Path root = ExporterConfig.get().outputPath();
        setOutputRoot(root);
        setExportNamespace(namespace);
        provider.setNamespace(namespace);

        final List<RecipeRecord> records = new ArrayList<>();
        final AssetTable assets = new AssetTable();
        RecipeCollector collector = new RecipeCollector() {
            @Override
            public AssetTable assets() {
                return assets;
            }

            @Override
            public void accept(RecipeRecord record) {
                records.add(record);
            }
        };

        int rendered = 0;
        int failed = 0;
        try {
            List<?> entries = provider.enumerate(0);
            for (Object entry : entries) {
                // 单条失败只记 warning，不中断整批
                try {
                    if (provider.renderOne(entry, collector)) {
                        rendered++;
                    }
                } catch (Throwable t) {
                    failed++;
                    ExporterLog.LOG.warn("配方映射失败，已跳过：{}", t.toString());
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.error("配方枚举失败：{}", t.toString(), t);
            return "配方导出失败：" + t;
        }

        if (records.isEmpty()) {
            return "没有命中命名空间 " + namespace + " 的配方（跳过 " + provider.skipped() + " 条）";
        }

        try {
            RecipeArchiveWriter.Result written =
                    RecipeArchiveWriter.write(root, namespace, records, assets, Layout.INLINE);
            Path preview = RecipePreviewWriter.write(root, namespace, written.records(), assets,
                    Layout.INLINE);
            ExporterLog.LOG.info("配方导出完成：{} 条（跳过 {} 条，失败 {} 条）→ {}",
                    written.recipeCount(), provider.skipped(), failed, preview);
            return "配方导出完成：" + written.recipeCount()
                    + " 条（跳过 " + provider.skipped() + " 条，失败 " + failed + " 条）→ "
                    + preview.getFileName();
        } catch (Throwable t) {
            ExporterLog.LOG.error("配方写出失败：{}", t.toString(), t);
            return "配方写出失败：" + t;
        }
    }

    private static volatile boolean exportGuis = true;

    /** 是否同时导出 GUI 底图（{@code <ns>_guis.json}）。1.16.5 没有确认页，保持默认。 */
    public static void setExportGuis(boolean value) {
        exportGuis = value;
    }

    public static boolean exportGuis() {
        return exportGuis;
    }

    private static volatile boolean guisOnly = false;

    /** 只导出 GUI 底图时置 true。 */
    public static void setGuisOnly(boolean value) {
        guisOnly = value;
    }

    public static boolean guisOnly() {
        return guisOnly;
    }

    private static volatile Path outputRoot;
    private static volatile String exportNamespace;

    /** 当前导出命名空间（提供方落盘时用）。 */
    public static void setExportNamespace(String ns) {
        exportNamespace = ns;
    }

    public static String exportNamespace() {
        return exportNamespace;
    }

    /** 导出根目录，提供方需要在采集时把大图直接落盘。 */
    public static void setOutputRoot(Path root) {
        outputRoot = root;
    }

    public static Path outputRoot() {
        return outputRoot;
    }

    private static volatile boolean backgroundPhase;

    /** 当前是否处于“只采底图”阶段（阶段 A）。 */
    public static void setBackgroundPhase(boolean value) {
        backgroundPhase = value;
    }

    public static boolean backgroundPhase() {
        return backgroundPhase;
    }

    /** 模组检查：候选仅限导出界面能列出的模组，避免出现“移除 forge”这类提示。 */
    public interface ModCheck {
        List<String> extra(String namespace, List<String> linked, List<String> candidates);
    }

    private static ModCheck modCheck;

    public static void setModCheck(ModCheck check) {
        modCheck = check;
    }

    /** 在候选列表范围内检查是否有目标/依赖之外的模组。 */
    public static List<String> extraMods(String namespace, List<String> linked,
            List<String> candidates) {
        ModCheck check = modCheck;
        if (check == null) {
            return Collections.emptyList();
        }
        try {
            return check.extra(namespace,
                    linked == null ? Collections.<String>emptyList() : linked,
                    candidates == null ? Collections.<String>emptyList() : candidates);
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    /** 是否导出动图底图；默认关闭（动图采集可能极慢）。 */
    private static volatile boolean animatedEnabled;

    public static void setAnimatedEnabled(boolean enabled) {
        animatedEnabled = enabled;
    }

    public static boolean animatedEnabled() {
        return animatedEnabled;
    }

    /** 每行一个 id 或类别 id，这些底图强制按动图采集。 */
    private static volatile Set<String> forceAnimated = Collections.emptySet();

    public static void setForceAnimated(Set<String> ids) {
        forceAnimated = ids == null ? Collections.<String>emptySet() : ids;
    }

    public static boolean isForceAnimated(String bgId, String categoryId) {
        Set<String> ids = forceAnimated;
        if (ids.isEmpty()) {
            return false;
        }
        return ids.contains(bgId) || ids.contains(categoryId);
    }
}
