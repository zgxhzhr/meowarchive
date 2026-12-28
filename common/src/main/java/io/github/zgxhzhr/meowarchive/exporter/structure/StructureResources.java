package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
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
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** 仅用于读取当前数据包的结构资源。不会注册结构、执行条件或向世界放置方块。 */
final class StructureResources {
    private static final String STRUCTURES = "worldgen/structure/";
    private static final String POOLS = "worldgen/template_pool/";

    private StructureResources() {}

    static List<ResourceLocation> merge(Collection<ResourceLocation> registered,
                                        Collection<ResourceLocation> files, String namespace) {
        Set<ResourceLocation> ids = new LinkedHashSet<>(registered);
        for (ResourceLocation file : files) {
            ResourceLocation id = fileToId(file, STRUCTURES);
            if (id != null) ids.add(id);
        }
        return ids.stream().filter(id -> namespace == null || namespace.isEmpty() || namespace.equals(id.getNamespace()))
                .sorted(Comparator.comparing(ResourceLocation::toString)).collect(java.util.stream.Collectors.toList());
    }

    static StructureData previewUnregistered(ResourceManager resources,
                                             Function<ResourceLocation, Optional<StructureTemplate>> load,
                                             ResourceLocation id, Registry<Block> lookup) {
        JsonObject definition = definition(resources, id);
        for (ResourceLocation templateId : candidates(resources, id, definition)) {
            try {
                Optional<StructureTemplate> template = load.apply(templateId);
                if (!template.isPresent()) continue;
                TemplateSnapshot.Part root = TemplateSnapshot.read(template.get(), BlockPos.ZERO, new StructurePlaceSettings(), false);
                StructureData snapshot = TemplateAssembly.preview(resources, load,
                        id, root, definition, lookup, "unregistered");
                snapshot.templateSource.addProperty("registered", false);
                snapshot.templateSource.addProperty("template", templateId.toString());
                if (snapshot.templateSource.get("templates").getAsInt() == 1) {
                    MissingTemplateBlocks.annotate(resources, templateId, snapshot);
                }
                if (definition.has("neoforge:conditions")) {
                    snapshot.templateSource.add("conditions", definition.get("neoforge:conditions"));
                }
                ExporterLog.LOG.info("结构 {} 未注册，按资源模板 {} 输出局部预览", id, templateId);
                return snapshot;
            } catch (RuntimeException failure) {
                ExporterLog.LOG.warn("未注册结构 {} 读取模板 {} 失败", id, templateId, failure);
            }
        }
        throw new IllegalStateException("结构未注册且未找到可用模板：" + id);
    }

    static JsonObject definition(ResourceManager resources, ResourceLocation id) {
        return read(resources, idToFile(id, STRUCTURES));
    }

    /** 起始池的不同候选不能叠放在同一个原点。只挑一个可读模板，记录其真实 ID。 */
    static Set<ResourceLocation> candidates(ResourceManager resources, ResourceLocation id, JsonObject definition) {
        Set<ResourceLocation> ids = new LinkedHashSet<>(poolEntries(resources, definition.get("start_pool")).keySet());
        ids.add(id);
        return ids;
    }

    // true 表示旧式模板，空气不能覆盖已有方块。
    static Map<ResourceLocation, Boolean> poolEntries(ResourceManager resources, JsonElement start) {
        Map<ResourceLocation, Boolean> ids = new LinkedHashMap<>();
        JsonObject pool = null;
        if (start != null && start.isJsonObject()) {
            pool = start.getAsJsonObject();
        } else {
            ResourceLocation key = location(start);
            if (key != null) pool = read(resources, idToFile(key, POOLS));
        }
        if (pool != null && pool.has("elements") && pool.get("elements").isJsonArray()) {
            for (JsonElement entry : pool.getAsJsonArray("elements")) {
                if (!entry.isJsonObject()) continue;
                JsonElement element = entry.getAsJsonObject().get("element");
                if (element == null || !element.isJsonObject()) continue;
                ResourceLocation template = location(element.getAsJsonObject().get("location"));
                if (template != null) {
                    ResourceLocation type = location(element.getAsJsonObject().get("element_type"));
                    ids.putIfAbsent(template, new ResourceLocation("minecraft", "legacy_single_pool_element").equals(type));
                }
            }
        }
        return ids;
    }

    private static ResourceLocation fileToId(ResourceLocation file, String prefix) {
        String path = file.getPath();
        if (!path.startsWith(prefix) || !path.endsWith(".json")) return null;
        return new ResourceLocation(file.getNamespace(), path.substring(prefix.length(), path.length() - ".json".length()));
    }

    private static ResourceLocation idToFile(ResourceLocation id, String prefix) {
        return new ResourceLocation(id.getNamespace(), prefix + id.getPath() + ".json");
    }

    private static ResourceLocation location(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return null;
        return ResourceLocation.tryParse(value.getAsString());
    }

    private static JsonObject read(ResourceManager resources, ResourceLocation file) {
        try (Resource resource = resources.getResource(file);
             InputStreamReader reader = new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException | RuntimeException e) {
            ExporterLog.LOG.debug("结构资源读取失败 {}", file, e);
            return new JsonObject();
        }
    }
}
