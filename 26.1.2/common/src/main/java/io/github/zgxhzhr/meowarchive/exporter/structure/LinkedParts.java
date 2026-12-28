package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.JigsawBlockEntity;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.JigsawBlockInfo;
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
    record Join(Identifier street, BlockPos offset, Rotation rotation) {
        StructureData assemble(Identifier house, Function<Identifier, Optional<StructureTemplate>> load,
                               HolderLookup<Block> lookup) {
            return assemble(house, load, lookup, TemplateSnapshot::read);
        }

        /** 26.4 的模板构造为私有，测试可替换读取方式；游戏内始终使用 {@link TemplateSnapshot#read}。 */
        StructureData assemble(Identifier house, Function<Identifier, Optional<StructureTemplate>> load,
                               HolderLookup<Block> lookup, TemplateSnapshot.Reader reader) {
            var road = reader.read(load.apply(street).orElseThrow(), BlockPos.ZERO,
                    new StructurePlaceSettings(), true);
            var building = reader.read(load.apply(house).orElseThrow(), offset,
                    new StructurePlaceSettings().setRotation(rotation), true);
            var data = TemplateSnapshot.join(house, road, building, lookup);
            data.templateSource.addProperty("street", street.toString());
            return data;
        }
    }

    record Plan(List<Identifier> templates, Map<Identifier, Join> joins) {
        static final Plan EMPTY = new Plan(List.of(), Map.of());

        private HashSet<Identifier> pairedStreets() {
            var streets = new HashSet<Identifier>();
            joins.values().forEach(join -> streets.add(join.street()));
            return streets;
        }

        /** 裸模板回退也可能列出同一对模板，交给追加部件阶段统一处理。 */
        List<Identifier> standalone(List<Identifier> raw) {
            if (joins.isEmpty()) return raw;
            var streets = pairedStreets();
            return raw.stream().filter(id -> !joins.containsKey(id) && !streets.contains(id)).toList();
        }

        /** 房屋先输出。只有拼装页成功写入汇总，才从剩余队列移除对应街道。 */
        List<Identifier> queue() {
            var streets = pairedStreets();
            var result = new ArrayList<>(templates);
            result.sort(java.util.Comparator.comparing(streets::contains));
            return result;
        }

        void afterWrite(List<Identifier> queue, StructureData data) {
            var join = joins.get(data.id);
            if (join != null && data.templateSource != null && data.templateSource.has("street")
                    && join.street().toString().equals(data.templateSource.get("street").getAsString())) {
                queue.remove(join.street());
            }
        }
    }

    static Plan expand(MinecraftServer server, List<InjectedParts.Injection> injected) {
        if (injected.isEmpty()) return Plan.EMPTY;
        var registry = server.registryAccess().lookupOrThrow(Registries.TEMPLATE_POOL);
        var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        return expand(injected, server.getStructureManager()::get, id -> {
            var pool = registry.getValue(id);
            if (pool == null) return List.of();
            return InjectedParts.readLive(pool, ops).keySet().stream().sorted().toList();
        });
    }

    static Plan expand(List<InjectedParts.Injection> injected,
                       Function<Identifier, Optional<StructureTemplate>> load,
                       Function<Identifier, List<Identifier>> poolEntries) {
        var found = new LinkedHashSet<Identifier>();
        var streets = new HashSet<Identifier>();
        for (var entry : injected) {
            found.add(entry.template());
            var path = entry.pool().getPath();
            if (path.startsWith("village/") && path.endsWith("/streets")) streets.add(entry.template());
        }
        var roots = new HashSet<>(found);
        Map<Identifier, Join> joins = new HashMap<>();
        var ambiguous = new HashSet<Identifier>();
        Map<Identifier, Identifier> firstHouse = new HashMap<>();
        var branching = new HashSet<Identifier>();
        var pending = new ArrayDeque<>(found);
        Map<Identifier, List<Identifier>> pools = new HashMap<>();
        Map<Identifier, List<JigsawBlockInfo>> joints = new HashMap<>();
        while (!pending.isEmpty()) {
            var parent = pending.removeFirst();
            // 不能顺着原版街道、装饰等连接把整个村庄都作为追加件导出。
            String owner = parent.getNamespace();
            if ("minecraft".equals(owner)) continue;
            for (var source : joints.computeIfAbsent(parent, id -> connectors(load, id))) {
                var pool = source.pool().identifier();
                if (pool == null || !owner.equals(pool.getNamespace())) continue;
                for (var child : pools.computeIfAbsent(pool, poolEntries)) {
                    if (!owner.equals(child.getNamespace()) || roots.contains(child)) continue;
                    if (found.contains(child) && !streets.contains(parent)) continue;
                    var inputs = joints.computeIfAbsent(child, id -> connectors(load, id));
                    var matches = matches(parent, source, inputs);
                    if (matches.isEmpty()) continue;
                    if (streets.contains(parent)) {
                        var join = matches.getFirst();
                        if (matches.size() > 1) ambiguous.add(child);
                        var first = firstHouse.putIfAbsent(parent, child);
                        if (first != null && !first.equals(child)) branching.add(parent);
                        var previous = joins.putIfAbsent(child, join);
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

    private static List<JigsawBlockInfo> connectors(Function<Identifier, Optional<StructureTemplate>> load,
                                                     Identifier id) {
        try {
            var template = load.apply(id);
            if (template.isEmpty()) return List.of();
            return template.get().getJigsaws(BlockPos.ZERO, Rotation.NONE);
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("读取追加部件 {} 的拼图连接失败", id, failure);
            return List.of();
        }
    }

    private static List<Join> matches(Identifier parent, JigsawBlockInfo source, List<JigsawBlockInfo> inputs) {
        Identifier target = source.target();
        if (target == null || target.getPath().isEmpty() || JigsawBlockEntity.EMPTY_ID.equals(target)) {
            return List.of();
        }
        Join first = null;
        for (var input : inputs) {
            Identifier name = input.name();
            if (name == null || name.getPath().isEmpty() || JigsawBlockEntity.EMPTY_ID.equals(name)) continue;
            if (!target.equals(name)) continue;
            for (Rotation rotation : Rotation.values()) {
                var info = input.info();
                var rotated = input.withInfo(new StructureBlockInfo(info.pos().rotate(rotation),
                        info.state().rotate(rotation), info.nbt()));
                if (JigsawBlock.canAttach(source, rotated)) {
                    var door = source.info().pos().relative(JigsawBlock.getFrontFacing(source.info().state()));
                    var join = new Join(parent, door.subtract(info.pos().rotate(rotation)), rotation);
                    if (first != null && !first.equals(join)) return List.of(first, join);
                    first = join;
                }
            }
        }
        return first == null ? List.of() : List.of(first);
    }
}
