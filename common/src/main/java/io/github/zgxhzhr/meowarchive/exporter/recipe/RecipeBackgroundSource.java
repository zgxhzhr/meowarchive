package io.github.zgxhzhr.meowarchive.exporter.recipe;

import java.awt.image.BufferedImage;

/**
 * 一个类别背景的渲染来源。必须在 GUI 阶段调用 {@link #render()}，
 * 否则读回像素是全透明的。实现由平台模块提供（JEI 的 {@code IDrawable}）。
 */
@FunctionalInterface
public interface RecipeBackgroundSource {
    BufferedImage render();
}
