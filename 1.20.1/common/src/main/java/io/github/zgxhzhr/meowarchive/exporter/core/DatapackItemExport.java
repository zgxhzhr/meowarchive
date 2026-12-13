package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.nbt.TagParser;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据包物品导出。
 *
 * <p>纯数据包（如 Factory Mechanics）不注册任何物品，机器是"原版物品 + NBT"。
 * 这类内容无法通过注册表扫描得到，只能从配方产出里提取：
 * 遍历配方 → 取每个 {@link Recipe#getResultItem(RegistryAccess)} 的产出，只保留带 NBT 的，
 * 再按 {@code /give} 写法去重，就是这批"虚拟物品"。
 */
public final class DatapackItemExport {

    private DatapackItemExport() {
    }

    /** 配方列表挂在服务端 RecipeManager 上（单机即 IntegratedServer）。 */
    private static RecipeManager recipeManager() {
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? null : server.getRecipeManager();
    }

    private static Collection<Recipe<?>> allRecipes() {
        RecipeManager rm = recipeManager();
        return rm == null ? List.of() : rm.getRecipes();
    }

    private static RegistryAccess registryAccess() {
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null) {
            return server.registryAccess();
        }
        return Minecraft.getInstance().level == null ? null : Minecraft.getInstance().level.registryAccess();
    }

    /**
     * 兜底来源：直接看资源管理器里 {@code data/<ns>/recipe/*.json} 的命名空间。
     * 即使配方还没同步到客户端（例如刚进世界），也能把数据包列出来。
     */
    private static java.util.Set<String> namespacesFromResources() {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        try {
            var rm = dataResourceManager();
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
            ExporterLog.LOG.debug("扫描配方资源失败: {}", t.toString());
        }
        return out;
    }


    /**
     * 从 {@code data/<ns>/loot_tables/**} 里提取带 NBT 的物品。
     *
     * <p>不少武器/道具类数据包不写配方，而是用战利品表定义物品：
     * {@code {"type":"minecraft:item","name":"minecraft:iron_sword",
     *    "functions":[{"function":"minecraft:set_nbt","tag":"{CustomModelData:47}"}]}}。
     * 这里只处理能直接还原成 ItemStack 的部分：基底物品 + {@code set_nbt}。
     */
    /**
     * 数据包资源管理器。
     *
     * <p>loot_tables / functions / advancements 属于服务端数据包，客户端的 ResourceManager
     * 只加载 assets，拿不到这些；单人下必须走 IntegratedServer 的资源管理器。
     */
    private static net.minecraft.server.packs.resources.ResourceManager dataResourceManager() {
        try {
            var server = Minecraft.getInstance().getSingleplayerServer();
            if (server != null) {
                return server.getResourceManager();
            }
        } catch (Throwable ignored) {
            // 退回到客户端
        }
        return Minecraft.getInstance().getResourceManager();
    }

    private static void collectLootTables(Map<String, Integer> counts,
            Map<String, Map<String, ItemStack>> byGive) {
        try {
            var rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            var map = rm.listResources("loot_tables", id -> id.getPath().endsWith(".json"));
            for (var entry : map.entrySet()) {
                String ns = entry.getKey().getNamespace();
                counts.putIfAbsent(ns, 0);
                JsonObject json;
                try (var in = entry.getValue().open()) {
                    json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                            .getAsJsonObject();
                } catch (Throwable t) {
                    continue;
                }
                if (json == null || !json.has("pools")) {
                    continue;
                }
                for (JsonElement pool : json.getAsJsonArray("pools")) {
                    walkPool(pool, ns, byGive);
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描战利品表失败: {}", t.toString());
        }
    }

    private static void walkPool(JsonElement pool, String ns,
            Map<String, Map<String, ItemStack>> byGive) {
        if (pool == null || !pool.isJsonObject()) {
            return;
        }
        JsonObject obj = pool.getAsJsonObject();
        if (obj.has("entries") && obj.get("entries").isJsonArray()) {
            for (JsonElement e : obj.getAsJsonArray("entries")) {
                walkEntry(e, ns, byGive);
            }
        }
    }

    private static void walkEntry(JsonElement element, String ns,
            Map<String, Map<String, ItemStack>> byGive) {
        if (element == null || !element.isJsonObject()) {
            return;
        }
        JsonObject entry = element.getAsJsonObject();
        String type = entry.has("type") ? entry.get("type").getAsString() : "";
        // 组合类型：children 里继续找
        if (entry.has("children") && entry.get("children").isJsonArray()) {
            for (JsonElement child : entry.getAsJsonArray("children")) {
                walkEntry(child, ns, byGive);
            }
            return;
        }
        if (!"minecraft:item".equals(type) || !entry.has("name")) {
            return;
        }
        ItemStack stack;
        try {
            var item = BuiltInRegistries.ITEM.get(new ResourceLocation(entry.get("name").getAsString()));
            stack = new ItemStack(item);
        } catch (Throwable t) {
            return;
        }
        CompoundTag tag = new CompoundTag();
        if (entry.has("functions")) {
            for (JsonElement fn : entry.getAsJsonArray("functions")) {
                if (!fn.isJsonObject()) {
                    continue;
                }
                JsonObject f = fn.getAsJsonObject();
                if (f.has("function") && "minecraft:set_nbt".equals(f.get("function").getAsString())
                        && f.has("tag")) {
                    try {
                        CompoundTag parsed = TagParser.parseTag(f.get("tag").getAsString());
                        if (parsed != null) {
                            tag.merge(parsed);
                        }
                    } catch (Throwable ignored) {
                        // 单条 NBT 解析失败就跳过
                    }
                }
            }
        }
        if (tag.isEmpty()) {
            return;
        }
        stack.setTag(tag);
        byGive.computeIfAbsent(ns, k -> new LinkedHashMap<>())
                .putIfAbsent(giveName(stack), stack);
    }


    /** 从 {@code data/<ns>/functions/**} 的 {@code /give}、{@code /item replace} 里提取物品。 */
    private static void collectFunctions(Map<String, Integer> counts,
            Map<String, Map<String, ItemStack>> byGive) {
        try {
            var rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            var map = rm.listResources("functions", id -> id.getPath().endsWith(".mcfunction"));
            for (var entry : map.entrySet()) {
                String ns = entry.getKey().getNamespace();
                counts.putIfAbsent(ns, 0);
                List<String> lines;
                try (var in = entry.getValue().open()) {
                    lines = new java.io.BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                            .lines().toList();
                } catch (Throwable t) {
                    continue;
                }
                for (String line : lines) {
                    scanCommand(line, ns, byGive);
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描函数失败: {}", t.toString());
        }
    }

    /** 识别 give <target> <item>{nbt} 与 item replace ... with <item>{nbt}。 */
    private static void scanCommand(String line, String ns,
            Map<String, Map<String, ItemStack>> byGive) {
        if (line == null) {
            return;
        }
        String text = line.trim();
        if (text.startsWith("#") || text.isEmpty()) {
            return;
        }
        int start = -1;
        if (text.startsWith("give ")) {
            int firstSpace = text.indexOf(' ');
            int secondSpace = text.indexOf(' ', firstSpace + 1);
            if (secondSpace > 0) {
                start = secondSpace + 1;
            }
        } else if (text.startsWith("item replace")) {
            int with = text.indexOf(" with ");
            if (with > 0) {
                start = with + 6;
            }
        }
        if (start < 0 || start >= text.length()) {
            return;
        }
        String item = text.substring(start).trim();
        int bracket = item.indexOf('{');
        if (bracket <= 0) {
            return;
        }
        String id = item.substring(0, bracket).trim();
        String nbtText = item.substring(bracket).trim();
        if (!id.contains(":")) {
            return;
        }
        ItemStack stack;
        try {
            var rl = new ResourceLocation(id);
            var registered = BuiltInRegistries.ITEM.get(rl);
            if (registered == null || registered == net.minecraft.world.item.Items.AIR) {
                return;
            }
            stack = new ItemStack(registered);
            var tag = TagParser.parseTag(nbtText);
            if (tag == null || tag.isEmpty()) {
                return;
            }
            stack.setTag(tag);
        } catch (Throwable t) {
            return;
        }
        byGive.computeIfAbsent(ns, k -> new LinkedHashMap<>())
                .putIfAbsent(giveName(stack), stack);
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
        RegistryAccess access = registryAccess();
        for (Recipe<?> recipe : allRecipes()) {
            ResourceLocation id;
            ItemStack result;
            try {
                id = recipe.getId();
                if (id == null) {
                    continue;
                }
                result = recipe.getResultItem(access);
            } catch (Throwable t) {
                // 少数配方需要真实容器才能算产出，跳过即可
                continue;
            }
            String ns = id.getNamespace();
            counts.merge(ns, 1, Integer::sum);
            if (result == null || result.isEmpty()) {
                continue;
            }
            CompoundTag tag = result.getTag();
            // 只要带 NBT 的：纯原版物品不属于这个数据包
            if (tag == null || tag.isEmpty()) {
                continue;
            }
            String give = giveName(result);
            byGive.computeIfAbsent(ns, k -> new LinkedHashMap<>()).putIfAbsent(give, result);
        }
        // 第二个来源：数据包常用 loot_tables 定义物品（铁剑 + set_nbt），这类没有配方
        collectLootTables(counts, byGive);
        // 第三个来源：functions 里的 /give、/item replace（武器包常见做法）
        collectFunctions(counts, byGive);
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
            // 用序号做 path，保证输出文件名唯一；giveName 仍然写完整 /give 写法
            ResourceLocation id = new ResourceLocation(namespace, "dp" + (++i));
            Target target = Target.item(id, stack);
            // 名字取物品自身的显示名（数据包通常用 NBT 里的 Name 指定）
            String display = stack.getHoverName().getString();
            if (display != null && !display.isBlank()) {
                target.nameZh = display;
                target.nameEn = display;
            }
            targets.add(target);
        }
        return ExportService.get().startWithTargets(targets, namespace);
    }

    /** 1.19.x 的 /give 写法是 {@code id{NBT}}；没有 NBT 时退化为纯注册名。 */
    public static String giveName(ItemStack stack) {
        if (stack.isEmpty()) {
            return "";
        }
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        String id = key == null ? "" : key.toString();
        CompoundTag tag = stack.getTag();
        return tag == null || tag.isEmpty() ? id : id + tag;
    }
}
