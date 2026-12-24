package io.github.zgxhzhr.meowarchive.exporter.core;

import java.util.LinkedHashSet;
import java.util.Set;

public final class ExportRequest {
    public final ExportMode mode;
    public final Set<String> namespaces = new LinkedHashSet<>();
    public final Set<Target.Kind> kinds = new LinkedHashSet<>();
    public final Set<Integer> sizes = new LinkedHashSet<>();
    /** 实体图标的渲染方式，启动导出时从配置/界面固化下来。 */
    public EntityRenderMode entityRenderMode = EntityRenderMode.CAPTURE;
    /** 物品图标的渲染方式，启动导出时从配置/界面固化下来。 */
    public ItemRenderMode itemRenderMode = ItemRenderMode.VANILLA;
    /** 是否跳过无名字 + MISC 的技术性实体，默认跳过。 */
    public boolean skipTechnicalEntities = true;
    public Target singleTarget;

    public ExportRequest(ExportMode mode) {
        this.mode = mode;
    }
}
