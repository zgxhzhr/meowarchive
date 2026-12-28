package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.RegistryWriteOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** 例如模组只往村庄注入街道，房屋由街道上的拼图方块连接。仅跟随运行时池，不枚举磁盘候选。 */
final class LinkedParts {
    private LinkedParts() {}

    /** 只把位移和旋转带到抓取阶段，不把整份模板留在导出队列中。 */
    record Join(ResourceLocation street, BlockPos offset, Rotation rotation) {
        StructureData assemble(ResourceLocation house, Function<ResourceLocation, Optional<StructureTemplate>> load,
                               Registry<Block> lookup) {
            StructureTemplate roadTemplate = load.apply(street).orElseThrow(
                    () -> new IllegalStateException("街道模板不存在：" + street));
            StructureTemplate buildingTemplate = load.apply(house).orElseThrow(
                    () -> new IllegalStateException("房屋模板不存在：" + house));
            TemplateSnapshot.Part road = TemplateSnapshot.read(roadTemplate, BlockPos.ZERO,
                    new StructurePlaceSettings(), true);
            TemplateSnapshot.Part building = TemplateSnapshot.read(buildingTemplate, offset,
                    new StructurePlaceSettings().setRotation(rotation), true);
            StructureData data = TemplateSnapshot.join(house, road, building, lookup);
            data.templateSource.addProperty("street", street.toString());
            return data;
        }
    }

    record Plan(List<ResourceLocation> templates, Map<ResourceLocation, Join> joins) {
        static final Plan EMPTY = new Plan(List.of(), Map.of());

        private HashSet<ResourceLocation> pairedStreets() {
            HashSet<ResourceLocation> streets = new HashSet<>();
            joins.values().forEach(join -> streets.add(join.street()));
            return streets;
        }

        /** 裸模板回退也可能列出同一对模板，交给追加部件阶段统一处理。 */
        List<ResourceLocation> standalone(List<ResourceLocation> raw) {
            if (joins.isEmpty()) return raw;
            HashSet<ResourceLocation> streets = pairedStreets();
            List<ResourceLocation> out = new ArrayList<>();
            for (ResourceLocation id : raw) {
                if (!joins.containsKey(id) && !streets.contains(id)) out.add(id);
            }
            return out;
        }

        /** 房屋先输出。只有拼装页成功写入汇总，才从剩余队列移除对应街道。 */
        List<ResourceLocation> queue() {
            HashSet<ResourceLocation> streets = pairedStreets();
            List<ResourceLocation> result = new ArrayList<>(templates);
            result.sort(java.util.Comparator.comparing(streets::contains));
            return result;
        }

        void afterWrite(List<ResourceLocation> queue, StructureData data) {
            Join join = joins.get(data.id);
            if (join != null && data.templateSource != null && data.templateSource.has("street")
                    && join.street().toString().equals(data.templateSource.get("street").getAsString())) {
                queue.remove(join.street());
            }
        }
    }

    static Plan expand(MinecraftServer server, List<InjectedParts.Injection> injected) {
        if (injected.isEmpty()) return Plan.EMPTY;
        Registry<net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool> registry =
                server.registryAccess().registryOrThrow(Registry.TEMPLATE_POOL_REGISTRY);
        com.mojang.serialization.DynamicOps<com.google.gson.JsonElement> ops =
                RegistryWriteOps.create(JsonOps.INSTANCE, server.registryAccess());
        return expand(injected, server.getStructureManager()::get, id -> {
            net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool pool = registry.get(id);
            if (pool == null) return List.<ResourceLocation>of();
            return InjectedParts.readLive(pool, ops).keySet().stream().sorted().toList();
        });
    }

