package io.github.zgxhzhr.meowarchive.exporter.recipe.api;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;

import java.util.concurrent.atomic.AtomicReference;

/**
 * 配方导出 API 的注册点。
 *
 * <p>助手模组（如 fork 过的 JEI）在初始化时调用 {@link #register}，把自己的实现装进来；
 * 导出机只持有 {@link RecipeExportProvider}，不引用具体模组类型。
 */
public final class RecipeExportApi {

    private static final AtomicReference<RecipeExportProvider> PROVIDER = new AtomicReference<>();
    private static volatile java.util.function.Consumer<String> starter;
    private static volatile java.util.function.BiConsumer<String, java.util.Set<String>> starterWithMods;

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

    /** 导出机自己在初始化时安装"启动一次导出"的回调。 */
    public static void installStarter(java.util.function.Consumer<String> launcher) {
        starter = launcher;
    }

    /** 启动一次配方导出；不可用返回 false。 */
    public static boolean start(String namespace) {
        java.util.function.Consumer<String> s = starter;
        if (s == null || !available()) {
            return false;
        }
        s.accept(namespace);
        return true;
    }

    /** 启动一次配方导出，并指定联动模组（这些命名空间不再被过滤）。 */
    public static boolean startWithMods(String namespace, java.util.Set<String> linkedMods) {
        java.util.function.BiConsumer<String, java.util.Set<String>> s = starterWithMods;
        if (s == null || !available()) {
            return false;
        }
        RecipeExportProvider p = PROVIDER.get();
        if (p != null) {
            p.setAllowedNamespaces(linkedMods == null ? java.util.Set.of() : linkedMods);
        }
        s.accept(namespace, linkedMods == null ? java.util.Set.of() : linkedMods);
        return true;
    }

    /** 导出机安装带联动模组的启动回调。 */
    public static void installStarterWithMods(
            java.util.function.BiConsumer<String, java.util.Set<String>> launcher) {
        starterWithMods = launcher;
    }

    private static volatile boolean exportGuis = true;

    /** 是否同时导出 GUI 底图（{@code <ns>_guis.json}）。由导出确认页设置。 */
    public static void setExportGuis(boolean value) {
        exportGuis = value;
    }

    public static boolean exportGuis() {
        return exportGuis;
    }

    private static volatile boolean guisOnly = false;

    /** 只导出 GUI 底图（点击「导出 GUI」时置 true，普通导出置 false）。 */
    public static void setGuisOnly(boolean value) {
        guisOnly = value;
    }

    public static boolean guisOnly() {
        return guisOnly;
    }

    private static volatile java.nio.file.Path outputRoot;
    private static volatile String exportNamespace;

    /** 当前导出命名空间（提供方落盘时用）。 */
    public static void setExportNamespace(String ns) {
        exportNamespace = ns;
    }

    public static String exportNamespace() {
        return exportNamespace;
    }

    /** 导出根目录，提供方需要在采集时把大图直接落盘。 */
    public static void setOutputRoot(java.nio.file.Path root) {
        outputRoot = root;
    }

    public static java.nio.file.Path outputRoot() {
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

    /** 模组检查：候选仅限导出界面能列出的模组，避免出现"移除 fabric_api"这类提示。 */
    public interface ModCheck {
        java.util.List<String> extra(String namespace, java.util.List<String> linked,
                java.util.List<String> candidates);
    }

    private static ModCheck modCheck;

    public static void setModCheck(ModCheck check) {
        modCheck = check;
    }

    /** 在候选列表范围内检查是否有目标/依赖之外的模组。 */
    public static java.util.List<String> extraMods(String namespace, java.util.List<String> linked,
            java.util.List<String> candidates) {
        if (modCheck == null) {
            return java.util.List.of();
        }
        try {
            return modCheck.extra(namespace, linked == null ? java.util.List.of() : linked,
                    candidates == null ? java.util.List.of() : candidates);
        } catch (Throwable t) {
            return java.util.List.of();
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
    private static volatile java.util.Set<String> forceAnimated = java.util.Set.of();

    public static void setForceAnimated(java.util.Set<String> ids) {
        forceAnimated = ids == null ? java.util.Set.of() : ids;
    }

    public static boolean isForceAnimated(String bgId, String categoryId) {
        if (forceAnimated.isEmpty()) {
            return false;
        }
        return forceAnimated.contains(bgId) || forceAnimated.contains(categoryId);
    }

    /** 当前提供方；未注册时返回 null。 */
    public static RecipeExportProvider provider() {
        return PROVIDER.get();
    }
}

