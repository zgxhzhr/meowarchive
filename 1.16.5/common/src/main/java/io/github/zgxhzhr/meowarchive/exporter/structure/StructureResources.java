package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.levelgen.feature.structures.LegacySinglePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.SinglePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructurePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;

/**
 * 仅用于读取当前数据包的结构资源。不会注册结构、执行条件或向世界放置方块。
 *
 * <p>1.16.5 原版把结构定义与模板池都注册在代码里，不读取 {@code worldgen/structure} 与
 * {@code worldgen/template_pool} 目录；这里仍按资源路径扫描，是为了兼容按新版本格式附带
 * 定义文件的数据包或模组。模板池资源缺失时回退到注册表里已有的 {@link StructureTemplatePool}。
 */
final class StructureResources {
    private static final String STRUCTURES = "worldgen/structure/";
    private static final String POOLS = "worldgen/template_pool/";
    /** 旧版本没有原版条件加载器；这些字段只原样记录，不做评估。 */
    private static final String[] CONDITION_KEYS = {"neoforge:conditions", "forge:conditions"};

    private StructureResources() {
    }

    static List<ResourceLocation> merge(Collection<ResourceLocation> registered,
                                        Collection<ResourceLocation> files, String namespace) {
        Set<ResourceLocation> ids = new LinkedHashSet<ResourceLocation>(registered);
        for (ResourceLocation file : files) {
            ResourceLocation id = fileToId(file, STRUCTURES);
            if (id != null) {
                ids.add(id);
            }
        }
        java.util.List<ResourceLocation> out = new java.util.ArrayList<ResourceLocation>();
        for (ResourceLocation id : ids) {
            if (namespace == null || namespace.isEmpty() || namespace.equals(id.getNamespace())) {
                out.add(id);
            }
        }
        java.util.Collections.sort(out, new Comparator<ResourceLocation>() {
            @Override
            public int compare(ResourceLocation a, ResourceLocation b) {
                return a.toString().compareTo(b.toString());
            }
        });
        return out;
    }

    static StructureData previewUnregistered(ResourceManager resources,
                                             Function<ResourceLocation, StructureTemplate> load,
                                             Function<ResourceLocation, StructureTemplatePool> registryPools,
                                             ResourceLocation id) {
        JsonObject definition = definition(resources, id);
        for (ResourceLocation templateId : candidates(resources, id, definition, registryPools)) {
            try {
                StructureTemplate template = load.apply(templateId);
                if (template == null) {
                    continue;
                }
                TemplateSnapshot.Part root = TemplateSnapshot.read(id, template, net.minecraft.core.BlockPos.ZERO,
                        new net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings(), false);
                StructureData snapshot = TemplateAssembly.preview(resources, load, registryPools,
                        id, root, definition, 0, "unregistered");
                snapshot.templateSource.addProperty("registered", false);
                snapshot.templateSource.addProperty("template", templateId.toString());
                if (snapshot.templateSource.get("templates").getAsInt() == 1) {
                    MissingTemplateBlocks.annotate(resources, templateId, snapshot);
                }
                JsonElement conditions = conditions(definition);
                if (conditions != null) {
                    snapshot.templateSource.add("conditions", conditions);
                }
                ExporterLog.LOG.info("结构 {} 未注册，按资源模板 {} 输出局部预览", id, templateId);
                return snapshot;
            } catch (RuntimeException failure) {
                ExporterLog.LOG.warn("未注册结构 {} 读取模板 {} 失败", id, templateId, failure);
            }
        }
        throw new IllegalStateException("结构未注册且未找到可用模板：" + id);
    }

    private static JsonElement conditions(JsonObject definition) {
        for (String key : CONDITION_KEYS) {
            if (definition.has(key)) {
                return definition.get(key);
            }
        }
        return null;
    }

    static JsonObject definition(ResourceManager resources, ResourceLocation id) {
        JsonObject json = readIfPresent(resources, idToFile(id, STRUCTURES));
        return json == null ? new JsonObject() : json;
    }

