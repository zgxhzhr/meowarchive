package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 数据包物品导出。
 *
 * <p>纯数据包（如 Factory Mechanics）不注册任何物品，机器是"原版物品 + 自定义 NBT"。
 * 这类内容无法通过注册表扫描得到，只能从配方产出里提取：
 * 遍历指定命名空间的配方 → 取每个配方的结果 ItemStack → 只保留带 NBT 的，
 * 再按「物品 id + NBT」去重，就是这批"虚拟物品"。
 */
public final class DatapackItemExport {

    private DatapackItemExport() {
    }

    /** 配方列表挂在服务端 RecipeManager 上（单机即 IntegratedServer）。 */
    private static RecipeManager recipeManager() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? null : server.getRecipeManager();
    }

    private static Collection<Recipe<?>> allRecipes() {
        RecipeManager rm = recipeManager();
        return rm == null ? List.of() : rm.getRecipes();
    }

    /**
     * 兜底来源：直接看资源管理器里 {@code data/<ns>/recipes/*.json} 的命名空间。
     * 即使配方还没同步到客户端（例如刚进世界），也能把数据包列出来。
     */
    private static Set<String> namespacesFromResources() {
        Set<String> out = new LinkedHashSet<>();
        try {
            for (ResourceLocation id : resourceIds("data")) {
                String path = id.getPath();
                int slash = path.indexOf('/');
                // 1.19 及更早用 recipes/，1.21 起改成 recipe/，两种都认
                if (slash > 0 && (path.contains("/recipes/") || path.contains("/recipe/"))) {
                    out.add(path.substring(0, slash));
                }
            }
        } catch (Throwable t) {
            // 资源管理器不可用就忽略
        }
        return out;
    }

    /**
     * 列出 {@code data/} 下的全部资源 id。
     *
     * <p>1.18 及更早的 ResourceManager 只有 {@code getResources(String)}，
     * 1.19 起换成 {@code listResources(String, Predicate)}，这里两种都试，
     * 拿不到就返回空表（只影响"配方未同步"时的兜底列表）。
     */
    @SuppressWarnings("unchecked")
    private static Collection<ResourceLocation> resourceIds(String root) {
        Object rm = Minecraft.getInstance().getResourceManager();
        try {
            java.lang.reflect.Method method = rm.getClass().getMethod("getResources", String.class);
            Object value = method.invoke(rm, root);
            if (value instanceof Collection<?> found) {
                List<ResourceLocation> ids = new ArrayList<>();
                for (Object element : found) {
                    if (element instanceof ResourceLocation id) {
                        ids.add(id);
                    }
                }
                return ids;
            }
        } catch (Throwable ignored) {
            // 换下一个候选接口
        }
        try {
            java.lang.reflect.Method method = rm.getClass().getMethod("listResources",
                    String.class, java.util.function.Predicate.class);
            Object value = method.invoke(rm, root,
                    (java.util.function.Predicate<ResourceLocation>) id -> id.getPath().endsWith(".json"));
            if (value instanceof Map<?, ?> found) {
                List<ResourceLocation> ids = new ArrayList<>();
                for (Object key : found.keySet()) {
                    if (key instanceof ResourceLocation id) {
                        ids.add(id);
                    }
                }
                return ids;
            }
        } catch (Throwable ignored) {
            // 两个接口都不可用就放弃兜底
        }
        return List.of();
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
        for (Recipe<?> recipe : allRecipes()) {
            ResourceLocation id;
            try {
                id = recipe.getId();
            } catch (Throwable t) {
                continue;
            }
            if (id == null) {
                continue;
            }
            String ns = id.getNamespace();
            counts.merge(ns, 1, Integer::sum);
            ItemStack stack;
            try {
                stack = recipe.getResultItem();
            } catch (Throwable t) {
                // 个别模组配方的结果依赖完整注册表访问，取不到就跳过
                continue;
            }
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            CompoundTag tag = stack.getTag();
            // 只要带 NBT 的：纯原版物品不属于这个数据包
            if (tag == null || tag.isEmpty()) {
                continue;
            }
            ResourceLocation itemId = Registry.ITEM.getKey(stack.getItem());
            if (itemId == null) {
                continue;
            }
            // 按 /give 写法去重：物品 id + NBT（SNBT）
            String give = itemId + tag.toString();
            byGive.computeIfAbsent(ns, k -> new LinkedHashMap<>()).putIfAbsent(give, stack);
        }
        // 兜底：配方尚未同步到客户端时，至少把 data/<ns>/recipes 里的命名空间列出来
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

    /** 收集该命名空间下所有带 NBT 的产出入 ItemStack（按 /give 写法去重）。 */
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
            return "该命名空间没有可导出的物品（配方产出里没有带 NBT 的东西）";
        }
        List<Target> targets = new ArrayList<>(stacks.size());
        int i = 0;
        for (ItemStack stack : stacks) {
            // 用序号做 path，保证输出文件名唯一；去重键仍然是完整的物品 id + NBT
            ResourceLocation id = new ResourceLocation(namespace, "dp" + (++i));
            Target target = Target.item(id, stack);
            // 名字取物品自身的显示名（数据包通常用 item_name 之类的 NBT 指定）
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
