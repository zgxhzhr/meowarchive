package io.github.zgxhzhr.meowarchive.exporter.recipe;

/**
 * 配方导出入口的桥。
 *
 * <p>common 层不能引用 JEI 类型，所以界面只问"有没有配方导出能力"，
 * 具体启动由平台模块在初始化时通过 {@link #install} 注入。
 */
public final class RecipeExportBridge {

    private static java.util.function.Consumer<String> starter;
    private static String unavailableReason = "未安装配方导出依赖";

    private RecipeExportBridge() {
    }

    /** 平台模块初始化时调用：装上启动器即视为可用。 */
    public static void install(java.util.function.Consumer<String> launcher) {
        starter = launcher;
        unavailableReason = "";
    }

    /** 依赖缺失时记录原因（仅用于界面提示）。 */
    public static void markUnavailable(String reason) {
        starter = null;
        unavailableReason = reason;
    }

    public static boolean available() {
        return starter != null;
    }

    public static String unavailableReason() {
        return unavailableReason;
    }

    /** 对指定命名空间启动配方导出；不可用时返回 false。 */
    public static boolean start(String namespace) {
        if (starter == null) {
            return false;
        }
        starter.accept(namespace);
        return true;
    }
}
