package io.github.zgxhzhr.meowarchive.exporter.core;

/**
 * 物品图标的渲染方式。
 *
 * <p>{@link #VANILLA} 是默认线路：不覆盖打光，沿用原版 GUI 物品的光照管线，
 * 光照、镜头和层叠与游戏内一致；{@link #OFFSCREEN} 是旧的离屏自绘，
 * 用平面打光，部分 3D 方块会比原版亮。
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
