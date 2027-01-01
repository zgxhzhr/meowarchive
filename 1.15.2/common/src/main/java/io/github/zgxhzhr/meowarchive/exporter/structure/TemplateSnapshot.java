package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.mixin.TemplateAccess;
import io.github.zgxhzhr.meowarchive.exporter.mixin.TemplatePieceAccess;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.structures.ListPoolElement;
import net.minecraft.world.level.levelgen.feature.structures.SinglePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureEntityInfo;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 将模板直接转换成模型构建器的输入。不访问区块，不触发方块更新或生成实体。 */
final class TemplateSnapshot {
    private TemplateSnapshot() {
    }

    // 只读引用游戏模板中的列表。写入快照时复制 NBT，不能修改模板管理器的缓存。
    static final class Part {
        final BlockPos position;
        final StructurePlaceSettings settings;
        final BoundingBox bounds;
        final List<StructureBlockInfo> blocks;
        final List<StructureEntityInfo> entities;
        final boolean ignoreAir;

        Part(BlockPos position, StructurePlaceSettings settings, BoundingBox bounds,
             List<StructureBlockInfo> blocks, List<StructureEntityInfo> entities, boolean ignoreAir) {
            this.position = position;
            this.settings = settings;
            this.bounds = bounds;
            this.blocks = blocks;
            this.entities = entities;
            this.ignoreAir = ignoreAir;
        }
    }

    private static final Map<String, Field> FIELD_CACHE = new HashMap<>();

    static Part read(ResourceLocation id, StructureTemplate template, BlockPos position,
                     StructurePlaceSettings settings, boolean ignoreAir) {
        BlockPos size = template.getSize();
        checkSize(size.getX(), size.getY(), size.getZ());
        List<List<StructureBlockInfo>> palettes = palettes(template);
        List<StructureBlockInfo> blocks = palettes.isEmpty() ? Collections.<StructureBlockInfo>emptyList()
                : settings.getRandomPalette(palettes, position);
        return new Part(position, settings, template.getBoundingBox(settings, position), blocks,
                settings.isIgnoreEntities() ? Collections.<StructureEntityInfo>emptyList() : entities(template),
                ignoreAir);
    }

