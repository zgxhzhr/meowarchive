package io.github.zgxhzhr.meowarchive.exporter.render;

/**
 * 单方块预览/导出的渲染参数，与实体那套参数分开，避免界面里的滑条互相干扰。
 */
public final class BlockRenderOptions {
    /** 水平旋转角度。默认 -45°：能同时看到正面和侧面。 */
    public float yaw = -45.0F;
    /** 俯仰角度。正值表示从上往下看，能看到顶面。 */
    public float pitch = 30.0F;
    public float zoom = 1.0F;
    public float offsetX = 0.0F;
    public float offsetY = 0.0F;
    public float brightness = 1.0F;
    public boolean transparent = true;
    public int background = 0xFF202020;
}
