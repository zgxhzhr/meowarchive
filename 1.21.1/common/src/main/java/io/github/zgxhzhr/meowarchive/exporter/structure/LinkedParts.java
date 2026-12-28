package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** 例如模组只往村庄注入街道，房屋由街道上的拼图方块连接。仅跟随运行时池，不枚举磁盘候选。 */
final class LinkedParts {
    private LinkedParts() {}

    static List<ResourceLocation> expand(MinecraftServer server, List<InjectedParts.Injection> injected) {
        if (injected.isEmpty()) return List.of();
        var registry = server.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL);
        var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        return expand(injected, server.getStructureManager()::get, id -> {
            var pool = registry.get(id);
            if (pool == null) return List.of();
            return InjectedParts.readLive(pool, ops).keySet().stream().sorted().toList();
        });
    }

    static List<ResourceLocation> expand(List<InjectedParts.Injection> injected,
                                         Function<ResourceLocation, Optional<StructureTemplate>> load,
                                         Function<ResourceLocation, List<ResourceLocation>> poolEntries) {
        var found = new LinkedHashSet<ResourceLocation>();
        for (var entry : injected) found.add(entry.template());
        var pending = new ArrayDeque<>(found);
        Map<ResourceLocation, List<ResourceLocation>> pools = new HashMap<>();
        Map<ResourceLocation, List<StructureBlockInfo>> joints = new HashMap<>();
        while (!pending.isEmpty()) {
            var parent = pending.removeFirst();
            // 不能顺着原版街道、装饰等连接把整个村庄都作为追加件导出。
            String owner = parent.getNamespace();
            if ("minecraft".equals(owner)) continue;
            for (var source : joints.computeIfAbsent(parent, id -> connectors(load, id))) {
                var pool = ResourceLocation.tryParse(source.nbt().getString("pool"));
                if (pool == null || !owner.equals(pool.getNamespace())) continue;
                for (var child : pools.computeIfAbsent(pool, poolEntries)) {
                    if (!owner.equals(child.getNamespace()) || found.contains(child)) continue;
                    var inputs = joints.computeIfAbsent(child, id -> connectors(load, id));
                    if (!canAttach(source, inputs)) continue;
                    found.add(child);
                    pending.addLast(child);
                    ExporterLog.LOG.info("追加部件拼图连接：{} → {} → {}", parent, pool, child);
                }
            }
        }
        return List.copyOf(found);
    }

    private static List<StructureBlockInfo> connectors(Function<ResourceLocation, Optional<StructureTemplate>> load,
                                                       ResourceLocation id) {
        try {
            var template = load.apply(id);
            if (template.isEmpty()) return List.of();
            return template.get().filterBlocks(BlockPos.ZERO, new StructurePlaceSettings(), Blocks.JIGSAW)
                    .stream().filter(info -> info.nbt() != null).toList();
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("读取追加部件 {} 的拼图连接失败", id, failure);
            return List.of();
        }
    }

    private static boolean canAttach(StructureBlockInfo source, List<StructureBlockInfo> inputs) {
        String target = source.nbt().getString("target");
        if (target.isEmpty()) return false;
        for (var input : inputs) {
            if (!target.equals(input.nbt().getString("name"))) continue;
            for (Rotation rotation : Rotation.values()) {
                var rotated = new StructureBlockInfo(input.pos(), input.state().rotate(rotation), input.nbt());
                if (JigsawBlock.canAttach(source, rotated)) return true;
            }
        }
        return false;
    }
}