    static Plan expand(List<InjectedParts.Injection> injected,
                       Function<ResourceLocation, Optional<StructureTemplate>> load,
                       Function<ResourceLocation, List<ResourceLocation>> poolEntries) {
        LinkedHashSet<ResourceLocation> found = new LinkedHashSet<>();
        HashSet<ResourceLocation> streets = new HashSet<>();
        for (InjectedParts.Injection entry : injected) {
            found.add(entry.template());
            String path = entry.pool().getPath();
            if (path.startsWith("village/") && path.endsWith("/streets")) streets.add(entry.template());
        }
        HashSet<ResourceLocation> roots = new HashSet<>(found);
        Map<ResourceLocation, Join> joins = new HashMap<>();
        HashSet<ResourceLocation> ambiguous = new HashSet<>();
        Map<ResourceLocation, ResourceLocation> firstHouse = new HashMap<>();
        HashSet<ResourceLocation> branching = new HashSet<>();
        ArrayDeque<ResourceLocation> pending = new ArrayDeque<>(found);
        Map<ResourceLocation, List<ResourceLocation>> pools = new HashMap<>();
        Map<ResourceLocation, List<StructureBlockInfo>> joints = new HashMap<>();
        while (!pending.isEmpty()) {
            ResourceLocation parent = pending.removeFirst();
            // 不能顺着原版街道、装饰等连接把整个村庄都作为追加件导出。
            String owner = parent.getNamespace();
            if ("minecraft".equals(owner)) continue;
            for (StructureBlockInfo source : joints.computeIfAbsent(parent, id -> connectors(load, id))) {
                ResourceLocation pool = ResourceLocation.tryParse(source.nbt.getString("pool"));
                if (pool == null || !owner.equals(pool.getNamespace())) continue;
                for (ResourceLocation child : pools.computeIfAbsent(pool, poolEntries)) {
                    if (!owner.equals(child.getNamespace()) || roots.contains(child)) continue;
                    if (found.contains(child) && !streets.contains(parent)) continue;
                    List<StructureBlockInfo> inputs = joints.computeIfAbsent(child, id -> connectors(load, id));
                    List<Join> matches = matches(parent, source, inputs);
                    if (matches.isEmpty()) continue;
                    if (streets.contains(parent)) {
                        Join join = matches.get(0);
                        if (matches.size() > 1) ambiguous.add(child);
                        ResourceLocation first = firstHouse.putIfAbsent(parent, child);
                        if (first != null && !first.equals(child)) branching.add(parent);
                        Join previous = joins.putIfAbsent(child, join);
                        if (previous != null && !previous.equals(join)) ambiguous.add(child);
                    }
                    if (!found.add(child)) continue;
                    pending.addLast(child);
                    ExporterLog.LOG.info("追加部件拼图连接：{} → {} → {}", parent, pool, child);
                }
            }
        }
        // 同一条街道有多个候选房屋，或多条街道共用一个房屋时，保留独立预览。
        joins.entrySet().removeIf(e -> ambiguous.contains(e.getKey()) || branching.contains(e.getValue().street()));
        return new Plan(List.copyOf(found), Map.copyOf(joins));
    }

    private static List<StructureBlockInfo> connectors(Function<ResourceLocation, Optional<StructureTemplate>> load,
                                                       ResourceLocation id) {
        try {
            Optional<StructureTemplate> template = load.apply(id);
            if (!template.isPresent()) return List.of();
            List<StructureBlockInfo> out = new ArrayList<>();
            for (StructureBlockInfo info : template.get().filterBlocks(BlockPos.ZERO,
                    new StructurePlaceSettings(), Blocks.JIGSAW)) {
                if (info.nbt != null) out.add(info);
            }
            return out;
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("读取追加部件 {} 的拼图连接失败", id, failure);
            return List.of();
        }
    }

    private static List<Join> matches(ResourceLocation parent, StructureBlockInfo source, List<StructureBlockInfo> inputs) {
        String target = source.nbt.getString("target");
        if (target.isEmpty()) return List.of();
        Join first = null;
        for (StructureBlockInfo input : inputs) {
            if (!target.equals(input.nbt.getString("name"))) continue;
            for (Rotation rotation : Rotation.values()) {
                StructureBlockInfo rotated = new StructureBlockInfo(input.pos,
                        input.state.rotate(rotation), input.nbt);
                if (JigsawBlock.canAttach(source, rotated)) {
                    BlockPos door = source.pos.relative(JigsawBlock.getFrontFacing(source.state));
                    Join join = new Join(parent, door.subtract(input.pos.rotate(rotation)), rotation);
                    if (first != null && !first.equals(join)) return List.of(first, join);
                    first = join;
                }
            }
        }
        return first == null ? List.of() : List.of(first);
    }
}
