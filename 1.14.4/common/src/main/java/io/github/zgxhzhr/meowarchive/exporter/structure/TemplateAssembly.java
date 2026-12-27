package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.structures.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

/**
 * 仅在拿不到游戏生成的布局时使用：沿模板里的拼图连接块与内存模板池拼接预览。
 *
 * <p>1.14.4 的拼图连接信息：连接方向由 {@code JigsawBlock.FACING} 决定，目标池写在
 * 方块 NBT 的 {@code target_pool}，连接类型由原版 {@link JigsawBlock#canAttach} 比较
 * {@code attachement_type} 与朝向。这里不执行地形、处理器与模组放置回调，只把模板按
 * 位置和旋转拼起来，因此结果只代表预览，不保证与游戏内生成完全一致。
 *
 * <p>限制：最多 20 层、128 个部件、4096 次候选尝试；超出时如实标记
 * {@code truncated}，子件损坏或总体积超限时退回起始模板并标记 {@code assemblyFailed}。
 */
final class TemplateAssembly {
    private static final int MAX_PARTS = 128;
    private static final int MAX_DEPTH = 20;
    private static final int MAX_ATTEMPTS = 4096;
    private static final ResourceLocation EMPTY = new ResourceLocation("minecraft", "empty");

    private final Function<ResourceLocation, StructureTemplate> loader;
    private final ResourceLocation id;
    private final List<TemplateSnapshot.Part> parts = new ArrayList<>();
    private boolean truncated;
    private int attempts = MAX_ATTEMPTS;
    private int unresolved;

    private TemplateAssembly(ResourceLocation id, Function<ResourceLocation, StructureTemplate> loader) {
        this.id = id;
        this.loader = loader;
    }

    /**
     * 从起始模板出发沿拼图连接块展开，返回合成后的结构快照。
     *
     * @param mode 写入 {@code templateSource.mode}：未注册预览为 unregistered，起始池兜底为 startPool
     */
    static StructureData preview(Function<ResourceLocation, StructureTemplate> loader, ResourceLocation id,
                                 TemplateSnapshot.Part root, String mode, int depth) {
        TemplateAssembly assembly = new TemplateAssembly(id, loader);
        try {
            int levels = Math.max(0, Math.min(depth, MAX_DEPTH));
            assembly.expand(root, levels);
            StructureData data = TemplateSnapshot.compose(id, assembly.parts, mode);
            data.templateSource.addProperty("unresolvedConnections", assembly.unresolved);
            if (assembly.truncated) {
                data.templateSource.addProperty("truncated", true);
            }
            return data;
        } catch (RuntimeException failure) {
            // 子件损坏或总体积超限时，仍允许单独导出起始模板。
            ExporterLog.LOG.debug("结构 {} 拼接失败，退回起始模板：{}", id, failure.toString());
            StructureData data = TemplateSnapshot.compose(id, Collections.singletonList(root), mode);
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
            if (block.state.getBlock() != Blocks.JIGSAW_BLOCK || block.nbt == null) {
                continue;
            }
            ResourceLocation pool = ResourceLocation.tryParse(block.nbt.getString("target_pool"));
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
            Direction facing = state.getValue(JigsawBlock.FACING);
            BlockPos target = pos.relative(facing);
            StructureBlockInfo source = new StructureBlockInfo(pos, state, block.nbt);
            if (!attach(parent, source, target, pool)) {
                unresolved++;
            }
        }
        return true;
    }

    private boolean attach(TemplateSnapshot.Part parent, StructureBlockInfo source,
                           BlockPos target, ResourceLocation pool) {
        // 用已拼接部件数扰动种子，让同一连接池的多个插槽不会永远选中同一个候选。
        long seed = 0x9E3779B9L + parts.size() * 31L + attempts;
        for (StructurePoolElement element : StructureResources.elements(pool, seed)) {
            if (--attempts < 0) {
                truncated = true;
                return false;
            }
            try {
                if (place(parent, source, target, element)) {
                    return true;
                }
            } catch (RuntimeException failure) {
                ExporterLog.LOG.debug("跳过不可用的拼图模板池 {}：{}", pool, failure.toString());
            }
        }
        return false;
    }

    /** 对候选池元素尝试四个旋转，找到能对上连接块且不与已放部件重叠的摆法。 */
    private boolean place(TemplateSnapshot.Part parent, StructureBlockInfo source,
                          BlockPos target, StructurePoolElement element) {
        for (Rotation rotation : Rotation.values()) {
            List<TemplateSnapshot.Part> candidate = new ArrayList<>();
            StructureResources.collectParts(candidate, id, element, BlockPos.ZERO, rotation, loader);
            if (candidate.isEmpty()) {
                continue;
            }
            for (TemplateSnapshot.Part part : candidate) {
                for (StructureBlockInfo block : part.blocks) {
                    if (block.state.getBlock() != Blocks.JIGSAW_BLOCK || block.nbt == null) {
                        continue;
                    }
                    BlockPos rel = StructureTemplate.calculateRelativePosition(part.settings, block.pos)
                            .offset(part.position);
                    StructureBlockInfo input = new StructureBlockInfo(rel, block.state, block.nbt);
                    if (!JigsawBlock.canAttach(source, input)) {
                        continue;
                    }
                    BlockPos delta = target.subtract(rel);
                    List<TemplateSnapshot.Part> shifted = shift(candidate, delta);
                    if (!fits(shifted, parent, target)) {
                        continue;
                    }
                    parts.addAll(shifted);
                    return true;
                }
            }
        }
        return false;
    }

    private static List<TemplateSnapshot.Part> shift(List<TemplateSnapshot.Part> source, BlockPos delta) {
        List<TemplateSnapshot.Part> out = new ArrayList<>(source.size());
        for (TemplateSnapshot.Part part : source) {
            BoundingBox box = part.bounds;
            BoundingBox moved = new BoundingBox(box.x0 + delta.getX(), box.y0 + delta.getY(),
                    box.z0 + delta.getZ(), box.x1 + delta.getX(), box.y1 + delta.getY(),
                    box.z1 + delta.getZ());
            out.add(new TemplateSnapshot.Part(part.position.offset(delta), part.settings, moved,
                    part.blocks, part.entities, part.ignoreAir));
        }
        return out;
    }

    private boolean fits(List<TemplateSnapshot.Part> candidate, TemplateSnapshot.Part parent, BlockPos target) {
        BoundingBox box = union(candidate);
        // 前哨站等模板的连接点可能指向基板内部，允许完全包含在父件里的子件。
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

    private static BoundingBox union(List<TemplateSnapshot.Part> candidate) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (TemplateSnapshot.Part part : candidate) {
            BoundingBox box = part.bounds;
            minX = Math.min(minX, box.x0);
            minY = Math.min(minY, box.y0);
            minZ = Math.min(minZ, box.z0);
            maxX = Math.max(maxX, box.x1);
            maxY = Math.max(maxY, box.y1);
            maxZ = Math.max(maxZ, box.z1);
        }
        return new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ);
    }
}
