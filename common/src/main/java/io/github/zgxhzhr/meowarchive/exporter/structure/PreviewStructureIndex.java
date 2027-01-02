package io.github.zgxhzhr.meowarchive.exporter.structure;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * 让放置回调能查询所属建筑，避免实体初始化覆盖模板中的外观。
 * 只登记临时导出工作区的当前放置过程，退出时按逆序恢复原有起点与引用。
 */
final class PreviewStructureIndex implements AutoCloseable {
    /** 底层区块存储的抽象，便于在没有真实世界的回归测试中验证跨区块恢复。 */
    interface Store<K, S, L> {
        Map<K, S> starts(int chunkX, int chunkZ);
        void setStarts(int chunkX, int chunkZ, Map<K, S> starts);
        void setStart(int chunkX, int chunkZ, K key, S start);
        Map<K, L> references(int chunkX, int chunkZ);
        void setReferences(int chunkX, int chunkZ, Map<K, L> refs);
        L referencesFor(int chunkX, int chunkZ, K key);
        L copy(L refs);
        L add(L refs, long position);
    }

    final ArrayDeque<Runnable> undo = new ArrayDeque<>();

    static <K, S, L> void register(ArrayDeque<Runnable> undo, K key, S start,
                                   int originX, int originZ, int minX, int maxX, int minZ, int maxZ,
                                   Store<K, S, L> store) {
        Map<K, S> starts = new HashMap<>(store.starts(originX, originZ));
        undo.push(() -> store.setStarts(originX, originZ, starts));
        store.setStart(originX, originZ, key, start);
        // 裁剪窗口和负坐标都按向下取整换算到区块坐标。
        long origin = ((long) originX & 0xffffffffL) | (((long) originZ & 0xffffffffL) << 32);
        for (int x = minX >> 4; x <= maxX >> 4; x++) {
            for (int z = minZ >> 4; z <= maxZ >> 4; z++) {
                final int cx = x, cz = z;
                Map<K, L> previous = new HashMap<>(store.references(cx, cz));
                Map<K, L> refs = new HashMap<>(previous);
                // 不修改原集合，关闭时连同原有引用一起恢复。
                L positions = store.add(store.copy(store.referencesFor(cx, cz, key)), origin);
                refs.put(key, positions);
                undo.push(() -> store.setReferences(cx, cz, previous));
                store.setReferences(cx, cz, refs);
            }
        }
    }

    @Override public void close() {
        while (!undo.isEmpty()) undo.pop().run();
    }

    void install(ServerLevel level, StructureStart start, BoundingBox window) {
        StructureCapture.requireWorkspace(level);
        install(level::getChunk, start, window);
    }

    void install(BiFunction<Integer, Integer, ChunkAccess> chunks, StructureStart start, BoundingBox window) {
        ConfiguredStructureFeature<?, ?> key = start.getFeature();
        Store<ConfiguredStructureFeature<?, ?>, StructureStart, LongSet> store = new Store<ConfiguredStructureFeature<?, ?>, StructureStart, LongSet>() {
            @Override public Map<ConfiguredStructureFeature<?, ?>, StructureStart> starts(int cx, int cz) {
                return chunks.apply(cx, cz).getAllStarts();
            }
            @Override public void setStarts(int cx, int cz, Map<ConfiguredStructureFeature<?, ?>, StructureStart> starts) {
                chunks.apply(cx, cz).setAllStarts(starts);
            }
            @Override public void setStart(int cx, int cz, ConfiguredStructureFeature<?, ?> key, StructureStart start) {
                chunks.apply(cx, cz).setStartForFeature(key, start);
            }
            @Override public Map<ConfiguredStructureFeature<?, ?>, LongSet> references(int cx, int cz) {
                return chunks.apply(cx, cz).getAllReferences();
            }
            @Override public void setReferences(int cx, int cz, Map<ConfiguredStructureFeature<?, ?>, LongSet> refs) {
                chunks.apply(cx, cz).setAllReferences(refs);
            }
            @Override public LongSet referencesFor(int cx, int cz, ConfiguredStructureFeature<?, ?> key) {
                return chunks.apply(cx, cz).getReferencesForFeature(key);
            }
            @Override public LongSet copy(LongSet refs) { return new LongOpenHashSet(refs); }
            @Override public LongSet add(LongSet refs, long position) { refs.add(position); return refs; }
        };
        var pos = start.getChunkPos();
        register(undo, key, start, pos.x, pos.z,
                window.minX(), window.maxX(), window.minZ(), window.maxZ(), store);
    }

}
