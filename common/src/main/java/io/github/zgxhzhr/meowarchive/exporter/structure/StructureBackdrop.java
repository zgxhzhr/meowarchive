package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureFeatureManager;
import java.util.List;
import net.minecraft.world.level.block.state.BlockState;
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

    StructureBackdrop(RegistryAccess access, StructureGeneration context,
                      ServerLevel workspace, ServerLevel sourceLevel) {
        StructureFeatureManager manager = StructureTerrain.manager(context.start());
        generate = pos -> StructureTerrain.terrainChunk(access, context, pos, manager, workspace, sourceLevel);
    }

    private ProtoChunk chunk(int x, int z) {
        int cx = x >> 4, cz = z >> 4;
        if (last == null || last.getPos().x != cx || last.getPos().z != cz) {
            last = chunks.computeIfAbsent(new ChunkPos(cx, cz), generate);
            if (chunks.size() > MAX_CHUNKS) chunks.remove(chunks.keySet().iterator().next());
        }
        return last;
    }

    // 工作区的空气可能是未写入，也可能是结构主动挖空。标记独立于地形缓存，淘汰后仍然有效。
    void record(BlockPos pos, BlockState state) {
        long section = writtenKey(pos);
        int index = writtenIndex(pos);
        overwritten.computeIfAbsent(section, k -> new BitSet(4096)).set(index);
        if (state.isAir()) {
            cleared.computeIfAbsent(section, k -> new BitSet(4096)).set(index);
        } else {
            BitSet mask = cleared.get(section);
            if (mask != null) mask.clear(index);
        }
    }

    // 1.16.5 的 SectionPos 没有 BlockPos 重载，按区段键与段内索引手工计算。
    private static long writtenKey(BlockPos pos) {
        return SectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
    }

    private static int writtenIndex(BlockPos pos) {
        return (pos.getY() & 15) << 8 | (pos.getZ() & 15) << 4 | (pos.getX() & 15);
    }

    private boolean writtenAt(BlockPos pos) {
        BitSet mask = overwritten.get(writtenKey(pos));
        return mask != null && mask.get(writtenIndex(pos));
    }

    BlockState resolve(BlockPos pos, BlockState written) {
        if (!written.isAir() || writtenAt(pos)) return written;
        return chunk(pos.getX(), pos.getZ()).getBlockState(pos);
    }

    // 和密集地形路径一致，挖掉实心地形后只留下紧贴空腔的一层原岩。最后一次写入为准。
    void retainWalls(BoundingBox bounds, BiConsumer<BlockPos, BlockState> keep) {
        HashMap<Long, BitSet> seen = new HashMap<Long, BitSet>();
        List<Long> sortedKeys = cleared.keySet().stream().sorted().collect(java.util.stream.Collectors.toList());
        for (long key : sortedKeys) {
            SectionPos section = SectionPos.of(key);
            BitSet air = cleared.get(key);
            for (int i = air.nextSetBit(0); i >= 0; i = air.nextSetBit(i + 1)) {
                BlockPos pos = section.relativeToBlockPos((short) i);
                if (chunk(pos.getX(), pos.getZ()).getBlockState(pos).isAir()) continue;
                for (Direction side : SIDES) {
                    BlockPos edge = pos.relative(side);
                    if (!bounds.isInside(edge) || writtenAt(edge)) continue;
                    BitSet mask = seen.computeIfAbsent(writtenKey(edge), k -> new BitSet(4096));
                    int index = writtenIndex(edge);
                    if (mask.get(index)) continue;
                    mask.set(index);
                    BlockState state = chunk(edge.getX(), edge.getZ()).getBlockState(edge);
                    if (!state.isAir()) keep.accept(edge, state);
                }
            }
        }
    }

    int height(Heightmap.Types type, int x, int z, int writtenHeight) {
        ProtoChunk ground = chunk(x, z);
        int y = ground.getHeight(type, x & 15, z & 15);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        while (y >= writtenHeight && y >= 0) {
            cursor.set(x, y, z);
            if (!writtenAt(cursor)
                    && type.isOpaque().test(ground.getBlockState(cursor))) return y + 1;
            y--;
        }
        return Math.max(writtenHeight, 0);
    }
}
