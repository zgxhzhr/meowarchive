package io.github.zgxhzhr.meowarchive.exporter.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 数据包物品导出的兼容实现（1.12.2）。
 *
 * <p>1.12.2 没有 1.13+ 的数据包（recipe / loot_table / function）机制，也没有
 * DataComponent；物品都是注册表里的真实物品 + NBT，因此这里不再生成「虚拟物品」。
 * 保留与新版一致的接口（快照缓存 8 秒、排队 / 取消 / 状态查询）供来源目录与导出界面调用，
 * 快照恒为空。
 */
public final class DatapackItemExport {

    /** 数据包物品快照：命名空间列表与各命名空间可导出物品数。 */
    public static final class Snapshot {
        public final Set<String> namespaces = Collections.emptySet();
        private final Map<String, Integer> counts = new LinkedHashMap<String, Integer>();

        public int count(String namespace) {
            Integer value = counts.get(namespace);
            return value == null ? 0 : value.intValue();
        }

        public List<net.minecraft.item.ItemStack> items(String namespace) {
            return new ArrayList<net.minecraft.item.ItemStack>();
        }
    }

    private static final Deque<String> PENDING = new ArrayDeque<String>();
    private static String queueError = "";
    private static Snapshot cachedSnapshot;
    private static long cachedSnapshotAt;

    private DatapackItemExport() {
    }

    /** 界面反复打开时复用快照（8 秒缓存），旧版没有数据包内容，返回空快照。 */
    public static synchronized Snapshot snapshot() {
        long now = System.currentTimeMillis();
        if (cachedSnapshot != null && now - cachedSnapshotAt < 8_000L) {
            return cachedSnapshot;
        }
        Snapshot built = new Snapshot();
        cachedSnapshot = built;
        cachedSnapshotAt = now;
        return built;
    }

    public static Set<String> namespaces() {
        return snapshot().namespaces;
    }

    public static List<net.minecraft.item.ItemStack> items(String namespace) {
        return snapshot().items(namespace);
    }

    /** 排队等待 ExportService 空闲后依次导出这些命名空间的数据包物品。 */
    public static synchronized void queue(Collection<String> namespaces) {
        PENDING.clear();
        queueError = "";
        if (namespaces != null) {
            PENDING.addAll(namespaces);
        }
    }

    public static synchronized void clearQueue() {
        PENDING.clear();
    }

    public static synchronized boolean hasPending() {
        return !PENDING.isEmpty();
    }

    public static synchronized String queueError() {
        return queueError;
    }

    /** 由 ExportService.tick 每帧驱动：当前没有任务在跑就启动队列里的下一个。 */
    public static synchronized void tickPending() {
        if (PENDING.isEmpty() || ExportService.get().isRunning()) {
            return;
        }
        String ns = PENDING.poll();
        if (ns == null) {
            return;
        }
        String err = start(ns);
        if (err != null) {
            queueError = err;
            PENDING.clear();
        }
    }

    /** 旧版没有数据包虚拟物品，直接返回不可用说明。 */
    public static String start(String namespace) {
        return "当前版本不支持数据包物品导出";
    }
}
