package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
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
 * 这类内容无法通过注册表扫描得到，只能从数据包里的定义提取：
 * 配方产出、战利品表条目、函数里的 {@code /give} 命令，
 * 再按 {@code /give} 写法去重，就是这批"虚拟物品"。
 */
public final class DatapackItemExport {

    /** 战利品表 JSON 缓存（解析引用时避免反复读盘）。 */
    private static final Map<String, JsonObject> CACHE = new LinkedHashMap<>();

    private DatapackItemExport() {
    }

    /** 1.14~1.16 的配方挂在客户端 Level 的 RecipeManager 上。 */
    private static RecipeManager recipeManager() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? null : mc.level.getRecipeManager();
    }

    /**
     * 数据包资源管理器。
     *
     * <p>loot_tables / functions 属于服务端数据包，客户端的 ResourceManager 只加载 assets，
     * 拿不到这些；单人下必须走整合服务器的资源管理器。
     */
    private static ResourceManager dataResourceManager() {
        try {
            MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
            if (server != null) {
                return server.getResources();
            }
        } catch (Throwable ignored) {
            // 退回到客户端
        }
        return Minecraft.getInstance().getResourceManager();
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
            Collection<ResourceLocation> found = dataResourceManager()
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
     * 从 {@code data/<ns>/loot_tables/**} 里提取带 NBT 的物品。
     *
     * <p>不少武器/道具类数据包不写配方，而是用战利品表定义物品：
     * {@code {"type":"minecraft:item","name":"minecraft:iron_sword",
     *    "functions":[{"function":"minecraft:set_nbt","tag":"{CustomModelData:47}"}]}}。
     * 这里只处理能直接还原成 ItemStack 的部分：基底物品 + {@code set_nbt}。
     */
    private static void collectLootTables(Map<String, Integer> counts,
            Map<String, Map<String, ItemStack>> byGive) {
        try {
            ResourceManager rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            Collection<ResourceLocation> found = rm.listResources("loot_tables",
                    name -> name.endsWith(".json"));
            for (ResourceLocation id : found) {
                String ns = id.getNamespace();
                counts.putIfAbsent(ns, 0);
                JsonObject json;
                try (Resource resource = rm.getResource(id);
                        InputStream in = resource.getInputStream()) {
                    json = new JsonParser().parse(new InputStreamReader(in, StandardCharsets.UTF_8))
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
                walkEntry(e, ns, byGive, 0);
            }
        }
    }

    /**
     * 递归处理战利品表条目。
     *
     * <p>支持的形态：{@code minecraft:item}（含 set_nbt / set_name）、
     * {@code minecraft:loot_table} 引用（递归、带深度限制防环）、
     * 以及 children/alternatives 组合。
     */
    private static void walkEntry(JsonElement element, String ns,
            Map<String, Map<String, ItemStack>> byGive, int depth) {
        if (element == null || !element.isJsonObject() || depth > 8) {
            return;
        }
        JsonObject entry = element.getAsJsonObject();
        String type = entry.has("type") ? entry.get("type").getAsString() : "";

        // 组合类型（alternatives / group / sequence）：children 里继续找
        if (entry.has("children") && entry.get("children").isJsonArray()) {
            for (JsonElement child : entry.getAsJsonArray("children")) {
                walkEntry(child, ns, byGive, depth + 1);
            }
            return;
        }

        // 引用另一张战利品表：递归解析
        if ("minecraft:loot_table".equals(type) && entry.has("value")) {
            String ref = entry.get("value").getAsString();
            String refNs = ref.contains(":") ? ref.substring(0, ref.indexOf(':')) : "minecraft";
            String refPath = ref.contains(":") ? ref.substring(ref.indexOf(':') + 1) : ref;
            JsonObject nested = lootTableJson(refNs, refPath);
            if (nested != null && nested.has("pools")) {
                for (JsonElement pool : nested.getAsJsonArray("pools")) {
                    walkPool(pool, refNs, byGive);
                }
            }
            return;
        }

        if (!"minecraft:item".equals(type) || !entry.has("name")) {
            return;
        }
        ItemStack built = buildStack(entry);
        if (built != null) {
            putDedup(byGive, ns, built);
        }
    }

    /** 基底物品 + functions → ItemStack；没有可还原的 NBT/名称时返回 null。 */
    private static ItemStack buildStack(JsonObject entry) {
        ItemStack stack;
        try {
            Item item = Registry.ITEM.get(new ResourceLocation(entry.get("name").getAsString()));
            if (item == null || item == Items.AIR) {
                return null;
            }
            stack = new ItemStack(item);
        } catch (Throwable t) {
            return null;
        }
        CompoundTag tag = new CompoundTag();
        String displayName = null;
        if (entry.has("functions") && entry.get("functions").isJsonArray()) {
            for (JsonElement fn : entry.getAsJsonArray("functions")) {
                if (!fn.isJsonObject()) {
                    continue;
                }
                JsonObject f = fn.getAsJsonObject();
                String name = f.has("function") ? f.get("function").getAsString() : "";
                if ("minecraft:set_nbt".equals(name) && f.has("tag")) {
                    try {
                        CompoundTag parsed = TagParser.parseTag(f.get("tag").getAsString());
                        if (parsed != null) {
                            tag.merge(parsed);
                        }
                    } catch (Throwable ignored) {
                        // 单条解析失败不影响其它
                    }
                } else if ("minecraft:set_name".equals(name) && f.has("name")) {
                    displayName = f.get("name").toString();
                }
            }
        }
        // 只有 set_name 时，合成 display.Name，保证能复现
        if (displayName != null && !tag.contains("display")) {
            CompoundTag display = new CompoundTag();
            try {
                display.put("Name", TagParser.parseTag(displayName));
            } catch (Throwable ignored) {
                display.putString("Name", displayName);
            }
            tag.put("display", display);
        }
        if (tag.isEmpty()) {
            return null;
        }
        stack.setTag(tag);
        return stack;
    }

    /**
     * 物品身份键：同一件物品可能被多个来源定义，NBT 文本会因为 Lore 写法、
     * 是否附带 Damage/Enchantments 而不同，但游戏里是同一个东西。
     * 这里用「物品 id + CustomModelData（若有）」作为身份，去掉可变字段的干扰。
     */
    private static String identityKey(ItemStack stack) {
        String id = String.valueOf(Registry.ITEM.getKey(stack.getItem()));
        CompoundTag tag = cleanTag(stack.getTag());
        if (tag == null) {
            return id + "{}";
        }
        String cmd = tag.contains("CustomModelData") ? tag.get("CustomModelData").toString() : "";
        if (!cmd.isEmpty()) {
            // 药水等还要带上 Potion，否则同 CMD 的不同药水会被合并
            String potion = tag.contains("Potion") ? tag.getString("Potion") : "";
            return id + "#cmd:" + cmd + (potion.isEmpty() ? "" : "#p:" + potion);
        }
        return id + "{" + tag + "}";
    }

    /** 按身份键去重：重复时保留 NBT 更完整的那份（字符串更长）。 */
    private static void putDedup(Map<String, Map<String, ItemStack>> byGive, String ns,
            ItemStack stack) {
        Map<String, ItemStack> bucket = byGive.get(ns);
        if (bucket == null) {
            bucket = new LinkedHashMap<>();
            byGive.put(ns, bucket);
        }
        String key = identityKey(stack);
        ItemStack old = bucket.get(key);
        if (old == null) {
            bucket.put(key, stack);
            return;
        }
        if (giveName(stack).length() > giveName(old).length()) {
            bucket.put(key, stack);
        }
    }

    /** 读取一张战利品表 JSON（带缓存）。 */
    private static JsonObject lootTableJson(String ns, String path) {
        String key = ns + ":" + path;
        if (CACHE.containsKey(key)) {
            return CACHE.get(key);
        }
        CACHE.put(key, null);
        try {
            ResourceManager rm = dataResourceManager();
            ResourceLocation rl = new ResourceLocation(ns, "loot_tables/" + path + ".json");
            try (Resource resource = rm.getResource(rl);
                    InputStream in = resource.getInputStream()) {
                JsonObject json = new JsonParser().parse(new InputStreamReader(in, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                CACHE.put(key, json);
                return json;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从 {@code data/<ns>/functions/**} 的 {@code /give}、{@code /item replace} 里提取物品。 */
    private static void collectFunctions(Map<String, Integer> counts,
            Map<String, Map<String, ItemStack>> byGive) {
        try {
            ResourceManager rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            Collection<ResourceLocation> found = rm.listResources("functions",
                    name -> name.endsWith(".mcfunction"));
            for (ResourceLocation id : found) {
                String ns = id.getNamespace();
                counts.putIfAbsent(ns, 0);
                List<String> lines = new ArrayList<>();
                try (Resource resource = rm.getResource(id);
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        lines.add(line);
                    }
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

    /** 识别 give &lt;target&gt; &lt;item&gt;{nbt}、item replace ... with &lt;item&gt;{nbt} 与 summon 里的 Item 子标签。 */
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
        } else if (text.startsWith("summon ")) {
            // summon <entity> <x> <y> <z> {...,Item:{id:"...",Count:1b,tag:{...}}}
            int brace = text.indexOf('{');
            if (brace > 0) {
                String nbtText = text.substring(brace).trim();
                try {
                    CompoundTag tag = TagParser.parseTag(nbtText);
                    if (tag != null && tag.contains("Item")) {
                        CompoundTag itemTag = tag.getCompound("Item");
                        String itemId = itemTag.getString("id");
                        if (!itemId.isEmpty()) {
                            Item item = Registry.ITEM.get(new ResourceLocation(itemId));
                            if (item != null && item != Items.AIR) {
                                ItemStack stack = new ItemStack(item);
                                if (itemTag.contains("tag")) {
                                    stack.setTag(itemTag.getCompound("tag"));
                                }
                                if (stack.getTag() != null && !stack.getTag().isEmpty()) {
                                    putDedup(byGive, ns, stack);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    // 解析失败就算了
                }
            }
            return;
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
            Item registered = Registry.ITEM.get(new ResourceLocation(id));
            if (registered == null || registered == Items.AIR) {
                return;
            }
            stack = new ItemStack(registered);
            CompoundTag tag = TagParser.parseTag(nbtText);
            if (tag == null || tag.isEmpty()) {
                return;
            }
            stack.setTag(tag);
        } catch (Throwable t) {
            return;
        }
        putDedup(byGive, ns, stack);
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
        // 第二个来源：数据包常用 loot_tables 定义物品（铁剑 + set_nbt），这类没有配方
        collectLootTables(counts, byGive);
        // 第三个来源：functions 里的 /give、/item replace（武器包常见做法）
        collectFunctions(counts, byGive);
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

    /** {@code /give} 写法：注册名 + NBT（这个版本没有组件，数据包内容全在 tag 里）。 */
    public static String giveName(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        ResourceLocation key = Registry.ITEM.getKey(stack.getItem());
        sb.append(key == null ? "" : key.toString());
        CompoundTag tag = stack.getTag();
        if (tag != null && !tag.isEmpty()) {
            sb.append(tag.toString());
        }
        return sb.toString();
    }

    /** 去掉与默认物品等价的空标记（Damage:0、RepairCost:0），避免 give 里出现多余 NBT。 */
    private static CompoundTag cleanTag(CompoundTag tag) {
        if (tag == null) {
            return null;
        }
        CompoundTag copy = tag.copy();
        if (copy.contains("Damage") && copy.getInt("Damage") == 0) {
            copy.remove("Damage");
        }
        if (copy.contains("RepairCost") && copy.getInt("RepairCost") == 0) {
            copy.remove("RepairCost");
        }
        return copy.isEmpty() ? null : copy;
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
            // 用序号做 path，保证输出文件名唯一；giveName 仍然写完整 /give 写法
            ResourceLocation id = new ResourceLocation(namespace, "dp" + (++i));
            Target target = Target.item(id, stack);
            // 数据包物品没有可查的翻译键：同一个显示名分别按 zh_cn / en_us 解析
            String[] names = RegistryScanner.localizedDisplayName(stack::getHoverName);
            if (!names[0].isEmpty() || !names[1].isEmpty()) {
                target.nameZh = names[0];
                target.nameEn = names[1];
            }
            targets.add(target);
        }
        return ExportService.get().startWithTargets(targets, namespace);
    }
}
