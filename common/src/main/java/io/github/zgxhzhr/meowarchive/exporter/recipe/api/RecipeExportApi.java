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

    /** 是否同时导出 GUI 底图（<ns>_guis.json）。由导出确认页设置。 */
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

    private static volatile boolean backgroundPhase;

    /** 当前是否处于“只采底图”阶段（阶段 A）。 */
    public static void setBackgroundPhase(boolean value) {
        backgroundPhase = value;
    }

    public static boolean backgroundPhase() {
        return backgroundPhase;
    }

    /** (命名空间, 勾选的依赖模组) → 多余模组 id 列表；空列表表示通过。 */
    private static java.util.function.BiFunction<String, java.util.List<String>, java.util.List<String>>
            modCheck;

    public static void setModCheck(
            java.util.function.BiFunction<String, java.util.List<String>, java.util.List<String>> check) {
        modCheck = check;
    }

    /** 检查环境里是否有目标/依赖之外的模组。 */
    public static java.util.List<String> extraMods(String namespace, java.util.List<String> linked) {
        if (modCheck == null) {
            return java.util.List.of();
        }
        try {
            return modCheck.apply(namespace, linked == null ? java.util.List.of() : linked);
        } catch (Throwable t) {
            return java.util.List.of();
        }
    }

    /** 当前提供方；未注册时返回 null。 */
    public static RecipeExportProvider provider() {
        return PROVIDER.get();
    }
}

