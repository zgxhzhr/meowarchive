package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.feature.structures.JigsawPlacement;
import net.minecraft.world.level.levelgen.feature.structures.ListPoolElement;
import net.minecraft.world.level.levelgen.feature.structures.SinglePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructurePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;

/**
 * 1.15.2 的拼图模板池与起始池查询。
 *
 * <p>1.15.2 没有 `worldgen/structure`、`worldgen/template_pool` 数据包目录，结构由
 * {@code Registry.STRUCTURE_FEATURE} 注册，模板池登记在内存中的
 * {@code JigsawPlacement.POOLS}。这里按结构 ID 反查原版起始池，并把池里的元素、模板
 * 读成 {@link TemplateSnapshot.Part}，供沿拼图连接块合成预览使用。
 *
 * <p>只读当前游戏里的模板与模板池，不注册结构、不执行条件、不向世界放置方块。
 */
final class StructureResources {
    private static final ResourceLocation EMPTY_POOL = new ResourceLocation("minecraft", "empty");
    /** 原版拼图结构 → 起始池。1.15.2 的起始池写在结构配置里，按结构 ID 反查需要这张表。 */
    private static final Map<ResourceLocation, List<ResourceLocation>> START_POOLS = new LinkedHashMap<>();
    private static volatile boolean poolsLoaded;
    private static final Map<String, Field> FIELD_CACHE = new HashMap<>();

    static {
        START_POOLS.put(new ResourceLocation("minecraft", "pillager_outpost"), Collections.singletonList(
                new ResourceLocation("minecraft", "pillager_outpost/base_plates")));
        START_POOLS.put(new ResourceLocation("minecraft", "village"), Arrays.asList(
                new ResourceLocation("minecraft", "village/plains/town_centers"),
                new ResourceLocation("minecraft", "village/desert/town_centers"),
                new ResourceLocation("minecraft", "village/savanna/town_centers"),
                new ResourceLocation("minecraft", "village/snowy/town_centers"),
                new ResourceLocation("minecraft", "village/taiga/town_centers")));
    }

    private StructureResources() {
    }

    /** 结构 ID 对应的原版起始池；未知结构返回空表。 */
    static List<ResourceLocation> startPools(ResourceLocation structureId) {
        List<ResourceLocation> pools = START_POOLS.get(structureId);
        return pools == null ? Collections.<ResourceLocation>emptyList() : pools;
    }

    /** 拼图展开层数：前哨站固定 7 层，村庄默认 6 层。 */
    static int depthFor(ResourceLocation structureId) {
        return structureId != null && "pillager_outpost".equals(structureId.getPath()) ? 7 : 6;
    }

    /** 按原版配置延迟初始化模板池（前哨站与各村庄的池都在各自类的静态初始化里注册）。 */
    static void ensurePools() {
        if (poolsLoaded) {
            return;
        }
        synchronized (StructureResources.class) {
            if (poolsLoaded) {
                return;
            }
            try {
                Class.forName("net.minecraft.world.level.levelgen.structure.PillagerOutpostPieces");
                Class.forName("net.minecraft.world.level.levelgen.feature.VillagePieces");
            } catch (Throwable failure) {
                ExporterLog.LOG.debug("模板池初始化失败：{}", failure.toString());
            }
            poolsLoaded = true;
        }
    }

    /** 取一个可用的模板池；空池或不存在时返回 null。 */
    static StructureTemplatePool pool(ResourceLocation poolId) {
        if (poolId == null || poolId.getPath().isEmpty() || EMPTY_POOL.equals(poolId)) {
            return null;
        }
        ensurePools();
        StructureTemplatePool pool = JigsawPlacement.POOLS.getPool(poolId);
        if (pool == null || pool == StructureTemplatePool.EMPTY || pool == StructureTemplatePool.INVALID) {
            return null;
        }
        return pool;
    }

