package io.github.zgxhzhr.meowarchive.exporter.core;

import java.util.LinkedHashSet;
import java.util.Set;

public final class ExportRequest {
    public final ExportMode mode;
    public final Set<String> namespaces = new LinkedHashSet<>();
    public final Set<Target.Kind> kinds = new LinkedHashSet<>();
    public final Set<Integer> sizes = new LinkedHashSet<>();
    public EntityRenderMode entityRenderMode = EntityRenderMode.VOID;
    /** 物品图标的渲染方式，启动导出时从配置/界面固化下来。 */
    public ItemRenderMode itemRenderMode = ItemRenderMode.VANILLA;
    public Target singleTarget;

    public ExportRequest(ExportMode mode) {
        this.mode = mode;
    }

    /** 归档和预览需要两种尺寸，只有独立的图标文件受尺寸选项限制。 */
    boolean needsIcon(int size) {
        return mode == ExportMode.FULL || mode == ExportMode.JSON_ONLY || sizes.contains(size);
    }
}
