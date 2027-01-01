package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.mixin.TemplateAccess;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.LegacySinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.ListPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureEntityInfo;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 将模板直接转换成模型构建器的输入。不访问区块，不触发方块更新或生成实体。 */
final class TemplateSnapshot {
    private TemplateSnapshot() {}

    // 只读引用游戏模板中的列表。写入快照时复制 NBT，不能修改模板管理器的缓存。
    record Part(BlockPos position, StructurePlaceSettings settings, BoundingBox bounds,
                List<StructureBlockInfo> blocks, List<StructureEntityInfo> entities, boolean ignoreAir) {}

    static Part read(StructureTemplate template, BlockPos position, StructurePlaceSettings settings, boolean ignoreAir) {
        if (!(template instanceof TemplateAccess access)) {
            throw new IllegalStateException("客户端未加载模板读取接口");
        }
        var size = template.getSize();
        checkSize(size.getX(), size.getY(), size.getZ());
        List<StructureTemplate.Palette> palettes;
        List<StructureEntityInfo> entities;
        try {
            palettes = access.meowarchive$palettes();
            entities = settings.isIgnoreEntities() ? List.of() : access.meowarchive$entities();
        } catch (LinkageError failure) {
            // 与未注入接口走同一条回退路径，避免中断后续模板的读取。
            throw new IllegalStateException("客户端模板读取接口不可用", failure);
        }
        var blocks = palettes.isEmpty() ? List.<StructureBlockInfo>of()
                : settings.getRandomPalette(palettes, position).blocks();
        return new Part(position, settings, template.getBoundingBox(settings, position), blocks, entities, ignoreAir);
    }

    /** 只有整体生成失败时才使用部件布局。未知的代码生成件不能冒充已经合成。 */
    static StructureData pieces(ResourceLocation id, List<StructurePiece> pieces, StructureTemplateManager manager,
                                HolderLookup<Block> lookup) {
        return pieces(id, pieces, manager, lookup, false);
    }

    static StructureData pieces(ResourceLocation id, List<StructurePiece> pieces, StructureTemplateManager manager,
                                HolderLookup<Block> lookup, boolean comparison) {
        List<Part> parts = new ArrayList<>();
        int missed = 0;
        for (var piece : pieces) {
            try {
                if (piece instanceof TemplateStructurePiece t) {
                    var settings = t.placeSettings().copy();
                    // copy() 仍共享随机源，核对布局不能推进游戏处理器的随机序列。
                    if (comparison) settings.setRandom(null);
                    boolean ignoreAir = settings.getProcessors().contains(BlockIgnoreProcessor.STRUCTURE_AND_AIR)
                            || settings.getProcessors().contains(BlockIgnoreProcessor.AIR);
                    parts.add(read(t.template(), t.templatePosition(), settings, ignoreAir));
                } else if (piece instanceof PoolElementStructurePiece pool) {
                    missed += collect(parts, manager, pool.getElement(), pool.getPosition(), pool.getRotation());
                } else {
                    missed++;
                }
            } catch (RuntimeException e) {
                missed++;
                ExporterLog.LOG.debug("结构 {} 的模板部件读取失败", id, e);
            }
        }
        if (parts.isEmpty()) return null;
        StructureData data = compose(id, parts, lookup, "pieces", false, comparison);
        data.templateSource.addProperty("unresolvedPieces", missed);
        return data;
    }

    static int collect(List<Part> out, StructureTemplateManager manager, StructurePoolElement element,
                       BlockPos pos, Rotation rotation) {
        if (element instanceof ListPoolElement) {
            Tag encoded = StructurePoolElement.CODEC.encodeStart(NbtOps.INSTANCE, element).result().orElse(null);
            if (!(encoded instanceof CompoundTag compound)
                    || !compound.contains("elements", Tag.TAG_LIST)) {
                return 1;
            }
            ListTag list = compound.getList("elements", Tag.TAG_COMPOUND);
            int missed = 0;
            for (int i = 0; i < list.size(); i++) {
                StructurePoolElement child = StructurePoolElement.CODEC
                        .parse(NbtOps.INSTANCE, list.getCompound(i)).result().orElse(null);
                missed += child == null ? 1 : collect(out, manager, child, pos, rotation);
            }
            return missed;
        }
        if (!(element instanceof SinglePoolElement single)) return 1;
        ResourceLocation location = templateLocation(single);
        if (location == null) return 1;
        var template = manager.get(location);
        if (template.isEmpty()) return 1;
        out.add(read(template.get(), pos, new StructurePlaceSettings().setRotation(rotation),
                single instanceof LegacySinglePoolElement));
        return 0;
    }

