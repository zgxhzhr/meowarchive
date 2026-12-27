package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 仅在拿不到游戏生成的布局时使用。沿模板中的拼图连接块拼接，不能替代地形和自定义处理器。 */
final class TemplateAssembly {
    private static final int MAX_PARTS = 128;
    private static final int MAX_DEPTH = 20;
    private static final ResourceLocation EMPTY = new ResourceLocation("minecraft", "empty");
    private final ResourceLocation id;
    private final ResourceManager resources;
    private final Function<ResourceLocation, StructureTemplate> load;
    private final Function<ResourceLocation, StructureTemplatePool> registryPools;
    private final Map<ResourceLocation, Map<ResourceLocation, Boolean>> pools =
            new HashMap<ResourceLocation, Map<ResourceLocation, Boolean>>();
    private final List<TemplateSnapshot.Part> parts = new ArrayList<TemplateSnapshot.Part>();
    private boolean truncated;
    private int attempts = 4096;
    private int unresolved;

    private TemplateAssembly(ResourceLocation id, ResourceManager resources,
                             Function<ResourceLocation, StructureTemplate> load,
                             Function<ResourceLocation, StructureTemplatePool> registryPools) {
        this.id = id;
        this.resources = resources;
        this.load = load;
        this.registryPools = registryPools;
    }

    static StructureData preview(ResourceManager resources,
                                 Function<ResourceLocation, StructureTemplate> load,
                                 Function<ResourceLocation, StructureTemplatePool> registryPools,
                                 ResourceLocation id, TemplateSnapshot.Part root, JsonObject definition,
                                 int defaultDepth, String mode) {
        TemplateAssembly assembly = new TemplateAssembly(id, resources, load, registryPools);
        try {
            int depth = definition.has("size") ? definition.get("size").getAsInt() : defaultDepth;
            assembly.expand(root, Math.min(Math.max(depth, 0), MAX_DEPTH));
            StructureData data = TemplateSnapshot.compose(id, assembly.parts, mode);
            data.templateSource.addProperty("unresolvedConnections", assembly.unresolved);
            if (assembly.truncated) {
                data.templateSource.addProperty("truncated", true);
            }
            return data;
        } catch (RuntimeException failure) {
            // 子件损坏或总体积超限时，仍允许单独导出起始模板。
            ExporterLog.LOG.debug("结构 {} 拼接失败，退回起始模板", id, failure);
            StructureData data = TemplateSnapshot.compose(id,
                    java.util.Collections.singletonList(root), mode);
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
                if (!expandPart(parts.get(first++))) {
                    return;
                }
            }
        }
    }

    private boolean expandPart(TemplateSnapshot.Part parent) {
        for (StructureBlockInfo block : parent.blocks) {
            if (!block.state.is(Blocks.JIGSAW) || block.nbt == null) {
                continue;
            }
            ResourceLocation pool = ResourceLocation.tryParse(block.nbt.getString("pool"));
            if (pool == null || pool.getPath().isEmpty() || EMPTY.equals(pool)) {
                continue;
            }
            if (parts.size() >= MAX_PARTS || --attempts < 0) {
                truncated = true;
                return false;
            }
            BlockPos pos = StructureTemplate.calculateRelativePosition(parent.settings, block.pos)
                    .offset(parent.position);
            BlockState state = block.state.rotate(parent.settings.getRotation());
            StructureBlockInfo source = new StructureBlockInfo(pos, state, block.nbt);
            if (!attach(parent, source, pool)) {
                unresolved++;
            }
        }
        return true;
    }

    private boolean attach(TemplateSnapshot.Part parent, StructureBlockInfo source, ResourceLocation pool) {
        BlockPos target = source.pos.relative(JigsawBlock.getFrontFacing(source.state));
        Map<ResourceLocation, Boolean> entries = pools.get(pool);
        if (entries == null) {
            entries = StructureResources.poolEntries(resources, new JsonPrimitive(pool.toString()), registryPools);
            pools.put(pool, entries);
        }
        for (Map.Entry<ResourceLocation, Boolean> entry : entries.entrySet()) {
            if (--attempts < 0) {
                truncated = true;
                return false;
            }
            try {
                StructureTemplate candidate = load.apply(entry.getKey());
                if (candidate != null && place(parent, source, target, candidate, entry.getValue().booleanValue())) {
                    return true;
                }
            } catch (RuntimeException failure) {
                ExporterLog.LOG.debug("跳过不可用的拼图模板 {}", entry.getKey(), failure);
            }
        }
        return false;
    }

    private boolean place(TemplateSnapshot.Part parent, StructureBlockInfo source, BlockPos target,
                          StructureTemplate template, boolean ignoreAir) {
        for (Rotation rotation : Rotation.values()) {
            StructurePlaceSettings settings = new StructurePlaceSettings().setRotation(rotation);
            for (StructureBlockInfo input : template.filterBlocks(BlockPos.ZERO, settings, Blocks.JIGSAW)) {
                if (input.nbt == null || !JigsawBlock.canAttach(source, input)) {
                    continue;
                }
                BlockPos offset = target.subtract(input.pos);
                BoundingBox box = template.getBoundingBox(settings, offset);
                if (!fits(box, parent, target)) {
                    continue;
                }
                parts.add(TemplateSnapshot.read(id, template, offset, settings, ignoreAir));
                return true;
            }
        }
        return false;
    }

    private boolean fits(BoundingBox box, TemplateSnapshot.Part parent, BlockPos target) {
        // 前哨站等模板的连接点可能指向基板内部，允许完全包含的子件。
        for (TemplateSnapshot.Part part : parts) {
            BoundingBox other = part.bounds;
            if (!other.intersects(box)) {
                continue;
            }
            if (part == parent && other.isInside(target)
                    && other.isInside(new Vec3i(box.x0, box.y0, box.z0))
                    && other.isInside(new Vec3i(box.x1, box.y1, box.z1))) {
                continue;
            }
            return false;
        }
        return true;
    }
}
