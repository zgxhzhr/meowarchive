package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.io.IOException;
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
    private static final FileToIdConverter STRUCTURES = FileToIdConverter.json("worldgen/structure");
    private static final FileToIdConverter POOLS = FileToIdConverter.json("worldgen/template_pool");

    /** 读取模板为快照部件。游戏内使用 {@link TemplateSnapshot#read}；测试无 Mixin 时可替换实现。 */
    @FunctionalInterface
    interface TemplateReader {
        TemplateSnapshot.Part read(StructureTemplate template, BlockPos position,
                                   StructurePlaceSettings settings, boolean ignoreAir);
    }

    private StructureResources() {}

    static List<Identifier> merge(Collection<Identifier> registered,
                                  Collection<Identifier> files, String namespace) {
        Set<Identifier> ids = new LinkedHashSet<>(registered);
        for (var file : files) ids.add(STRUCTURES.fileToId(file));
        return ids.stream().filter(id -> namespace == null || namespace.isBlank() || namespace.equals(id.getNamespace()))
                .sorted(Comparator.comparing(Identifier::toString)).toList();
    }

    static StructureData previewUnregistered(ResourceProvider resources,
                                             Function<Identifier, Optional<StructureTemplate>> load,
                                             Identifier id, HolderLookup<Block> lookup) {
        return previewUnregistered(resources, load, id, lookup, TemplateSnapshot::read);
    }

    /**
     * 26.4 的 StructureTemplate 构造与加载改为私有 / 静态工厂，JUnit 无法继承模拟 Mixin；
     * 这里允许测试替换模板读取方式。游戏内调用方始终使用默认的 {@link TemplateSnapshot#read}。
     */
    static StructureData previewUnregistered(ResourceProvider resources,
                                             Function<Identifier, Optional<StructureTemplate>> load,
                                             Identifier id, HolderLookup<Block> lookup,
                                             TemplateReader reader) {
        var definition = definition(resources, id);
        for (Identifier templateId : candidates(resources, id, definition)) {
            try {
                var template = load.apply(templateId);
                if (template.isEmpty()) continue;
                var root = reader.read(template.get(), BlockPos.ZERO, new StructurePlaceSettings(), false);
                var snapshot = TemplateAssembly.preview(resources, load,
                        id, root, definition, lookup, "unregistered", reader);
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

    static JsonObject definition(ResourceProvider resources, Identifier id) {
        return read(resources, STRUCTURES.idToFile(id));
    }

    /** 起始池的不同候选不能叠放在同一个原点。只挑一个可读模板，记录其真实 ID。 */
    static Set<Identifier> candidates(ResourceProvider resources, Identifier id, JsonObject definition) {
        Set<Identifier> ids = new LinkedHashSet<>(poolEntries(resources, definition.get("start_pool")).keySet());
        ids.add(id);
        return ids;
    }

    // true 表示旧式模板，空气不能覆盖已有方块。
    static Map<Identifier, Boolean> poolEntries(ResourceProvider resources, JsonElement start) {
        Map<Identifier, Boolean> ids = new LinkedHashMap<>();
        JsonObject pool = null;
        if (start != null && start.isJsonObject()) {
            pool = start.getAsJsonObject();
        } else {
            Identifier key = location(start);
            if (key != null) pool = read(resources, POOLS.idToFile(key));
        }
        if (pool != null && pool.has("elements") && pool.get("elements").isJsonArray()) {
            for (JsonElement entry : pool.getAsJsonArray("elements")) {
                if (!entry.isJsonObject()) continue;
                JsonElement element = entry.getAsJsonObject().get("element");
                if (element == null || !element.isJsonObject()) continue;
                Identifier template = location(element.getAsJsonObject().get("location"));
                if (template != null) {
                    var type = location(element.getAsJsonObject().get("element_type"));
                    ids.putIfAbsent(template, Identifier.withDefaultNamespace("legacy_single_pool_element").equals(type));
                }
            }
        }
        return ids;
    }

    private static Identifier location(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return null;
        return Identifier.tryParse(value.getAsString());
    }

    private static JsonObject read(ResourceProvider resources, Identifier file) {
        try (var reader = resources.openAsReader(file)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException | RuntimeException e) {
            ExporterLog.LOG.debug("结构资源读取失败 {}", file, e);
            return new JsonObject();
        }
    }
}