    /** 池里按权重展开后的模板元素，同一元素只保留一次；固定种子保证同一次导出可复现。 */
    static List<StructurePoolElement> elements(ResourceLocation poolId, long seed) {
        StructureTemplatePool pool = pool(poolId);
        if (pool == null) {
            return Collections.emptyList();
        }
        List<StructurePoolElement> out = new ArrayList<>();
        Set<StructurePoolElement> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            for (StructurePoolElement element : pool.getShuffledTemplates(new Random(seed))) {
                if (element != null && seen.add(element)) {
                    out.add(element);
                }
            }
        } catch (RuntimeException failure) {
            ExporterLog.LOG.debug("模板池 {} 读取失败：{}", poolId, failure.toString());
        }
        return out;
    }

    /** 单个池元素的模板位置；列表元素或空元素返回 null。 */
    static ResourceLocation templateLocation(SinglePoolElement element) {
        Object value = readField(element, "location");
        return value instanceof ResourceLocation ? (ResourceLocation) value : null;
    }

    /**
     * 把一个池元素读成若干模板部件。列表元素递归展开，功能元素与空元素跳过并计入缺失。
     * 返回未能解析的部件数。
     */
    static int collectParts(List<TemplateSnapshot.Part> out, ResourceLocation id,
                            StructurePoolElement element, BlockPos pos, Rotation rotation,
                            Function<ResourceLocation, StructureTemplate> loader) {
        if (element instanceof ListPoolElement) {
            Object value = readField(element, "elements");
            if (!(value instanceof List)) {
                return 1;
            }
            int missed = 0;
            for (Object child : (List<?>) value) {
                missed += child instanceof StructurePoolElement
                        ? collectParts(out, id, (StructurePoolElement) child, pos, rotation, loader) : 1;
            }
            return missed;
        }
        if (!(element instanceof SinglePoolElement)) {
            return 1;
        }
        ResourceLocation location = templateLocation((SinglePoolElement) element);
        if (location == null) {
            return 1;
        }
        StructureTemplate template;
        try {
            template = loader.apply(location);
        } catch (RuntimeException failure) {
            ExporterLog.LOG.debug("模板 {} 读取失败：{}", location, failure.toString());
            return 1;
        }
        if (template == null) {
            return 1;
        }
        try {
            out.add(TemplateSnapshot.read(id, template, pos,
                    new StructurePlaceSettings().setRotation(rotation), false));
            return 0;
        } catch (RuntimeException failure) {
            ExporterLog.LOG.debug("模板 {} 无法读取部件：{}", location, failure.toString());
            return 1;
        }
    }

    /**
     * 按结构 ID 对应的起始池合成预览：取池里第一个能读出部件的候选，作为根模板。
     * 根模板只有一件时沿拼图连接块继续展开，多件时直接合成。
     */
    static StructureData previewStartPool(ResourceLocation id, List<ResourceLocation> poolIds,
                                          Function<ResourceLocation, StructureTemplate> loader,
                                          String mode, int depth) {
        for (ResourceLocation poolId : poolIds) {
            for (StructurePoolElement element : elements(poolId, 0L)) {
                try {
                    List<TemplateSnapshot.Part> parts = new ArrayList<>();
                    int missing = collectParts(parts, id, element, BlockPos.ZERO, Rotation.NONE, loader);
                    if (parts.isEmpty()) {
                        continue;
                    }
                    ResourceLocation template = element instanceof SinglePoolElement
                            ? templateLocation((SinglePoolElement) element) : null;
                    StructureData data;
                    if (template != null && parts.size() == 1) {
                        data = TemplateAssembly.preview(loader, id, parts.get(0), mode, depth);
                    } else {
                        data = TemplateSnapshot.compose(id, parts, mode);
                        data.templateSource.addProperty("unresolvedPieces", missing);
                    }
                    if (template != null) {
                        data.templateSource.addProperty("template", template.toString());
                    }
                    return data;
                } catch (RuntimeException failure) {
                    ExporterLog.LOG.debug("结构 {} 起始池 {} 合成失败：{}", id, poolId, failure.toString());
                }
            }
        }
        return null;
    }

    /**
     * 未注册结构的预览：先找同名模板，再按同 ID 的模板池与已知起始池沿拼图连接块合成。
     * 都找不到时返回 null，由调用方按失败记录。
     */
    static StructureData previewUnregistered(ResourceLocation id,
                                             Function<ResourceLocation, StructureTemplate> loader,
                                             ResourceManager resources) {
        StructureTemplate sameName = null;
        try {
            sameName = loader.apply(id);
        } catch (RuntimeException failure) {
            ExporterLog.LOG.debug("同名模板 {} 读取失败：{}", id, failure.toString());
        }
        if (sameName != null) {
            try {
                StructureData data = directTemplate(id, sameName, "unregistered");
                data.templateSource.addProperty("registered", false);
                data.templateSource.addProperty("template", id.toString());
                MissingTemplateBlocks.annotate(resources, id, data);
                return data;
            } catch (RuntimeException failure) {
                ExporterLog.LOG.debug("同名模板 {} 无法合成：{}", id, failure.toString());
            }
        }
        List<ResourceLocation> pools = new ArrayList<>();
        pools.add(id);
        pools.addAll(startPools(id));
        StructureData data = previewStartPool(id, pools, loader, "unregistered", depthFor(id));
        if (data != null) {
            data.templateSource.addProperty("registered", false);
            return data;
        }
        return null;
    }

    static StructureData previewUnregistered(ResourceLocation id,
                                             Function<ResourceLocation, StructureTemplate> loader) {
        return previewUnregistered(id, loader, null);
    }

    /**
     * 已注册结构整体生成失败时的兜底：先同名模板，再按原结构的起始池合成。
     */
    static StructureData fallbackTemplate(ResourceLocation id,
                                          Function<ResourceLocation, StructureTemplate> loader,
                                          ResourceManager resources) {
        StructureTemplate sameName = null;
        try {
            sameName = loader.apply(id);
        } catch (RuntimeException failure) {
            ExporterLog.LOG.debug("同名模板 {} 读取失败：{}", id, failure.toString());
        }
        if (sameName != null) {
            try {
                StructureData data = directTemplate(id, sameName, "sameName");
                data.templateSource.addProperty("template", id.toString());
                MissingTemplateBlocks.annotate(resources, id, data);
                return data;
            } catch (RuntimeException failure) {
                ExporterLog.LOG.debug("同名模板 {} 无法合成：{}", id, failure.toString());
            }
        }
        return previewStartPool(id, startPools(id), loader, "startPool", depthFor(id));
    }

    static StructureData fallbackTemplate(ResourceLocation id,
                                          Function<ResourceLocation, StructureTemplate> loader) {
        return fallbackTemplate(id, loader, null);
    }

    /** 单个模板直接合成快照。 */
    static StructureData directTemplate(ResourceLocation id, StructureTemplate template, String mode) {
        TemplateSnapshot.Part part = TemplateSnapshot.read(id, template, BlockPos.ZERO,
                new StructurePlaceSettings(), false);
        return TemplateSnapshot.compose(id, Collections.singletonList(part), mode);
    }

    private static Object readField(Object target, String name) {
        try {
            Field field = FIELD_CACHE.get(name);
            if (field == null) {
                Class<?> type = target.getClass();
                while (type != null) {
                    try {
                        field = type.getDeclaredField(name);
                        break;
                    } catch (NoSuchFieldException missing) {
                        type = type.getSuperclass();
                    }
                }
                if (field == null) {
                    return null;
                }
                field.setAccessible(true);
                FIELD_CACHE.put(name, field);
            }
            return field.get(target);
        } catch (Throwable failure) {
            return null;
        }
    }
}
