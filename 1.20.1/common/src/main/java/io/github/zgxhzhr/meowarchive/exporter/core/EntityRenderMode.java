package io.github.zgxhzhr.meowarchive.exporter.core;

/**
 * 实体图标的渲染方式。
 *
 * <p>{@link #OFFSCREEN} 是默认方式：客户端离屏渲染，速度快、不传送玩家。
 * {@link #CAPTURE} 会先在虚空维度真实生成实体，等客户端同步完成后再用单实体导出的
 * 离屏逻辑渲染这只真实实体，模组的生成/同步初始化都会正常执行，但会临时移动玩家。
 */
public enum EntityRenderMode {
    CAPTURE("capture", "虚空生成"),
    OFFSCREEN("offscreen", "离屏渲染");

    public final String id;
    public final String label;

    EntityRenderMode(String id, String label) {
        this.id = id;
        this.label = label;
    }

    /** 配置文件 / 自动导出配置里的字符串，未知值一律回落到离屏渲染。 */
    public static EntityRenderMode byId(String id) {
        if (id != null && CAPTURE.id.equalsIgnoreCase(id.trim())) {
            return CAPTURE;
        }
        return OFFSCREEN;
    }
}
