package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.JigsawBlockInfo;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** 仅在拿不到游戏生成的布局时使用。沿模板中的拼图连接块拼接，不能替代地形和自定义处理器。 */
final class TemplateAssembly {
    private static final int MAX_PARTS = 128;
    private static final int MAX_DEPTH = 20;
    private static final Identifier EMPTY = Identifier.withDefaultNamespace("empty");
    private final ResourceProvider resources;
    private final Function<Identifier, Optional<StructureTemplate>> load;
    private final StructureResources.TemplateReader reader;
    private final Map<Identifier, Map<Identifier, Boolean>> pools = new HashMap<>();
    private final List<TemplateSnapshot.Part> parts = new ArrayList<>();
    private boolean truncated;
    private int attempts = 4096;
    private int unresolved;

    private TemplateAssembly(ResourceProvider resources, Function<Identifier, Optional<StructureTemplate>> load,
                             StructureResources.TemplateReader reader) {
        this.resources = resources;
        this.load = load;
        this.reader = reader;
    }

    static StructureData preview(ResourceProvider resources, Function<Identifier, Optional<StructureTemplate>> load,
                                 Identifier id, TemplateSnapshot.Part root, JsonObject definition,
                                 HolderLookup<Block> lookup, String mode) {
        return preview(resources, load, id, root, definition, lookup, mode, TemplateSnapshot::read);
    }

    static StructureData preview(ResourceProvider resources, Function<Identifier, Optional<StructureTemplate>> load,
                                 Identifier id, TemplateSnapshot.Part root, JsonObject definition,
                                 HolderLookup<Block> lookup, String mode, StructureResources.TemplateReader reader) {
        var assembly = new TemplateAssembly(resources, load, reader);
        try {
            int depth = definition.has("size") ? definition.get("size").getAsInt() : 0;
            assembly.expand(root, Math.min(depth, MAX_DEPTH));
            var data = TemplateSnapshot.compose(id, assembly.parts, lookup, mode);
            data.templateSource.addProperty("unresolvedConnections", assembly.unresolved);
            if (assembly.truncated) data.templateSource.addProperty("truncated", true);
            return data;
        } catch (RuntimeException failure) {
            // 子件损坏或总体积超限时，仍允许单独导出起始模板。
            ExporterLog.LOG.debug("结构 {} 拼接失败，退回起始模板", id, failure);
            var data = TemplateSnapshot.compose(id, List.of(root), lookup, mode);
            data.templateSource.addProperty("assemblyFailed", true);
            return data;
        }
    }

    private void expand(TemplateSnapshot.Part root, int depth) {
        parts.add(root);
        int first = 0;
        for (int level = 0; level < depth && first < parts.size(); level++) {
            int end = parts.size();
            while (first < end) {
                if (!expandPart(parts.get(first++))) return;
            }
        }
    }

    private boolean expandPart(TemplateSnapshot.Part parent) {
        for (var block : parent.blocks()) {
            if (!block.state().is(Blocks.JIGSAW) || block.nbt() == null) continue;
            var pool = Identifier.tryParse(block.nbt().getStringOr("pool", ""));
            if (pool == null || pool.getPath().isEmpty() || EMPTY.equals(pool)) continue;
            if (parts.size() >= MAX_PARTS || --attempts < 0) {
                truncated = true;
                return false;
            }
            var pos = StructureTemplate.calculateRelativePosition(parent.settings(), block.pos()).offset(parent.position());
            var state = block.state().rotate(parent.settings().getRotation());
            var source = new StructureBlockInfo(pos, state, block.nbt());
            if (!attach(parent, source, pool)) unresolved++;
        }
        return true;
    }

    private boolean attach(TemplateSnapshot.Part parent, StructureBlockInfo source, Identifier pool) {
        var target = source.pos().relative(JigsawBlock.getFrontFacing(source.state()));
        var entries = pools.computeIfAbsent(pool, key ->
                StructureResources.poolEntries(resources, new JsonPrimitive(key.toString())));
        for (var entry : entries.entrySet()) {
            if (--attempts < 0) {
                truncated = true;
                return false;
            }
            try {
                var candidate = load.apply(entry.getKey());
                if (candidate.isPresent() && place(parent, source, target, candidate.get(), entry.getValue())) return true;
            } catch (RuntimeException failure) {
                ExporterLog.LOG.debug("跳过不可用的拼图模板 {}", entry.getKey(), failure);
            }
        }
        return false;
    }

    private boolean place(TemplateSnapshot.Part parent, StructureBlockInfo source, BlockPos target,
                          StructureTemplate template, boolean ignoreAir) {
        for (var rotation : Rotation.values()) {
            var settings = new StructurePlaceSettings().setRotation(rotation);
            for (var input : template.filterBlocks(BlockPos.ZERO, settings, Blocks.JIGSAW)) {
                if (input.nbt() == null
                        || !JigsawBlock.canAttach(JigsawBlockInfo.parse(source), JigsawBlockInfo.parse(input))) {
                    continue;
                }
                var offset = target.subtract(input.pos());
                var box = template.getBoundingBox(settings, offset);
                if (!fits(box, parent, target)) continue;
                parts.add(reader.read(template, offset, settings, ignoreAir));
                return true;
            }
        }
        return false;
    }

    private boolean fits(BoundingBox box, TemplateSnapshot.Part parent, BlockPos target) {
        // 前哨站等模板的连接点可能指向基板内部，允许完全包含的子件。
        for (var part : parts) {
            var other = part.bounds();
            if (!other.intersects(box)) continue;
            if (part == parent && other.isInside(target)
                    && other.isInside(box.minX(), box.minY(), box.minZ())
                    && other.isInside(box.maxX(), box.maxY(), box.maxZ())) continue;
            return false;
        }
        return true;
    }
}
