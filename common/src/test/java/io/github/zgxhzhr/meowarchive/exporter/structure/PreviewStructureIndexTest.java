package io.github.zgxhzhr.meowarchive.exporter.structure;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 验证临时结构登记覆盖跨区块负坐标，且正常/异常关闭与重复导出都不污染旧集合。 */
class PreviewStructureIndexTest {
    private static final class FakeStore implements PreviewStructureIndex.Store<String, String, Set<Long>> {
        final Map<String, Map<String, String>> starts = new HashMap<>();
        final Map<String, Map<String, Set<Long>>> references = new HashMap<>();

        static String pos(int x, int z) { return x + "," + z; }

        @Override public Map<String, String> starts(int cx, int cz) {
            return starts.computeIfAbsent(pos(cx, cz), k -> new HashMap<>());
        }
        @Override public void setStarts(int cx, int cz, Map<String, String> value) {
            starts.put(pos(cx, cz), new HashMap<>(value));
        }
        @Override public void setStart(int cx, int cz, String key, String start) {
            starts.get(pos(cx, cz)).put(key, start);
        }
        @Override public Map<String, Set<Long>> references(int cx, int cz) {
            return references.computeIfAbsent(pos(cx, cz), k -> new HashMap<>());
        }
        @Override public void setReferences(int cx, int cz, Map<String, Set<Long>> value) {
            references.put(pos(cx, cz), new HashMap<>(value));
        }
        @Override public Set<Long> referencesFor(int cx, int cz, String key) {
            return references(cx, cz).getOrDefault(key, new HashSet<>());
        }
        @Override public Set<Long> copy(Set<Long> refs) { return new HashSet<>(refs); }
        @Override public Set<Long> add(Set<Long> refs, long position) { refs.add(position); return refs; }
    }

    private static long chunkLong(int x, int z) {
        return ((long) x & 0xffffffffL) | (((long) z & 0xffffffffL) << 32);
    }

    @Test
    void reusesWindowChunksAndRestoresOldValues() {
        FakeStore store = new FakeStore();
        store.starts(-1, 0).put("other", "kept");
        Map<String, Set<Long>> neighborRefs = store.references(0, 0);
        neighborRefs.put("target", new HashSet<>(java.util.Collections.singleton(123L)));
        Set<Long> previous = neighborRefs.get("target");
        Map<String, Set<Long>> farRefs = store.references(5, 5);
        farRefs.put("target", new HashSet<>(java.util.Collections.singleton(999L)));
        Set<Long> farPrevious = farRefs.get("target");

        // 窗口跨 x=-2..0 与 z=-1..0 共六个区块，覆盖负坐标、边界与相邻区块。
        try (PreviewStructureIndex index = new PreviewStructureIndex()) {
            PreviewStructureIndex.register(index.undo, "target", "start", -1, 0,
                    -17, 0, -1, 15, store);
            assertEquals("start", store.starts(-1, 0).get("target"));
            assertEquals("kept", store.starts(-1, 0).get("other"));
            for (int cx = -2; cx <= 0; cx++) {
                for (int cz = -1; cz <= 0; cz++) {
                    assertTrue(store.references(cx, cz).get("target").contains(chunkLong(-1, 0)));
                }
            }
            assertEquals(1, previous.size());
            assertEquals(123L, previous.iterator().next());
            assertNotSame(previous, store.references(0, 0).get("target"));
            assertSame(farPrevious, store.references(5, 5).get("target"));
        }
        assertEquals("kept", store.starts(-1, 0).get("other"));
        assertFalse(store.starts(-1, 0).containsKey("target"));
        assertSame(previous, store.references(0, 0).get("target"));
        assertEquals(1, previous.size());
        assertFalse(store.references(-2, -1).containsKey("target"));
        assertSame(farPrevious, store.references(5, 5).get("target"));

        // 异常退出同样恢复，不残留索引。
        assertThrows(IllegalStateException.class, () -> {
            try (PreviewStructureIndex index = new PreviewStructureIndex()) {
                PreviewStructureIndex.register(index.undo, "target", "start", -1, 0,
                        -17, 0, -1, 15, store);
                throw new IllegalStateException("abort");
            }
        });
        assertFalse(store.starts(-1, 0).containsKey("target"));
        assertSame(previous, store.references(0, 0).get("target"));

        // 重复导出两次不累积引用。
        for (int round = 0; round < 2; round++) {
            try (PreviewStructureIndex index = new PreviewStructureIndex()) {
                PreviewStructureIndex.register(index.undo, "target", "start", -1, 0,
                        -17, 0, -1, 15, store);
                assertEquals(2, store.references(0, 0).get("target").size());
            }
            assertSame(previous, store.references(0, 0).get("target"));
            assertEquals(1, store.references(0, 0).get("target").size());
        }
    }

    @Test
    void originChunkCanLieOutsideClippedWindow() {
        FakeStore store = new FakeStore();
        try (PreviewStructureIndex index = new PreviewStructureIndex()) {
            PreviewStructureIndex.register(index.undo, "target", "start", -1, 0,
                    5, 20, 3, 15, store);
            assertEquals("start", store.starts(-1, 0).get("target"));
            assertTrue(store.references(0, 0).get("target").contains(chunkLong(-1, 0)));
            assertTrue(store.references(1, 0).get("target").contains(chunkLong(-1, 0)));
            assertFalse(store.references(2, 0).containsKey("target"));
        }
        assertFalse(store.starts(-1, 0).containsKey("target"));
        assertFalse(store.references(0, 0).containsKey("target"));
        assertFalse(store.references(1, 0).containsKey("target"));
    }
}