    /** 起始池的不同候选不能叠放在同一个原点。只挑一个可读模板，记录其真实 ID。 */
    static Set<ResourceLocation> candidates(ResourceManager resources, ResourceLocation id, JsonObject definition,
                                            Function<ResourceLocation, StructureTemplatePool> registryPools) {
        Set<ResourceLocation> ids = new LinkedHashSet<ResourceLocation>(
                poolEntries(resources, definition.get("start_pool"), registryPools).keySet());
        ids.add(id);
        return ids;
    }

    /**
     * 模板池条目。优先读数据包里的 {@code worldgen/template_pool/<路径>.json}；
     * 1.16.5 原版模板池由代码注册，资源文件不存在时回退注册表。
     *
     * @return 模板 ID → 是否旧式模板（true 表示空气不能覆盖已有方块）
     */
    static Map<ResourceLocation, Boolean> poolEntries(ResourceManager resources, JsonElement start,
                                                      Function<ResourceLocation, StructureTemplatePool> registryPools) {
        Map<ResourceLocation, Boolean> ids = new LinkedHashMap<ResourceLocation, Boolean>();
        JsonObject pool = null;
        ResourceLocation key = location(start);
        if (start != null && start.isJsonObject()) {
            pool = start.getAsJsonObject();
        } else if (key != null) {
            pool = readIfPresent(resources, idToFile(key, POOLS));
            if (pool == null && registryPools != null) {
                StructureTemplatePool registered = registryPools.apply(key);
                if (registered != null) {
                    for (StructurePoolElement element : registered.getShuffledTemplates(new Random(0L))) {
                        if (!(element instanceof SinglePoolElement)) {
                            continue;
                        }
                        ResourceLocation template = TemplateSnapshot.templateLocation((SinglePoolElement) element);
                        if (template != null) {
                            ids.put(template, Boolean.valueOf(element instanceof LegacySinglePoolElement));
                        }
                    }
                }
            }
        }
        if (pool != null && pool.has("elements") && pool.get("elements").isJsonArray()) {
            for (JsonElement entry : pool.getAsJsonArray("elements")) {
                if (!entry.isJsonObject()) {
                    continue;
                }
                JsonElement element = entry.getAsJsonObject().get("element");
                if (element == null || !element.isJsonObject()) {
                    continue;
                }
                ResourceLocation template = location(element.getAsJsonObject().get("location"));
                if (template != null) {
                    ResourceLocation type = location(element.getAsJsonObject().get("element_type"));
                    ids.putIfAbsent(template,
                            Boolean.valueOf(new ResourceLocation("minecraft", "legacy_single_pool_element").equals(type)));
                }
            }
        }
        return ids;
    }

    private static ResourceLocation fileToId(ResourceLocation file, String prefix) {
        String path = file.getPath();
        if (!path.startsWith(prefix) || !path.endsWith(".json")) {
            return null;
        }
        return new ResourceLocation(file.getNamespace(),
                path.substring(prefix.length(), path.length() - ".json".length()));
    }

    private static ResourceLocation idToFile(ResourceLocation id, String prefix) {
        return new ResourceLocation(id.getNamespace(), prefix + id.getPath() + ".json");
    }

    private static ResourceLocation location(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            return null;
        }
        return ResourceLocation.tryParse(value.getAsString());
    }

    private static JsonObject readIfPresent(ResourceManager resources, ResourceLocation file) {
        if (resources == null) {
            return null;
        }
        try {
            Resource resource = resources.getResource(file);
            if (resource == null) {
                return null;
            }
            try (Resource open = resource;
                 InputStreamReader reader = new InputStreamReader(open.getInputStream(), StandardCharsets.UTF_8)) {
                JsonElement parsed = new JsonParser().parse(reader);
                return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
            }
        } catch (IOException | RuntimeException e) {
            ExporterLog.LOG.debug("结构资源读取失败 {}", file, e);
            return null;
        }
    }
}
