package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** 超出整片地形预算时，仅为生成器读取的列提供原维度背景。实际写入仍只在临时世界。 */
final class StructureBackdrop {
    private static final int MAX_CHUNKS = 32;
    private final LinkedHashMap<ChunkPos, ProtoChunk> chunks = new LinkedHashMap<>(32, .75f, true);
    private final HashMap<Long, BitSet> overwritten = new HashMap<>();
    private final HashMap<Long, BitSet> cleared = new HashMap<>();
    private static final Direction[] SIDES = Direction.values();
    private final Function<ChunkPos, ProtoChunk> generate;
    private ProtoChunk last;

    StructureBackdrop(RegistryAccess access, StructureGeneration context, LevelHeightAccessor height,
                      ServerLevel workspace, ServerLevel sourceLevel) {
        var factory = PalettedContainerFactory.create(access);
        var start = context.start();
        var manager = StructureTerrain.manager(access,
                StructureTerrain.useBurial(start.getStructure(), context.generator()) ? start : null);
        generate = pos -> StructureTerrain.terrainChunk(access, context, height, pos, factory, manager, workspace, sourceLevel);
    }

    private ProtoChunk chunk(int x, int z) {
        int cx = x >> 4, cz = z >> 4;
        if (last == null || last.getPos().x() != cx || last.getPos().z() != cz) {
            last = chunks.computeIfAbsent(new ChunkPos(cx, cz), generate);
            if (chunks.size() > MAX_CHUNKS) chunks.pollFirstEntry();
        }
        return last;
    }

    // 工作区的空气可能是未写入，也可能是结构主动挖空。标记独立于地形缓存，淘汰后仍然有效。
    void record(BlockPos pos, BlockState state) {
        long section = SectionPos.asLong(pos);
        int index = SectionPos.sectionRelativePos(pos);
        overwritten.computeIfAbsent(section, k -> new BitSet(4096)).set(index);
        if (state.isAir()) {
            cleared.computeIfAbsent(section, k -> new BitSet(4096)).set(index);
        } else {
            var mask = cleared.get(section);
            if (mask != null) mask.clear(index);
        }
    }

    private boolean writtenAt(BlockPos pos) {
        var mask = overwritten.get(SectionPos.asLong(pos));
        return mask != null && mask.get(SectionPos.sectionRelativePos(pos));
    }

    BlockState resolve(BlockPos pos, BlockState written) {
        if (!written.isAir() || writtenAt(pos)) return written;
        return chunk(pos.getX(), pos.getZ()).getBlockState(pos);
    }

    // 和密集地形路径一致，挖掉实心地形后只留下紧贴空腔的一层原岩。最后一次写入为准。
    void retainWalls(BoundingBox bounds, BiConsumer<BlockPos, BlockState> keep) {
        var seen = new HashMap<Long, BitSet>();
        for (long key : cleared.keySet().stream().sorted().toList()) {
            var section = SectionPos.of(key);
            var air = cleared.get(key);
            for (int i = air.nextSetBit(0); i >= 0; i = air.nextSetBit(i + 1)) {
                var pos = section.relativeToBlockPos((short) i);
                if (chunk(pos.getX(), pos.getZ()).getBlockState(pos).isAir()) continue;
                for (var side : SIDES) {
                    var edge = pos.relative(side);
                    if (!bounds.isInside(edge) || writtenAt(edge)) continue;
                    var mask = seen.computeIfAbsent(SectionPos.asLong(edge), k -> new BitSet(4096));
                    int index = SectionPos.sectionRelativePos(edge);
                    if (mask.get(index)) continue;
                    mask.set(index);
                    var state = chunk(edge.getX(), edge.getZ()).getBlockState(edge);
                    if (!state.isAir()) keep.accept(edge, state);
                }
            }
        }
    }

    int height(Heightmap.Types type, int x, int z, int writtenHeight) {
        var ground = chunk(x, z);
        int y = ground.getHeight(type, x & 15, z & 15);
        var cursor = new BlockPos.MutableBlockPos();
        while (y >= writtenHeight && y >= ground.getMinY()) {
            cursor.set(x, y, z);
            if (!writtenAt(cursor)
                    && type.isOpaque().test(ground.getBlockState(cursor))) return y + 1;
            y--;
        }
        return Math.max(writtenHeight, ground.getMinY());
    }
}
