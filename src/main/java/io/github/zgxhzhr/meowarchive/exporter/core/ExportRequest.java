package io.github.zgxhzhr.meowarchive.exporter.core;

import java.util.LinkedHashSet;
import java.util.Set;

public final class ExportRequest {
    public final ExportMode mode;
    public final Set<String> namespaces = new LinkedHashSet<>();
    public final Set<Target.Kind> kinds = new LinkedHashSet<>();
    public final Set<Integer> sizes = new LinkedHashSet<>();
    public Target singleTarget;
    /** 实体图标的渲染方式，默认虚空拍照。 */
    public EntityRenderMode entityRenderMode = EntityRenderMode.CAPTURE;
    /** 物品图标的渲染方式，默认原版线路。 */
    public ItemRenderMode itemRenderMode = ItemRenderMode.VANILLA;

    public ExportRequest(ExportMode mode) {
        this.mode = mode;
    }
}
