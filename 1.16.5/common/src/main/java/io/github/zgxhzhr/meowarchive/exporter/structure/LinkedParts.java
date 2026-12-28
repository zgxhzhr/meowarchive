package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.RegistryWriteOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 例如模组只往村庄注入街道，房屋由街道上的拼图方块连接。仅跟随运行时池，不枚举磁盘候选。 */
final class LinkedParts {
    private LinkedParts() {
    }

    /** 只把位移和旋转带到抓取阶段，不把整份模板留在导出队列中。 */
    static final class Join {
        private final ResourceLocation street;
        private final BlockPos offset;
        private final Rotation rotation;

        Join(ResourceLocation street, BlockPos offset, Rotation rotation) {
            this.street = street;
            this.offset = offset;
            this.rotation = rotation;
        }

        ResourceLocation street() {
            return street;
        }

        BlockPos offset() {
            return offset;
        }

        Rotation rotation() {
            return rotation;
        }

        StructureData assemble(ResourceLocation house, Function<ResourceLocation, StructureTemplate> load) {
            StructureTemplate roadTemplate = load.apply(street);
            if (roadTemplate == null) {
                throw new IllegalStateException("街道模板不存在：" + street);
            }
            StructureTemplate buildingTemplate = load.apply(house);
            if (buildingTemplate == null) {
                throw new IllegalStateException("房屋模板不存在：" + house);
            }
            TemplateSnapshot.Part road = TemplateSnapshot.read(street, roadTemplate, BlockPos.ZERO,
                    new StructurePlaceSettings(), true);
            TemplateSnapshot.Part building = TemplateSnapshot.read(house, buildingTemplate, offset,
                    new StructurePlaceSettings().setRotation(rotation), true);
            StructureData data = TemplateSnapshot.join(house, road, building);
            data.templateSource.addProperty("street", street.toString());
            return data;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Join)) {
                return false;
            }
            Join join = (Join) other;
            return street.equals(join.street) && offset.equals(join.offset) && rotation == join.rotation;
        }

        @Override
        public int hashCode() {
            int result = street.hashCode();
            result = 31 * result + offset.hashCode();
            result = 31 * result + rotation.hashCode();
            return result;
        }
    }

    static final class Plan {
        static final Plan EMPTY = new Plan(Collections.<ResourceLocation>emptyList(),
                Collections.<ResourceLocation, Join>emptyMap());

        private final List<ResourceLocation> templates;
        private final Map<ResourceLocation, Join> joins;

        Plan(List<ResourceLocation> templates, Map<ResourceLocation, Join> joins) {
            this.templates = templates;
            this.joins = joins;
        }

        List<ResourceLocation> templates() {
            return templates;
        }

        Map<ResourceLocation, Join> joins() {
            return joins;
        }

        private HashSet<ResourceLocation> pairedStreets() {
            HashSet<ResourceLocation> streets = new HashSet<ResourceLocation>();
            for (Join join : joins.values()) {
                streets.add(join.street());
            }
            return streets;
        }

        /** 裸模板回退也可能列出同一对模板，交给追加部件阶段统一处理。 */
        List<ResourceLocation> standalone(List<ResourceLocation> raw) {
            if (joins.isEmpty()) {
                return raw;
            }
            HashSet<ResourceLocation> streets = pairedStreets();
            List<ResourceLocation> out = new ArrayList<ResourceLocation>();
            for (ResourceLocation id : raw) {
                if (!joins.containsKey(id) && !streets.contains(id)) {
                    out.add(id);
                }
            }
            return out;
        }

        /** 房屋先输出。只有拼装页成功写入汇总，才从剩余队列移除对应街道。 */
        List<ResourceLocation> queue() {
            final HashSet<ResourceLocation> streets = pairedStreets();
            List<ResourceLocation> result = new ArrayList<ResourceLocation>(templates);
            result.sort(new Comparator<ResourceLocation>() {
                @Override
                public int compare(ResourceLocation a, ResourceLocation b) {
                    return Boolean.compare(streets.contains(a), streets.contains(b));
                }
            });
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
        if (injected.isEmpty()) {
            return Plan.EMPTY;
        }
        final Registry<StructureTemplatePool> registry =
                server.registryAccess().registryOrThrow(Registry.TEMPLATE_POOL_REGISTRY);
        final DynamicOps<JsonElement> ops = RegistryWriteOps.create(JsonOps.INSTANCE, server.registryAccess());
        return expand(injected, server.getStructureManager()::get, new Function<ResourceLocation, List<ResourceLocation>>() {
            @Override
            public List<ResourceLocation> apply(ResourceLocation id) {
                StructureTemplatePool pool = registry.get(id);
                if (pool == null) {
                    return Collections.<ResourceLocation>emptyList();
                }
                List<ResourceLocation> ids = new ArrayList<ResourceLocation>(
                        InjectedParts.readLive(pool, ops).keySet());
                Collections.sort(ids);
                return ids;
            }
        });
    }

    static Plan expand(List<InjectedParts.Injection> injected,
                       Function<ResourceLocation, StructureTemplate> load,
                       Function<ResourceLocation, List<ResourceLocation>> poolEntries) {
        LinkedHashSet<ResourceLocation> found = new LinkedHashSet<ResourceLocation>();
        HashSet<ResourceLocation> streets = new HashSet<ResourceLocation>();
        for (InjectedParts.Injection entry : injected) {
            found.add(entry.template());
            String path = entry.pool().getPath();
            if (path.startsWith("village/") && path.endsWith("/streets")) {
                streets.add(entry.template());
            }
        }
        HashSet<ResourceLocation> roots = new HashSet<ResourceLocation>(found);
        Map<ResourceLocation, Join> joins = new HashMap<ResourceLocation, Join>();
        HashSet<ResourceLocation> ambiguous = new HashSet<ResourceLocation>();
        Map<ResourceLocation, ResourceLocation> firstHouse = new HashMap<ResourceLocation, ResourceLocation>();
        HashSet<ResourceLocation> branching = new HashSet<ResourceLocation>();
        ArrayDeque<ResourceLocation> pending = new ArrayDeque<ResourceLocation>(found);
        Map<ResourceLocation, List<ResourceLocation>> pools = new HashMap<ResourceLocation, List<ResourceLocation>>();
        Map<ResourceLocation, List<StructureBlockInfo>> joints = new HashMap<ResourceLocation, List<StructureBlockInfo>>();
        while (!pending.isEmpty()) {
            final ResourceLocation parent = pending.removeFirst();
            // 不能顺着原版街道、装饰等连接把整个村庄都作为追加件导出。
            String owner = parent.getNamespace();
            if ("minecraft".equals(owner)) {
                continue;
            }
            for (StructureBlockInfo source : joints.computeIfAbsent(parent,
                    id -> connectors(load, id))) {
                String poolId = source.nbt.getString("pool");
                if (poolId.isEmpty()) {
                    continue;
                }
                ResourceLocation pool = ResourceLocation.tryParse(poolId);
                if (pool == null || !owner.equals(pool.getNamespace())) {
                    continue;
                }
                for (ResourceLocation child : pools.computeIfAbsent(pool, poolEntries)) {
                    if (!owner.equals(child.getNamespace()) || roots.contains(child)) {
                        continue;
                    }
                    if (found.contains(child) && !streets.contains(parent)) {
                        continue;
                    }
                    List<StructureBlockInfo> inputs = joints.computeIfAbsent(child,
                            id -> connectors(load, id));
                    List<Join> matches = matches(parent, source, inputs);
                    if (matches.isEmpty()) {
                        continue;
                    }
                    if (streets.contains(parent)) {
                        Join join = matches.get(0);
                        if (matches.size() > 1) {
                            ambiguous.add(child);
                        }
                        ResourceLocation first = firstHouse.putIfAbsent(parent, child);
                        if (first != null && !first.equals(child)) {
                            branching.add(parent);
                        }
                        Join previous = joins.putIfAbsent(child, join);
                        if (previous != null && !previous.equals(join)) {
                            ambiguous.add(child);
                        }
                    }
                    if (!found.add(child)) {
                        continue;
                    }
                    pending.addLast(child);
                    ExporterLog.LOG.info("追加部件拼图连接：{} → {} → {}", parent, pool, child);
                }
            }
        }
        // 同一条街道有多个候选房屋，或多条街道共用一个房屋时，保留独立预览。
        java.util.Iterator<Map.Entry<ResourceLocation, Join>> iterator = joins.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<ResourceLocation, Join> entry = iterator.next();
            if (ambiguous.contains(entry.getKey()) || branching.contains(entry.getValue().street())) {
                iterator.remove();
            }
        }
        return new Plan(new ArrayList<ResourceLocation>(found), new HashMap<ResourceLocation, Join>(joins));
    }

    private static List<StructureBlockInfo> connectors(Function<ResourceLocation, StructureTemplate> load,
                                                       ResourceLocation id) {
        try {
            StructureTemplate template = load.apply(id);
            if (template == null) {
                return Collections.emptyList();
            }
            List<StructureBlockInfo> out = new ArrayList<StructureBlockInfo>();
            for (StructureBlockInfo info : template.filterBlocks(BlockPos.ZERO,
                    new StructurePlaceSettings(), Blocks.JIGSAW)) {
                if (info.nbt != null) {
                    out.add(info);
                }
            }
            return out;
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("读取追加部件 {} 的拼图连接失败", id, failure);
            return Collections.emptyList();
        }
    }

    private static List<Join> matches(ResourceLocation parent, StructureBlockInfo source,
                                      List<StructureBlockInfo> inputs) {
        String target = source.nbt.getString("target");
        if (target.isEmpty()) {
            return Collections.emptyList();
        }
        Join first = null;
        for (StructureBlockInfo input : inputs) {
            if (!target.equals(input.nbt.getString("name"))) {
                continue;
            }
            for (Rotation rotation : Rotation.values()) {
                StructureBlockInfo rotated = new StructureBlockInfo(input.pos,
                        input.state.rotate(rotation), input.nbt);
                if (JigsawBlock.canAttach(source, rotated)) {
                    BlockPos door = source.pos.relative(JigsawBlock.getFrontFacing(source.state));
                    Join join = new Join(parent, door.subtract(input.pos.rotate(rotation)), rotation);
                    if (first != null && !first.equals(join)) {
                        return java.util.Arrays.asList(first, join);
                    }
                    first = join;
                }
            }
        }
        return first == null ? Collections.<Join>emptyList() : Collections.singletonList(first);
    }
}
