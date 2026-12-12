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

/**
 * 数据包物品导出。
 *
 * <p>纯数据包（如 Factory Mechanics）不注册任何物品，机器是"原版物品 + 一堆 NBT"。
 * 这类内容无法通过注册表扫描得到，只能从配方产出里提取：
 * 遍历配方 → 取每个配方的产出 ItemStack → 只保留带 NBT 的 → 按 {@code /give} 写法去重，
 * 就是这批"虚拟物品"。
 */
public final class DatapackItemExport {

    private DatapackItemExport() {
    }

    /** 1.14~1.16 的配方挂在客户端 Level 的 RecipeManager 上。 */
    private static RecipeManager recipeManager() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? null : mc.level.getRecipeManager();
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
     * 兜底来源：直接看资源管理器里 {@code data/<ns>/recipes/*.json} 的命名空间。
     * 即使配方还没同步到客户端（例如刚进世界），也能把数据包列出来。
     */
    private static java.util.Set<String> namespacesFromResources() {
        java.util.Set<String> out = new LinkedHashSet<>();
        try {
            Collection<ResourceLocation> found = Minecraft.getInstance().getResourceManager()
                    .listResources("recipes", name -> name.endsWith(".json"));
            for (ResourceLocation id : found) {
                String path = id.getPath();
                if (path.indexOf('/') > 0 && path.contains("/recipes/")) {
                    out.add(id.getNamespace());
                }
            }
        } catch (Throwable t) {
            // 资源管理器不可用就忽略
        }
        return out;
    }

    /**
     * 只遍历一次配方，同时得到命名空间列表与各命名空间的物品。
     * 界面与导出都走这里，避免按命名空间反复全量扫描（命名空间多时是平方级开销）。
     */
    public static Snapshot snapshot() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, Map<String, ItemStack>> byGive = new LinkedHashMap<>();
        RecipeManager manager = recipeManager();
        if (manager != null) {
            List<ResourceLocation> ids = new ArrayList<>();
            try {
                manager.getRecipeIds().forEach(ids::add);
            } catch (Throwable t) {
                ExporterLog.LOG.debug("读取配方 id 失败: {}", t.toString());
            }
            for (ResourceLocation id : ids) {
                String ns = id.getNamespace();
                Integer previous = counts.get(ns);
                counts.put(ns, previous == null ? 1 : previous + 1);
                Map<String, ItemStack> bucket = byGive.get(ns);
                if (bucket == null) {
                    bucket = new LinkedHashMap<>();
                    byGive.put(ns, bucket);
                }
                Recipe<?> recipe;
                try {
                    recipe = manager.byKey(id).orElse(null);
                } catch (Throwable t) {
                    continue;
                }
                if (recipe == null) {
                    continue;
                }
                ItemStack stack;
                try {
                    stack = recipe.getResultItem();
                } catch (Throwable t) {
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
                bucket.putIfAbsent(giveName(stack), stack);
            }
        }
        // 兜底：配方尚未同步到客户端时，至少把 data/<ns>/recipes 里的命名空间列出来
        for (String ns : namespacesFromResources()) {
            if (!counts.containsKey(ns)) {
                counts.put(ns, 0);
            }
        }
        List<String> ordered = new ArrayList<>(counts.keySet());
        // 按可导出物品数从多到少：只有配方、没有带 NBT 产出的命名空间会排在最后
        ordered.sort((a, b) -> {
            Map<String, ItemStack> bucketA = byGive.get(a);
            Map<String, ItemStack> bucketB = byGive.get(b);
            int sizeA = bucketA == null ? 0 : bucketA.size();
            int sizeB = bucketB == null ? 0 : bucketB.size();
            return Integer.compare(sizeB, sizeA);
        });
        Map<String, List<ItemStack>> items = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, ItemStack>> entry : byGive.entrySet()) {
            items.put(entry.getKey(), new ArrayList<>(entry.getValue().values()));
        }
        ExporterLog.LOG.info("DPEXPORT|namespaces={}|{}", ordered.size(), counts);
        return new Snapshot(ordered, counts, items);
    }

    public static List<String> namespaces() {
        return snapshot().namespaces;
    }

    /** {@code /give} 写法：注册名 + NBT（1.16.5 没有组件，数据包内容全在 tag 里）。 */
    private static String giveName(ItemStack stack) {
        StringBuilder sb = new StringBuilder();
        sb.append(Registry.ITEM.getKey(stack.getItem()).toString());
        CompoundTag tag = stack.getTag();
        if (tag != null && !tag.isEmpty()) {
            sb.append(tag.toString());
        }
        return sb.toString();
    }

    /** 收集该命名空间下所有带 NBT 的产出入 ItemStack（按 /give 写法去重）。 */
    public static List<ItemStack> collect(String namespace) {
        List<ItemStack> list = snapshot().items.get(namespace);
        return list == null ? java.util.Collections.<ItemStack>emptyList() : list;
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
            // 用序号做 path，保证输出文件名唯一；id 里不含数据包的 NBT 信息
            ResourceLocation id = new ResourceLocation(namespace, "dp" + (++i));
            Target target = Target.item(id, stack);
            // 名字取物品自身的显示名（数据包通常用 CustomModelData 之类的标签指定）
            String display = stack.getHoverName().getString();
            if (display != null && !display.trim().isEmpty()) {
                target.nameZh = display;
                target.nameEn = display;
            }
            targets.add(target);
        }
        return ExportService.get().startWithTargets(targets, namespace);
    }
}
