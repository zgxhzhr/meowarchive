package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.Job;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 一次遍历选中来源。图标启动成功后再安排结构，避免启动失败仍执行后续任务。 */
final class ExportPlan {
    private ExportPlan() {
    }

    static String start(SourceCatalog.Data catalog, Set<String> selected, ExportRequest request,
                        boolean structures, boolean biomes, boolean dimensions) {
        Map<Job, List<String>> jobs = new EnumMap<>(Job.class);
        for (String ns : selected) {
            SourceCatalog.Source source = catalog.byNs.get(ns);
            if (source != null) {
                if (structures && source.hasKind(SourceCatalog.KIND_STRUCTURE)) add(jobs, Job.STRUCTURE, ns);
                if (biomes && source.hasKind(SourceCatalog.KIND_BIOME)) add(jobs, Job.BIOME, ns);
                if (dimensions && source.hasKind(SourceCatalog.KIND_DIMENSION)) add(jobs, Job.DIMENSION, ns);
            }
            Set<Target.Kind> kinds = request.kinds;
            if (kinds.contains(Target.Kind.ITEM) && catalog.hasPackItems(ns)) request.datapackNamespaces.add(ns);
            if (kinds.contains(Target.Kind.ITEM) && catalog.registryItems.contains(ns)
                    || kinds.contains(Target.Kind.ENTITY) && catalog.registryEntities.contains(ns)
                    || kinds.contains(Target.Kind.EFFECT) && catalog.registryEffects.contains(ns)
                    || kinds.contains(Target.Kind.FLUID) && catalog.registryFluids.contains(ns)) {
                request.namespaces.add(ns);
            }
        }
        if (!request.namespaces.isEmpty() || !request.datapackNamespaces.isEmpty()) {
            String error = ExportService.get().start(request);
            if (error != null) return error;
        } else if (jobs.isEmpty()) {
            return "所选来源没有可导出的内容";
        }
        if (!jobs.isEmpty()) StructureExportService.get().queueAfterIcons(jobs);
        return null;
    }

    private static void add(Map<Job, List<String>> jobs, Job job, String ns) {
        jobs.computeIfAbsent(job, ignored -> new ArrayList<>()).add(ns);
    }
}