    /** 1.21.1 的单模板池元素没有公开模板位置访问器，从编解码结果中读取 location。 */
    static ResourceLocation templateLocation(SinglePoolElement element) {
        Tag tag = StructurePoolElement.CODEC.encodeStart(NbtOps.INSTANCE, element).result().orElse(null);
        if (!(tag instanceof CompoundTag compound) || !compound.contains("location", Tag.TAG_STRING)) {
            return null;
        }
        String value = compound.getString("location");
        return value.isEmpty() ? null : ResourceLocation.tryParse(value);
    }

    // 先用 long 计算跨度，乘第三维前先检查，防止越界的坐标导致数组大小回绕。
    private static void checkSize(long x, long y, long z) {
        long limit = StructureCapture.MAX_VOLUME;
        if (x < 1 || y < 1 || z < 1 || x > limit || y > limit || z > limit || x * y > limit / z) {
            throw new IllegalArgumentException("模板尺寸超出范围：" + x + "x" + y + "x" + z);
        }
    }

    static StructureData compose(ResourceLocation id, List<Part> parts, HolderLookup<Block> lookup, String source) {
        return compose(id, parts, lookup, source, false, false);
    }

    /** 道路模板经常把整栋房屋的空间都留成空气。允许包围盒重叠，但不能覆盖已有实体方块。 */
    static StructureData join(ResourceLocation id, Part street, Part house, HolderLookup<Block> lookup) {
        return compose(id, List.of(street, house), lookup, "linkedParts", true, false);
    }

    private static StructureData compose(ResourceLocation id, List<Part> parts, HolderLookup<Block> lookup,
                                         String source, boolean rejectOverlap, boolean comparison) {
        BoundingBox box = BoundingBox.encapsulatingBoxes(parts.stream().map(Part::bounds).toList()).orElseThrow();
        checkSize((long) box.maxX() - box.minX() + 1, (long) box.maxY() - box.minY() + 1,
                (long) box.maxZ() - box.minZ() + 1);
        if (comparison && (long) box.getXSpan() * box.getYSpan() * box.getZSpan() > StructureComparison.MAX_CELLS) {
            throw new IllegalArgumentException("比对模板超出预算");
        }
        StructureData data = new StructureData(id, box.getXSpan(), box.getYSpan(), box.getZSpan());
        if (comparison) data.tintOrigin = new BlockPos(box.minX(), box.minY(), box.minZ());
        data.templateSource = new JsonObject();
        data.templateSource.addProperty("mode", source);
        data.templateSource.addProperty("templates", parts.size());
        Map<BlockState, Integer> palette = new IdentityHashMap<>();
        for (Part part : parts) {
            BlockPos offset = part.position.subtract(new BlockPos(box.minX(), box.minY(), box.minZ()));
            StructurePlaceSettings settings = part.settings;
            Map<BlockState, Integer> transformed = new IdentityHashMap<>();
            for (StructureBlockInfo block : part.blocks) {
                BlockState state = block.state();
                CompoundTag nbt = block.nbt();
                if (state.is(Blocks.JIGSAW)) {
                    String replacement = nbt == null ? "minecraft:air" : nbt.getString("final_state");
                    if (replacement == null || replacement.isEmpty()) {
                        replacement = "minecraft:air";
                    }
                    try {
                        state = BlockStateParser.parseForBlock(lookup, replacement, true).blockState();
                    } catch (CommandSyntaxException invalid) {
                        ExporterLog.LOG.debug("结构 {} 无法解析拼图连接块 {}", id, replacement);
                        continue;
                    }
                    nbt = null;
                }
                if (state.is(Blocks.STRUCTURE_VOID) || state.is(Blocks.STRUCTURE_BLOCK)
                        || state.is(Blocks.JIGSAW) || state.is(Blocks.BARRIER) || state.is(Blocks.LIGHT)
                        || (part.ignoreAir && state.isAir())) continue;
                BlockPos rel = StructureTemplate.calculateRelativePosition(settings, block.pos());
                int x = rel.getX() + offset.getX(), y = rel.getY() + offset.getY(), z = rel.getZ() + offset.getZ();
                if (x < 0 || x >= data.sizeX || y < 0 || y >= data.sizeY || z < 0 || z >= data.sizeZ) continue;
                int cell = data.index(x, y, z);
                int previous = data.cell(cell);
                if (previous >= 0) {
                    if (rejectOverlap) throw new IllegalArgumentException("拼图部件方块重叠：" + id);
                    data.nonAirCount--;
                    if (!data.blockEntities.isEmpty()) data.blockEntities.remove(cell);
                }
                if (state.isAir()) {
                    data.setCell(cell, -1);
                    continue;
                }
                Integer index = transformed.get(state);
                if (index == null) {
                    BlockState oriented = state.mirror(settings.getMirror()).rotate(settings.getRotation());
                    index = palette.computeIfAbsent(oriented, key -> {
                        data.states.add(key);
                        return data.states.size() - 1;
                    });
                    transformed.put(state, index);
                }
                data.setCell(cell, index);
                data.nonAirCount++;
                if (!comparison && nbt != null) {
                    CompoundTag copy = nbt.copy();
                    copy.putInt("x", x);
                    copy.putInt("y", y);
                    copy.putInt("z", z);
                    data.blockEntities.put(cell, copy);
                }
            }
            if (!comparison) {
                for (StructureEntityInfo entity : part.entities) addEntity(data, entity, settings, offset);
            }
        }
        if (data.nonAirCount == 0 && data.entities.isEmpty()) throw new IllegalStateException("模板没有可导出内容：" + id);
        return data;
    }

