package io.github.zgxhzhr.meowarchive.exporter.recipe;

import net.minecraft.world.item.ItemStack;

/**
 * 枚举过程中把记录和资产交出来的收集器。实现负责去重与统计。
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
     * @param stack 要渲染的物品，带组件——同一 id 不同组件是不同图标
     * @param size  边长
     */
    default void icon(String key, ItemStack stack, int size) {
        // no-op
    }

    /**
     * 登记某类别背景图的渲染任务。同一 {@code categoryId} 只需登记一次，
     * 渲染结果会被该类别下所有配方共用。
     */
    /**
     * 直接提交一张已经画好的图标，返回资产键（空串表示失败）。
     *
     * <p>物品图标走 {@link #icon} 登记、稍后用 GL 渲染；流体没有 ItemStack，
     * 而单面纹理本来就是 CPU 侧能直接出图的东西（FluidIconRenderer.renderFlat），
     * 所以单独给一条"直接交图"的通道，不进渲染队列。
     */
    default String iconImage(java.awt.image.BufferedImage image) {
        return "";
    }

    /**
     * 登记这条配方在 JEI 里的原始对象，供"真实界面抓帧"路径使用。
     *
     * <p>截图必须让 JEI 自己把配方画到屏幕上，所以要拿得到
     * {@code IRecipeCategory} 与配方对象本身。common 层不依赖 JEI，
     * 因此按 {@code Object} 透传，只有 neoforge 的实现会真正用它们。
     */
    default void screenSource(String recipeId, Object category, Object recipe) {
    }

    default void background(String categoryId, RecipeBackgroundSource source) {
        // no-op
    }

    /**
     * 登记一条配方的"重放"动作：把这条配方画到给定的 GuiGraphics 上。
     * 导出服务会在离屏缓冲里调用它，并记录期间的物品与文字绘制，
     * 用来补槽位坐标与条件文字。
     */
    default void recipePaint(String recipeId, int width, int height, RecipePainter painter) {
        // no-op
    }

    /**
     * 槽位矩形来源：必须在配方**画过一次之后**才取值——布局那时才真正排好，
     * 提前读会拿到空值或重复值（实测）。
     *
     * @return 每项 {slotIndex, x, y, width, height}，坐标为画布局部坐标
     */
    @FunctionalInterface
    interface SlotRects {
        java.util.List<int[]> get();
    }

    default void recipePaint(String recipeId, int width, int height,
                             RecipePainter painter, SlotRects rects) {
        recipePaint(recipeId, width, height, painter);
    }

    @FunctionalInterface
    interface RecipePainter {
        void paint(net.minecraft.client.gui.GuiGraphics graphics);
    }

    /**
     * 记一条"这里本该有数据但拿不到"的警告（例如非物品类的输入材料）。
     * 默认忽略，便于测试里写最简实现。
     */
    default void warn(String message) {
        // no-op
    }
}



