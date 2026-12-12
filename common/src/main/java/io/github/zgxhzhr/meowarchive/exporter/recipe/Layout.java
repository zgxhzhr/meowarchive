package io.github.zgxhzhr.meowarchive.exporter.recipe;

/**
 * 资产落地形态，见 docs/recipe-export.md §4.5。
 */
public enum Layout {
    /** 默认：单文件双段，前若干行 {@code kind:"asset"}，其余 {@code kind:"recipe"}。 */
    DUAL("dual"),
    /** 侧车：配方文件 + 独立的资产文件。 */
    SIDECAR("sidecar"),
    /** 兼容：不写资产行，引用后面直接跟 base64。 */
    INLINE("inline");

    public final String key;

    Layout(String key) {
        this.key = key;
    }

    public static Layout of(String value) {
        if (value != null) {
            for (Layout layout : values()) {
                if (layout.key.equalsIgnoreCase(value.trim())) {
                    return layout;
                }
            }
        }
        return DUAL;
    }
}