    @SuppressWarnings("unchecked")
    private static List<List<StructureBlockInfo>> palettes(StructureTemplate template) {
        if (template instanceof TemplateAccess) {
            return ((TemplateAccess) template).meowarchive$palettes();
        }
        Object value = readField(template, "palettes");
        if (!(value instanceof List)) {
            throw new IllegalStateException("客户端未加载模板读取接口");
        }
        return (List<List<StructureBlockInfo>>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<StructureEntityInfo> entities(StructureTemplate template) {
        if (template instanceof TemplateAccess) {
            return ((TemplateAccess) template).meowarchive$entities();
        }
        Object value = readField(template, "entityInfoList");
        if (!(value instanceof List)) {
            throw new IllegalStateException("客户端未加载模板读取接口");
        }
        return (List<StructureEntityInfo>) value;
    }

    private static Object readField(Object target, String name) {
        try {
            Field field = FIELD_CACHE.get(name);
            if (field == null) {
                field = target.getClass().getDeclaredField(name);
                field.setAccessible(true);
                FIELD_CACHE.put(name, field);
            }
            return field.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static StructureTemplate pieceTemplate(StructurePiece piece) {
        if (piece instanceof TemplatePieceAccess) {
            return ((TemplatePieceAccess) piece).meowarchive$template();
        }
        return (StructureTemplate) readField(piece, "template");
    }

    private static BlockPos piecePosition(StructurePiece piece) {
        if (piece instanceof TemplatePieceAccess) {
            return ((TemplatePieceAccess) piece).meowarchive$templatePosition();
        }
        return (BlockPos) readField(piece, "templatePosition");
    }

    private static StructurePlaceSettings pieceSettings(StructurePiece piece) {
        if (piece instanceof TemplatePieceAccess) {
            return ((TemplatePieceAccess) piece).meowarchive$placeSettings();
        }
        return (StructurePlaceSettings) readField(piece, "placeSettings");
    }

    /** 只有整体生成失败时才使用部件布局。未知的代码生成件不能冒充已经合成。 */
    static StructureData pieces(ResourceLocation id, List<? extends StructurePiece> pieces,
                                StructureManager manager) {
        return pieces(id, pieces, manager, false);
    }

    static StructureData pieces(ResourceLocation id, List<? extends StructurePiece> pieces,
                                StructureManager manager, boolean comparison) {
        List<Part> parts = new ArrayList<>();
        int missed = 0;
        for (StructurePiece piece : pieces) {
            try {
                if (piece instanceof TemplateStructurePiece) {
                    StructurePlaceSettings settings = pieceSettings(piece);
                    StructureTemplate template = pieceTemplate(piece);
                    BlockPos position = piecePosition(piece);
                    if (settings == null || template == null || position == null) {
                        missed++;
                        continue;
                    }
                    settings = settings.copy();
                    // copy() 仍共享随机源，核对布局不能推进游戏处理器的随机序列。
                    if (comparison) {
                        settings.setRandom(null);
                    }
                    boolean ignoreAir = settings.getProcessors().contains(BlockIgnoreProcessor.STRUCTURE_AND_AIR)
                            || settings.getProcessors().contains(BlockIgnoreProcessor.AIR);
                    parts.add(read(id, template, position, settings, ignoreAir));
                } else if (piece instanceof PoolElementStructurePiece) {
                    PoolElementStructurePiece pool = (PoolElementStructurePiece) piece;
                    missed += collect(parts, id, manager, pool.getElement(), pool.getPosition(), pool.getRotation());
                } else {
                    missed++;
                }
            } catch (RuntimeException e) {
                missed++;
                ExporterLog.LOG.debug("结构 {} 的模板部件读取失败", id, e);
            }
        }
        if (parts.isEmpty()) {
            return null;
        }
        StructureData data = compose(id, parts, "pieces", comparison);
        data.templateSource.addProperty("unresolvedPieces", missed);
        return data;
    }

    /** 序列化往返后的部件是否仍带齐模板、位置与放置设置；缺失时不能用于布局比对。 */
    static boolean usable(StructurePiece piece) {
        if (piece instanceof TemplateStructurePiece) {
            return pieceTemplate(piece) != null && piecePosition(piece) != null && pieceSettings(piece) != null;
        }
        if (piece instanceof PoolElementStructurePiece) {
            PoolElementStructurePiece pool = (PoolElementStructurePiece) piece;
            return pool.getElement() != null && pool.getPosition() != null && pool.getRotation() != null;
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    static int collect(List<Part> out, ResourceLocation id, StructureManager manager,
                       StructurePoolElement element, BlockPos pos, Rotation rotation) {
        if (element instanceof ListPoolElement) {
            Object value = readField(element, "elements");
            if (!(value instanceof List)) {
                return 1;
            }
            int missed = 0;
            for (Object child : (List<Object>) value) {
                missed += child instanceof StructurePoolElement
                        ? collect(out, id, manager, (StructurePoolElement) child, pos, rotation) : 1;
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
        StructureTemplate template = manager.get(location);
        if (template == null) {
            return 1;
        }
        out.add(read(id, template, pos, new StructurePlaceSettings().setRotation(rotation), false));
        return 0;
    }

    static ResourceLocation templateLocation(SinglePoolElement element) {
        Object value = readField(element, "location");
        return value instanceof ResourceLocation ? (ResourceLocation) value : null;
    }

    // 先用 long 计算跨度，乘第三维前先检查，防止越界的坐标导致数组大小回绕。
    private static void checkSize(long x, long y, long z) {
        long limit = StructureCapture.MAX_VOLUME;
        if (x < 1 || y < 1 || z < 1 || x > limit || y > limit || z > limit || x * y > limit / z) {
            throw new IllegalArgumentException("模板尺寸超出范围：" + x + "x" + y + "x" + z);
        }
    }

    static StructureData compose(ResourceLocation id, List<Part> parts, String source) {
        return compose(id, parts, source, false);
    }

    static StructureData compose(ResourceLocation id, List<Part> parts, String source, boolean comparison) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (Part part : parts) {
            minX = Math.min(minX, part.bounds.x0);
            minY = Math.min(minY, part.bounds.y0);
            minZ = Math.min(minZ, part.bounds.z0);
            maxX = Math.max(maxX, part.bounds.x1);
            maxY = Math.max(maxY, part.bounds.y1);
            maxZ = Math.max(maxZ, part.bounds.z1);
        }
        long sx = (long) maxX - minX + 1;
        long sy = (long) maxY - minY + 1;
        long sz = (long) maxZ - minZ + 1;
        checkSize(sx, sy, sz);
        if (comparison && sx * sy * sz > StructureComparison.MAX_CELLS) {
            throw new IllegalArgumentException("比对模板超出预算");
        }
        StructureData data = new StructureData(id, (int) sx, (int) sy, (int) sz);
        if (comparison) {
            data.tintOrigin = new BlockPos(minX, minY, minZ);
        }
        data.templateSource = new JsonObject();
        data.templateSource.addProperty("mode", source);
        data.templateSource.addProperty("templates", parts.size());
        Map<BlockState, Integer> palette = new IdentityHashMap<>();
        for (Part part : parts) {
            BlockPos offset = part.position.subtract(new BlockPos(minX, minY, minZ));
            StructurePlaceSettings settings = part.settings;
            Map<BlockState, Integer> transformed = new IdentityHashMap<>();
            for (StructureBlockInfo block : part.blocks) {
                BlockState state = block.state;
                CompoundTag nbt = block.nbt;
                if (state.getBlock() == Blocks.JIGSAW) {
                    String replacement = nbt == null ? "minecraft:air" : nbt.getString("final_state");
                    if (replacement == null || replacement.isEmpty()) {
                        replacement = "minecraft:air";
                    }
                    try {
                        state = parseBlock(replacement);
                    } catch (CommandSyntaxException invalid) {
                        ExporterLog.LOG.debug("结构 {} 无法解析拼图连接块 {}", id, replacement);
                        continue;
                    } catch (RuntimeException invalid) {
                        ExporterLog.LOG.debug("结构 {} 无法解析拼图连接块 {}", id, replacement);
                        continue;
                    }
                    nbt = null;
                }
                Block currentBlock = state.getBlock();
                if (currentBlock == Blocks.STRUCTURE_VOID || currentBlock == Blocks.STRUCTURE_BLOCK
                        || currentBlock == Blocks.JIGSAW || currentBlock == Blocks.BARRIER
                        || (part.ignoreAir && state.isAir())) {
                    continue;
                }
                BlockPos rel = StructureTemplate.calculateRelativePosition(settings, block.pos);
                int x = rel.getX() + offset.getX();
                int y = rel.getY() + offset.getY();
                int z = rel.getZ() + offset.getZ();
                if (x < 0 || x >= data.sizeX || y < 0 || y >= data.sizeY || z < 0 || z >= data.sizeZ) {
                    continue;
                }
                int cell = data.index(x, y, z);
                int previous = data.cells[cell];
                if (previous >= 0) {
                    data.nonAirCount--;
                    if (!data.blockEntities.isEmpty()) {
                        data.blockEntities.remove(cell);
                    }
                }
                if (state.isAir()) {
                    data.cells[cell] = -1;
                    continue;
                }
                Integer index = transformed.get(state);
                if (index == null) {
                    BlockState oriented = state.mirror(settings.getMirror()).rotate(settings.getRotation());
                    index = palette.get(oriented);
                    if (index == null) {
                        index = data.states.size();
                        data.states.add(oriented);
                        palette.put(oriented, index);
                    }
                    transformed.put(state, index);
                }
                data.setCell(cell, index);
                data.nonAirCount++;
                if (nbt != null && !comparison) {
                    CompoundTag copy = nbt.copy();
                    copy.putInt("x", x);
                    copy.putInt("y", y);
                    copy.putInt("z", z);
                    data.blockEntities.put(cell, copy);
                }
            }
            if (!comparison) {
                for (StructureEntityInfo entity : part.entities) {
                    addEntity(data, entity, settings, offset);
                }
            }
        }
        if (data.nonAirCount == 0 && data.entities.isEmpty()) {
            throw new IllegalStateException("模板没有可导出内容：" + id);
        }
        return data;
    }

    private static BlockState parseBlock(String source) throws CommandSyntaxException {
        BlockStateParser parser = new BlockStateParser(new StringReader(source), false);
        parser.parse(true);
        BlockState state = parser.getState();
        if (state == null) {
            throw new IllegalArgumentException("无法解析方块状态：" + source);
        }
        return state;
    }

    private static void addEntity(StructureData data, StructureEntityInfo entity, StructurePlaceSettings settings,
                                  BlockPos offset) {
        if (entity.nbt == null) {
            return;
        }
        ResourceLocation type = entity.nbt.contains("id", 8)
                ? ResourceLocation.tryParse(entity.nbt.getString("id")) : null;
        if (type == null || type.getPath().isEmpty()
                || type.equals(new ResourceLocation("minecraft", "player"))) {
            return;
        }
        Mirror mirror = settings.getMirror();
        Rotation rotation = settings.getRotation();
        Vec3 pos = transform(entity.pos, mirror, rotation, settings.getRotationPivot())
                .add(offset.getX(), offset.getY(), offset.getZ());
        CompoundTag tag = entity.nbt.copy();
        tag.remove("UUID");
        ListTag coords = new ListTag();
        coords.add(DoubleTag.valueOf(pos.x));
        coords.add(DoubleTag.valueOf(pos.y));
        coords.add(DoubleTag.valueOf(pos.z));
        tag.put("Pos", coords);
        if (mirror != Mirror.NONE || rotation != Rotation.NONE) {
            ListTag angles = tag.getList("Rotation", 5);
            float yaw = angles.size() > 0 ? angles.getFloat(0) : 0;
            float pitch = angles.size() > 1 ? angles.getFloat(1) : 0;
            switch (mirror) {
                case FRONT_BACK:
                    yaw = -yaw;
                    break;
                case LEFT_RIGHT:
                    yaw = 180 - yaw;
                    break;
                default:
                    break;
            }
            ListTag rotated = new ListTag();
            rotated.add(FloatTag.valueOf(yaw + rotation.rotate(0, 360)));
            rotated.add(FloatTag.valueOf(pitch));
            tag.put("Rotation", rotated);
            if (type.equals(new ResourceLocation("minecraft", "painting"))) {
                Direction facing = readDirection(tag, "facing", true);
                tag.putByte("facing", (byte) rotation.rotate(mirror.mirror(facing)).get2DDataValue());
            } else if (tag.contains("Facing") && type.getPath().endsWith("item_frame")) {
                Direction facing = readDirection(tag, "Facing", false);
                tag.putByte("Facing", (byte) rotation.rotate(mirror.mirror(facing)).get3DDataValue());
            }
        }
        data.entities.add(new StructureData.EntitySnap(type, pos.x, pos.y, pos.z, tag.toString()));
    }

    /** 1.15.2 的 StructureTemplate.transform(Vec3) 是私有方法，按其原版公式复现。 */
    private static Vec3 transform(Vec3 pos, Mirror mirror, Rotation rotation, BlockPos pivot) {
        double x = pos.x;
        double y = pos.y;
        double z = pos.z;
        int ox = pivot.getX();
        int oz = pivot.getZ();
        switch (mirror) {
            case LEFT_RIGHT:
                z = 1.0D - z;
                break;
            case FRONT_BACK:
                x = 1.0D - x;
                break;
            default:
                break;
        }
        switch (rotation) {
            case CLOCKWISE_90:
                return new Vec3(ox + oz + 1 - z, y, oz - ox + x);
            case CLOCKWISE_180:
                return new Vec3(ox + ox + 1 - x, y, oz + oz + 1 - z);
            case COUNTERCLOCKWISE_90:
                return new Vec3(ox - oz + z, y, ox + oz + 1 - x);
            default:
                return new Vec3(x, y, z);
        }
    }

    private static Direction readDirection(CompoundTag tag, String key, boolean horizontal) {
        Direction fallback = horizontal ? Direction.SOUTH : Direction.DOWN;
        if (!tag.contains(key)) {
            return fallback;
        }
        try {
            int value = tag.getByte(key) & 0xff;
            if (horizontal) {
                return Direction.from2DDataValue(value & 3);
            }
            return Direction.from3DDataValue(value % 6);
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }
}
