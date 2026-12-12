package io.github.zgxhzhr.meowarchive.exporter.recipe;

import net.minecraft.item.ItemStack;

/**
 * 枚举过程中把记录和资产交出来的收集器。实现负责去重与统计。
 *
 * <p>1.13.2 没有 {@code MatrixStack}（也就没有姿态栈），因此"把配方重放到给定矩阵栈上"
 * 那条通路（{@code recipePaint} / {@code RecipePainter} / {@code SlotRects}）在本版本
 * 不存在：画面一律由助手模组自己在离屏帧缓冲里画完再交回来。
 */
public interface RecipeCollector {

    /** 资产表：枚举端往里放背景图与物品图，写出端负责落盘与去重。 */
    AssetTable assets();

    /** 收下一条配方。 */
    void accept(RecipeRecord record);

    /**
     * 登记一张待渲染的物品图标。渲染必须在 GUI 阶段进行，所以这里只排队，
     * 由导出服务在逐帧循环里真正画出来。
     *
     * @param key   资产键（{@code icon:<id>@<size>}）
     * @param stack 要渲染的物品
     * @param size  边长
     */
    default void icon(String key, ItemStack stack, int size) {
        // no-op
    }

    /**
     * 直接提交一张已经画好的图标，返回资产键（空串表示失败）。
     */
    default String iconImage(java.awt.image.BufferedImage image) {
        return "";
    }

    /**
     * 登记这条配方在助手模组里的原始对象，供"真实界面抓帧"路径使用。
     *
     * <p>common 层不依赖助手模组，因此按 {@code Object} 透传。
     */
    default void screenSource(String recipeId, Object category, Object recipe) {
    }

    default void background(String categoryId, RecipeBackgroundSource source) {
        // no-op
    }

    /**
     * 记一条"这里本该有数据但拿不到"的警告（例如非物品类的输入材料）。
     * 默认忽略，便于测试里写最简实现。
     */
    default void warn(String message) {
        // no-op
    }
}
