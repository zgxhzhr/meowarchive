package io.github.zgxhzhr.meowarchive.exporter.recipe;

/**
 * 配方枚举端（JEI / REI 各一个实现）。
 *
 * <p>刻意不出现任何 JEI/REI 类型：平台模块的实现才引用它们的 API。这样
 * "没装某个助手模组"只影响该实现是否 {@link #isAvailable()}，不会让 common 层
 * 在缺少类时炸掉。
 */
public interface RecipeProvider {

    /** {@code jei} / {@code rei}。 */
    String id();

    /** 助手模组版本，写进每行的 {@code source}。取不到写空串。 */
    String version();

    /** 当前环境里这个枚举端是否可用（对应模组已加载且 API 就绪）。 */
    boolean isAvailable();

    /** 枚举并过滤后交给收集器。 */
    void collect(RecipeFilter filter, RecipeCollector collector);
}
