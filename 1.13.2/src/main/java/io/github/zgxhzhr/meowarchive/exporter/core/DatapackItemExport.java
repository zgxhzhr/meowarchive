package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.RecipeManager;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.world.World;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.moddiscovery.ModInfo;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 数据包物品导出。
 *
 * <p>纯数据包模组不注册任何物品，机器等内容是「原版物品 + NBT」。
 * 这类内容无法通过注册表扫描得到，只能从配方产出里提取：
 * 遍历客户端 {@link RecipeManager} 里的配方 → 取 {@link IRecipe#getRecipeOutput()} →
 * 只保留带 NBT 的条目 → 按 {@code /give} 写法去重，就是这批「虚拟物品」。
 */
public final class DatapackItemExport {

    private DatapackItemExport() {
    }

    /** 1.13.2 客户端的配方表挂在世界（与 NetHandlerPlayClient 共用）的 RecipeManager 上。 */
    private static RecipeManager recipeManager() {
        Minecraft mc = Minecraft.getInstance();
        World world = mc == null ? null : mc.world;
        if (world == null) {
            return null;
        }
        try {
            return world.getRecipeManager();
        } catch (Throwable t) {
            return null;
        }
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
        RecipeManager manager = recipeManager();
        if (manager != null) {
            Collection<IRecipe> recipes = null;
            try {
                recipes = manager.getRecipes();
            } catch (Throwable t) {
                ExporterLog.LOG.debug("读取配方表失败: {}", t.toString());
            }
            if (recipes != null) {
                for (IRecipe recipe : recipes) {
                    if (recipe == null) {
                        continue;
                    }
                    ItemStack result;
                    try {
                        result = recipe.getRecipeOutput();
                    } catch (Throwable t) {
                        continue;
                    }
                    if (result == null || result.isEmpty() || !result.hasTag()) {
                        // 只要带 NBT 的：纯原版物品不属于这个数据包
                        continue;
                    }
                    String namespace = namespaceOf(recipe, result);
                    if (namespace == null || namespace.isEmpty()) {
                        continue;
                    }
                    Integer seen = counts.get(namespace);
                    counts.put(namespace, seen == null ? 1 : seen + 1);
                    Map<String, ItemStack> bucket = byGive.get(namespace);
                    if (bucket == null) {
                        bucket = new LinkedHashMap<>();
                        byGive.put(namespace, bucket);
                    }
                    String give = giveName(result);
                    if (!bucket.containsKey(give)) {
                        bucket.put(give, result.copy());
                    }
                }
            }
        }
        // 兜底：配方还没同步到客户端时，至少把 data/<ns>/recipes 里的命名空间列出来
        for (String namespace : namespacesFromResources()) {
            if (!counts.containsKey(namespace)) {
                counts.put(namespace, 0);
            }
        }
        List<String> ordered = new ArrayList<>(counts.keySet());
        ordered.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a)));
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

    /** 收集该命名空间下所有带 NBT 的产出入 ItemStack（按 /give 写法去重）。 */
    public static List<ItemStack> collect(String namespace) {
        List<ItemStack> list = snapshot().items.get(namespace);
        return list == null ? Collections.<ItemStack>emptyList() : list;
    }

    /**
     * 开始导出该命名空间的数据包物品。
     *
     * @return null 表示已开始；否则是错误说明
     */
    public static String start(String namespace) {
        if (namespace == null || namespace.isEmpty()) {
            return "没有选择要导出的数据包";
        }
        if (recipeManager() == null) {
            return "只能在进入世界后导出数据包内容";
        }
        List<ItemStack> stacks = collect(namespace);
        if (stacks.isEmpty()) {
            return "该命名空间没有可导出的物品（配方产出里没有带 NBT 的东西）";
        }
        List<Target> targets = new ArrayList<>(stacks.size());
        int index = 0;
        for (ItemStack stack : stacks) {
            // 用序号做 path，保证输出文件名唯一；registerName 仍然写完整 /give 写法
            ResourceLocation id = new ResourceLocation(namespace, "dp" + (++index));
            Target target = Target.item(id, stack);
            String display = hoverName(stack);
            if (!display.isEmpty()) {
                target.nameZh = display;
                target.nameEn = display;
            }
            targets.add(target);
        }
        return ExportService.get().startWithTargets(targets, namespace);
    }

    /** 物品自身的显示名；数据包通常用自定义名（铁砧命名 / NBT）标注。 */
    private static String hoverName(ItemStack stack) {
        try {
            ITextComponent name = stack.getDisplayName();
            return name == null ? "" : name.getString().trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 配方 id 的命名空间；取不到时退回产出物品的命名空间。 */
    private static String namespaceOf(IRecipe recipe, ItemStack result) {
        try {
            ResourceLocation id = recipe.getId();
            if (id != null && id.getNamespace() != null && !id.getNamespace().isEmpty()) {
                return id.getNamespace();
            }
        } catch (Throwable ignored) {
            // 个别动态配方没有 id
        }
        ResourceLocation itemId = result.getItem().getRegistryName();
        return itemId == null ? null : itemId.getNamespace();
    }

    /** /give 写法：{@code namespace:path} 后面直接跟 NBT 的 SNBT 文本。 */
    private static String giveName(ItemStack stack) {
        ResourceLocation id = stack.getItem().getRegistryName();
        String base = id == null ? "minecraft:air" : id.toString();
        NBTTagCompound tag = stack.getTag();
        return tag == null ? base : base + tag.toString();
    }

    private static Set<String> resourceNamespaces;

    /**
     * 直接翻模组源文件里的 {@code data/<ns>/recipes}。
     * 客户端的资源管理器只挂 assets，配方数据不在里面，所以只能自己拆 jar。
     */
    private static synchronized Set<String> namespacesFromResources() {
        if (resourceNamespaces != null) {
            return resourceNamespaces;
        }
        Set<String> out = new LinkedHashSet<>();
        try {
            for (ModInfo mod : ModList.get().getMods()) {
                scanRecipeNamespaces(sourceOf(mod), out);
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描数据包配方失败: {}", t.toString());
        }
        resourceNamespaces = out;
        return out;
    }

    /** 1.13.2 的模组源文件挂在 ModInfo → ModFileInfo → ModFile 上。 */
    private static Path sourceOf(ModInfo mod) {
        try {
            if (mod.getOwningFile() != null && mod.getOwningFile().getFile() != null) {
                return mod.getOwningFile().getFile().getFilePath();
            }
        } catch (Throwable ignored) {
            // 内置模组没有真实源文件
        }
        return null;
    }

    private static void scanRecipeNamespaces(Path source, Set<String> out) {
        if (source == null) {
            return;
        }
        File file;
        try {
            file = source.toFile();
        } catch (Throwable t) {
            return;
        }
        if (!file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File data = new File(file, "data");
            File[] namespaces = data.listFiles();
            if (namespaces == null) {
                return;
            }
            for (File namespace : namespaces) {
                if (!namespace.isDirectory()) {
                    continue;
                }
                File recipes = new File(namespace, "recipes");
                File[] files = recipes.listFiles();
                if (files != null && files.length > 0) {
                    out.add(namespace.getName());
                }
            }
            return;
        }
        ZipFile zip = null;
        try {
            zip = new ZipFile(file);
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (!name.startsWith("data/") || !name.contains("/recipes/")) {
                    continue;
                }
                int end = name.indexOf('/', 5);
                if (end > 5) {
                    out.add(name.substring(5, end));
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("读取模组配方清单失败 {}: {}", file.getName(), t.toString());
        } finally {
            if (zip != null) {
                try {
                    zip.close();
                } catch (Exception ignored) {
                    // 关闭失败不影响结果
                }
            }
        }
    }
}