    private static void addEntity(StructureData data, StructureEntityInfo entity, StructurePlaceSettings settings, BlockPos offset) {
        if (entity.nbt == null) return;
        ResourceLocation type = entity.nbt.contains("id", Tag.TAG_STRING)
                ? ResourceLocation.tryParse(entity.nbt.getString("id")) : null;
        if (type == null || type.getPath().isEmpty()
                || type.equals(new ResourceLocation("player"))) return;
        Mirror mirror = settings.getMirror();
        Rotation rotation = settings.getRotation();
        Vec3 pos = StructureTemplate.transform(entity.pos, mirror, rotation, settings.getRotationPivot())
                .add(offset.getX(), offset.getY(), offset.getZ());
        CompoundTag tag = entity.nbt.copy();
        tag.remove("UUID");
        ListTag coords = new ListTag();
        coords.add(DoubleTag.valueOf(pos.x));
        coords.add(DoubleTag.valueOf(pos.y));
        coords.add(DoubleTag.valueOf(pos.z));
        tag.put("Pos", coords);
        if (tag.contains("block_pos")) {
            BlockPos anchor = StructureTemplate.calculateRelativePosition(settings, entity.blockPos).offset(offset);
            BlockPos.CODEC.encodeStart(NbtOps.INSTANCE, anchor).result()
                    .ifPresent(encoded -> tag.put("block_pos", encoded));
        }
        if (mirror != Mirror.NONE || rotation != Rotation.NONE) {
            ListTag angles = tag.getList("Rotation", Tag.TAG_FLOAT);
            float yaw = angles.size() > 0 ? angles.getFloat(0) : 0;
            float pitch = angles.size() > 1 ? angles.getFloat(1) : 0;
            yaw = switch (mirror) {
                case FRONT_BACK -> -yaw;
                case LEFT_RIGHT -> 180 - yaw;
                default -> yaw;
            };
            ListTag rotated = new ListTag();
            rotated.add(FloatTag.valueOf(yaw + rotation.rotate(0, 360)));
            rotated.add(FloatTag.valueOf(pitch));
            tag.put("Rotation", rotated);
            if (type.equals(new ResourceLocation("painting"))) {
                Direction facing = readDirection(tag, "facing", true);
                tag.putByte("facing", (byte) rotation.rotate(mirror.mirror(facing)).get2DDataValue());
            } else if (tag.contains("Facing") && type.getPath().endsWith("item_frame")) {
                Direction facing = readDirection(tag, "Facing", false);
                tag.putByte("Facing", (byte) rotation.rotate(mirror.mirror(facing)).get3DDataValue());
            }
        }
        data.entities.add(new StructureData.EntitySnap(type, pos.x, pos.y, pos.z, tag.toString()));
    }

    private static Direction readDirection(CompoundTag tag, String key, boolean horizontal) {
        Tag raw = tag.get(key);
        if (raw instanceof net.minecraft.nbt.NumericTag) {
            int value = tag.getByte(key) & 0xff;
            return horizontal ? Direction.from2DDataValue(value) : Direction.from3DDataValue(value);
        }
        if (raw != null) {
            var parsed = Direction.CODEC.parse(NbtOps.INSTANCE, raw).result();
            if (parsed.isPresent()) return parsed.get();
        }
        return horizontal ? Direction.SOUTH : Direction.DOWN;
    }
}
