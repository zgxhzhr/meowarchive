package io.github.zgxhzhr.meowarchive.exporter.core;

/**
 * 物品图标的渲染方式。
 *
 * <p>{@link #VANILLA} 是默认线路：直接走原版物品栏的 {@code GuiGraphics.renderItem}，
 * 光照、镜头和层叠与游戏内完全一致；{@link #OFFSCREEN} 是旧的离屏自绘，
 * 用平面打光并给 3D 方块补 1.3 倍亮度，部分方块会比原版亮。
 */
public enum ItemRenderMode {
    VANILLA("vanilla", "线路一"),
    OFFSCREEN("offscreen", "线路二");

    public final String id;
    public final String label;

    ItemRenderMode(String id, String label) {
        this.id = id;
        this.label = label;
    }

    /** 配置文件 / 自动导出配置里的字符串，未知值一律回落到原版线路。 */
    public static ItemRenderMode byId(String id) {
        if (id != null && OFFSCREEN.id.equalsIgnoreCase(id.trim())) {
            return OFFSCREEN;
        }
        return VANILLA;
    }
}
