package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.display.RecipeDisplay;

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
 * 遍历指定命名空间的配方 → 取每个 {@link RecipeDisplay#result()} → 解析成带组件的 ItemStack，
 * 再按 {@code /give} 写法去重，就是这批"虚拟物品"。
 */
public final class DatapackItemExport {

    private DatapackItemExport() {
    }

    /** 26.x 的配方列表挂在服务端 RecipeManager 上（单机即 IntegratedServer）。 */
    private static RecipeManager recipeManager() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? null : server.getRecipeManager();
    }

    private static Collection<RecipeHolder<?>> allRecipes() {
        RecipeManager rm = recipeManager();
        return rm == null ? List.of() : rm.getRecipes();
    }

    /** 候选命名空间：配方实际出现过的命名空间，按出现次数降序。 */
    public static List<String> namespaces() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (RecipeHolder<?> holder : allRecipes()) {
            counts.merge(holder.id().identifier().getNamespace(), 1, Integer::sum);
        }
        List<String> out = new ArrayList<>(counts.keySet());
        out.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a)));
        return out;
    }

    /** 收集该命名空间下所有带组件的产出入 ItemStack（按 /give 写法去重）。 */
    public static List<ItemStack> collect(String namespace) {
        Map<String, ItemStack> byGive = new LinkedHashMap<>();
        for (RecipeHolder<?> holder : allRecipes()) {
            if (!holder.id().identifier().getNamespace().equals(namespace)) {
                continue;
            }
            for (RecipeDisplay display : holder.value().display()) {
                List<ItemStack> stacks;
                try {
                    stacks = display.result().resolveForStacks(null);
                } catch (Throwable t) {
                    // 需要上下文的显示类型（如标签）解析不了就跳过
                    continue;
                }
                for (ItemStack stack : stacks) {
                    if (stack.isEmpty()) {
                        continue;
                    }
                    String give = PreviewWriter.giveName(stack);
                    // 只要带组件的：纯原版物品不属于这个数据包
                    if (!give.contains("[")) {
                        continue;
                    }
                    byGive.putIfAbsent(give, stack);
                }
            }
        }
        return new ArrayList<>(byGive.values());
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
            Identifier id = Identifier.fromNamespaceAndPath(namespace, "dp" + (++i));
            targets.add(Target.item(id, stack));
        }
        return ExportService.get().startWithTargets(targets, namespace);
    }
}
