package io.github.zgxhzhr.meowarchive.exporter.recipe.api;

import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector;

/**
 * 配方导出提供方（由助手模组实现，例如 fork 过的 JEI）。
 *
 * <p>依赖方向：助手模组依赖喵呜档案导出机，并实现本接口；导出机本身不引用任何
 * 助手模组的类型。这样"没装助手模组"只表现为 {@link RecipeExportApi#available()} 为 false。
 */
public interface RecipeExportProvider {

    /** {@code jei} / {@code rei} 等。 */
    String id();

    String version();

    /** 当前环境是否可用（对应模组已加载且接口就绪）。 */
    boolean isAvailable();

    /** 设置目标命名空间：提供方据此过滤产出物与类别。 */
    default void setNamespace(String namespace) {
    }

    /** 联动模组放行：这些命名空间的类别与配方不再被命名空间过滤剔除。 */
    default void setAllowedNamespaces(java.util.Set<String> namespaces) {
    }

    /** 是否支持跨帧采集（动图）。返回 false 时走一次性渲染。 */
    default boolean supportsFrames() {
        return false;
    }

    /** 开始采集一条：返回 true 表示这条无需逐帧（直接完成），false 表示继续调 nextFrame。 */
    default boolean beginFrames(Object entry, RecipeCollector collector) {
        return true;
    }

    /** 采集下一帧；返回 true 表示这条已结束。 */
    default boolean nextFrame(RecipeCollector collector) {
        return true;
    }

    /** 只渲染一次静态底图并返回其图案哈希（不产出记录），用于预先盘点图案。 */
    default String scanPattern(Object entry,
                               io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable assets) {
        return null;
    }

    /** 该条目所属类别 id（不创建布局，用于快速统计）；未知返回 null。 */
    default String categoryIdOf(Object entry) {
        return null;
    }

    /** 当前正在进行的动画采集进度（0..1）；未在采集返回 0。 */
    default double captureFraction() {
        return 0.0;
    }

    /** 该条目所属类别的稳定键（用于按类别去重采底图）；未知返回 null。 */
    default String categoryKeyOf(Object entry) {
        return null;
    }

    /** 枚举待处理条目，返回不透明的条目对象列表；{@code limit <= 0} 表示不限制。 */
    java.util.List<?> enumerate(int limit);

    /**
     * 渲染并映射单条：成功时把记录交给 {@code collector} 并返回 true。
     * 因命名空间不匹配而跳过时返回 false，并应自行计入跳过计数。
     */
    boolean renderOne(Object entry, RecipeCollector collector);

    /** 因不匹配目标命名空间被跳过的条数（用于完成提示）。 */
    default int skipped() {
        return 0;
    }
}
