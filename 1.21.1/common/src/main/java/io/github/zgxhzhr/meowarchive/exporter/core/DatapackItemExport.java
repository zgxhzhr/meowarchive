package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.client.Minecraft;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据包物品导出。
 *
 * <p>纯数据包（如 Factory Mechanics）不注册任何物品，机器是"原版物品 + item_model 组件"。
 * 这类内容无法通过注册表扫描得到，只能从配方产出里提取：
 * 遍历配方 → 取每个配方的产出 {@link net.minecraft.world.item.crafting.Recipe#getResultItem(HolderLookup.Provider)}
 * → 再按 {@code /give} 写法去重，就是这批"虚拟物品"。
 *
 * <p>1.21.1 还没有 RecipeDisplay/SlotDisplay，所以产出走 {@code getResultItem}；
 * 「带组件才有意义」用 {@code /give} 写法里是否出现 {@code [} 判断。
 */
public final class DatapackItemExport {

    private DatapackItemExport() {
    }

    /** 配方列表挂在服务端 RecipeManager 上（单机即 IntegratedServer）。 */
    private static RecipeManager recipeManager() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? null : server.getRecipeManager();
    }

    private static HolderLookup.Provider registries() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? null : server.registryAccess();
    }

    private static Collection<RecipeHolder<?>> allRecipes() {
        RecipeManager rm = recipeManager();
        return rm == null ? List.of() : rm.getRecipes();
    }

    /**
     * 兜底来源：直接看资源管理器里 {@code data/<ns>/recipe/*.json} 的命名空间。
     * 即使配方还没同步到客户端（例如刚进世界），也能把数据包列出来。
     */
    private static java.util.Set<String> namespacesFromResources() {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        try {
            var rm = Minecraft.getInstance().getResourceManager();
            var map = rm.listResources("data", id -> id.getPath().endsWith(".json"));
            for (var id : map.keySet()) {
                String path = id.getPath();
                int slash = path.indexOf('/');
                if (slash > 0 && path.contains("/recipe/")) {
                    out.add(path.substring(0, slash));
                }
            }
        } catch (Throwable t) {
            // 资源管理器不可用就忽略
        }
        return out;
    }

    /** 一次遍历配方得到的完整结果：命名空间（按配方数降序）+ 每个命名空间的可导出物品。 */
    public static final class Snapshot {
        public final List<String> namespaces;
        public final Map<String, Integer> recipeCounts;
        public final Map<String, List<ItemStack>> items;

        Snapshot(List<String> namespaces, Map<String, Integer> recipeCounts,
                 Map<String, List<ItemStack>> items) {
            this.namespaces = namespaces;
            this.recipeCounts = recipeCounts;
            this.items = items;
        }

        /** 该命名空间可导出的物品数。 */
        public int count(String namespace) {
            List<ItemStack> list = items.get(namespace);
            return list == null ? 0 : list.size();
        }
    }

    /**
     * 只遍历一次配方，同时得到命名空间列表与各命名空间的物品。
     * 界面与导出都走这里，避免按命名空间反复全量扫描（命名空间多时是平方级开销）。
     */
    public static Snapshot snapshot() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, Map<String, ItemStack>> byGive = new LinkedHashMap<>();
        HolderLookup.Provider registries = registries();
        for (RecipeHolder<?> holder : allRecipes()) {
            ResourceLocation recipeId = holder.id();
            if (recipeId == null) {
                continue;
            }
            String ns = recipeId.getNamespace();
            counts.merge(ns, 1, Integer::sum);
            Map<String, ItemStack> bucket = byGive.computeIfAbsent(ns, k -> new LinkedHashMap<>());
            ItemStack stack;
            try {
                stack = holder.value().getResultItem(registries);
            } catch (Throwable t) {
                // 个别配方的产出读取会抛异常（依赖世界数据），跳过该条
                continue;
            }
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            String give = PreviewWriter.giveName(stack);
            // 只要带组件的：纯原版物品不属于这个数据包
            if (give.indexOf('[') < 0) {
                continue;
            }
            bucket.putIfAbsent(give, stack);
        }
        // 兜底：配方尚未同步到客户端时，至少把 data/<ns>/recipe 里的命名空间列出来
        for (String ns : namespacesFromResources()) {
            counts.putIfAbsent(ns, 0);
        }
        List<String> ordered = new ArrayList<>(counts.keySet());
        ordered.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a)));
        Map<String, List<ItemStack>> items = new LinkedHashMap<>();
        byGive.forEach((ns, m) -> items.put(ns, new ArrayList<>(m.values())));
        ExporterLog.LOG.info("DPEXPORT|namespaces={}|{}", ordered.size(), counts);
        return new Snapshot(ordered, counts, items);
    }

    public static List<String> namespaces() {
        return snapshot().namespaces;
    }

    /** 收集该命名空间下所有带组件的产出入 ItemStack（按 /give 写法去重）。 */
    public static List<ItemStack> collect(String namespace) {
        List<ItemStack> list = snapshot().items.get(namespace);
        return list == null ? List.of() : list;
    }

    /**
     * 开始导出该命名空间的数据包物品。
     *
     * @return null 表示已开始；否则是错误说明
     */
    public static String start(String namespace) {
        if (recipeManager() == null) {
            return "只能在单人游戏中导出数据包内容";
        }
        List<ItemStack> stacks = collect(namespace);
        if (stacks.isEmpty()) {
            return "该命名空间没有可导出的物品（配方产出里没有带组件的东西）";
        }
        List<Target> targets = new ArrayList<>(stacks.size());
        int i = 0;
        for (ItemStack stack : stacks) {
            // 用序号做 path，保证输出文件名唯一；registerName 仍然写完整 /give 写法
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath(namespace, "dp" + (++i));
            Target target = Target.item(id, stack);
            // 名字取物品自身的显示名（数据包通常用 item_name 组件指定）
            String display = stack.getHoverName().getString();
            if (display != null && !display.isBlank()) {
                target.nameZh = display;
                target.nameEn = display;
            }
            targets.add(target);
        }
        return ExportService.get().startWithTargets(targets, namespace);
    }
}
