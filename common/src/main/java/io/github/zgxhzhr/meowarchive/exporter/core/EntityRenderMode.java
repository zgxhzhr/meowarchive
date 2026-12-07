package io.github.zgxhzhr.meowarchive.exporter.core;

/**
 * 实体图标的渲染方式。
 *
 * <p>{@link #VOID} 是默认方式：在虚空维度召唤实体，用游戏内摄像机实拍，
 * 玻璃/水等半透明层由完整渲染管线处理；{@link #OFFSCREEN} 是客户端离屏渲染，
 * 速度快、不传送玩家，但部分复杂模型可能缺层。效果不理想时可切换。
 */
public enum EntityRenderMode {
    VOID("void", "虚空拍照"),
    OFFSCREEN("offscreen", "离屏渲染");

    public final String id;
    public final String label;

    EntityRenderMode(String id, String label) {
        this.id = id;
        this.label = label;
    }

    /** 配置文件 / 自动导出配置里的字符串，未知值一律回落到虚空拍照。 */
    public static EntityRenderMode byId(String id) {
        if (id != null) {
            String value = id.trim();
            if (OFFSCREEN.id.equalsIgnoreCase(value)) {
                return OFFSCREEN;
            }
            // 兼容旧配置里 "capture" 的写法
            if ("capture".equalsIgnoreCase(value)) {
                return VOID;
            }
        }
        return VOID;
    }
}
