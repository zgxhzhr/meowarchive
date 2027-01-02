package io.github.zgxhzhr.meowarchive.exporter.structure;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.function.BiFunction;

/** 让放置回调能通过 StructureManager 查询所属建筑，避免实体初始化覆盖模板中的外观。 */
final class PreviewStructureIndex implements AutoCloseable {
    private final ArrayDeque<Runnable> undo = new ArrayDeque<>();

    void install(ServerLevel level, StructureStart start, BoundingBox window) {
        StructureCapture.requireWorkspace(level);
        install(level::getChunk, start, window);
    }

    void install(BiFunction<Integer, Integer, ChunkAccess> chunks, StructureStart start, BoundingBox window) {
        var pos = start.getChunkPos();
        var origin = chunks.apply(pos.x, pos.z);
        var starts = new HashMap<>(origin.getAllStarts());
        undo.push(() -> origin.setAllStarts(starts));
        origin.setStartForStructure(start.getStructure(), start);
        for (int x = window.minX() >> 4; x <= window.maxX() >> 4; x++) {
            for (int z = window.minZ() >> 4; z <= window.maxZ() >> 4; z++) {
                var chunk = chunks.apply(x, z);
                var previous = new HashMap<>(chunk.getAllReferences());
                var refs = new HashMap<>(previous);
                // 不修改原集合，关闭时连同原有引用一起恢复。
                var positions = new LongOpenHashSet(chunk.getReferencesForStructure(start.getStructure()));
                positions.add(pos.toLong());
                refs.put(start.getStructure(), positions);
                undo.push(() -> chunk.setAllReferences(previous));
                chunk.setAllReferences(refs);
            }
        }
    }

    @Override public void close() {
        while (!undo.isEmpty()) undo.pop().run();
    }
}
