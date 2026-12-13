package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.StringReader;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;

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
 * <p>纯数据包（如 Factory Mechanics）不注册任何物品，机器是"原版物品 + 数据组件"。
 * 这类内容无法通过注册表扫描得到，只能从数据包里提取，共三个来源：
 * <ul>
 *   <li>配方：遍历配方 → 取每个 {@link RecipeDisplay#result()} → 解析成带组件的 ItemStack；</li>
 *   <li>战利品表：{@code data/<ns>/loot_table/**} 里 {@code minecraft:item} 条目 +
 *       {@code minecraft:set_components} / {@code minecraft:set_name} 函数；</li>
 *   <li>函数：{@code data/<ns>/function/**.mcfunction} 里的 {@code give}、{@code item replace}、
 *       {@code summon} 物品参数。</li>
 * </ul>
 * 三个来源的结果再按 {@code /give} 写法的身份键去重，就是这批"虚拟物品"。
 */
public final class DatapackItemExport {

    /** 战利品表 JSON 缓存（解析引用时避免反复读盘）。 */
    private static final Map<String, JsonObject> CACHE = new LinkedHashMap<>();

    /** 判定身份时忽略的组件：都是耐久状态 / 展示写法 / 可选强化，不构成新物品。 */
    private static final String[] IGNORED_COMPONENTS = {
            "minecraft:damage", "minecraft:lore", "minecraft:enchantments"
    };

    /** 1.21 起数据包目录改名单数，旧版是复数；两种都扫，兼容 pack_format 不一致的数据包。 */
    private static final String[] LOOT_ROOTS = {"loot_table", "loot_tables"};
    private static final String[] FUNCTION_ROOTS = {"function", "functions"};
    private static final String[] RECIPE_ROOTS = {"recipe", "recipes"};

    /** {@code minecraft:item_model} 是 1.21.2 才有的组件，用查表方式取，取不到就是 null。 */
    private static final DataComponentType<?> ITEM_MODEL = BuiltInRegistries.DATA_COMPONENT_TYPE
            .getOptional(ResourceLocation.parse("minecraft:item_model")).orElse(null);

    private DatapackItemExport() {
    }

    /** 配方列表挂在服务端 RecipeManager 上（单机即 IntegratedServer）。 */
    private static RecipeManager recipeManager() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? null : server.getRecipeManager();
    }

    private static HolderLookup.Provider registries() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null) {
            return server.registryAccess();
        }
        var level = Minecraft.getInstance().level;
        return level == null ? null : level.registryAccess();
    }

    private static Collection<RecipeHolder<?>> allRecipes() {
        RecipeManager rm = recipeManager();
        return rm == null ? List.of() : rm.getRecipes();
    }

    /** 组件/名称 JSON 的解码入口：有注册表就用带注册表的 ops，组件值里的注册表引用才能解析。 */
    private static DynamicOps<JsonElement> jsonOps() {
        HolderLookup.Provider registries = registries();
        return registries == null ? JsonOps.INSTANCE : RegistryOps.create(JsonOps.INSTANCE, registries);
    }

    /** 组件补丁编码成 NBT 用（身份键要拿可比较的字符串）。 */
    private static DynamicOps<Tag> nbtOps() {
        HolderLookup.Provider registries = registries();
        return registries == null ? NbtOps.INSTANCE : RegistryOps.create(NbtOps.INSTANCE, registries);
    }

    /**
     * 数据包资源管理器。
     *
     * <p>loot_table / function / advancement 属于服务端数据包（{@code PackType.SERVER_DATA}），
     * 客户端的 ResourceManager 只加载 assets，拿不到这些；单人下必须走 IntegratedServer 的资源管理器。
     */
    private static ResourceManager dataResourceManager() {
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

    /**
     * 兜底来源：直接看资源管理器里 {@code data/<ns>/recipe/*.json} 的命名空间。
     * 即使配方还没同步到客户端（例如刚进世界），也能把数据包列出来。
     */
    private static java.util.Set<String> namespacesFromResources() {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        try {
            ResourceManager rm = dataResourceManager();
            if (rm == null) {
                return out;
            }
            var map = rm.listResources("data", id -> id.getPath().endsWith(".json"));
            for (var id : map.keySet()) {
                String path = id.getPath();
                int slash = path.indexOf('/');
                if (slash <= 0) {
                    continue;
                }
                for (String root : RECIPE_ROOTS) {
                    if (path.contains("/" + root + "/")) {
                        out.add(path.substring(0, slash));
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            // 资源管理器不可用就忽略
            ExporterLog.LOG.debug("扫描配方资源失败: {}", t.toString());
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
        for (RecipeHolder<?> holder : allRecipes()) {
            String ns = holder.id().location().getNamespace();
            counts.merge(ns, 1, Integer::sum);
            for (RecipeDisplay display : holder.value().display()) {
                for (ItemStack stack : stacksOf(display.result())) {
                    // 只要带组件的：纯原版物品不属于这个数据包
                    if (stack.isEmpty() || !hasComponents(stack)) {
                        continue;
                    }
                    putDedup(byGive, ns, stack);
                }
            }
        }
        // 第二个来源：数据包常用 loot_table 定义物品（铁剑 + set_components），这类没有配方
        collectLootTables(counts, byGive);
        // 第三个来源：function 里的 /give、/item replace、/summon（武器包常见做法）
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

    /** 标签类显示最多展开这么多物品，防止一个标签列出几千条。 */
    private static final int TAG_LIMIT = 256;

    /**
     * 把显示结果解析成 ItemStack。
     *
     * <p>1.21.x 的 {@code resolveForStacks} 需要 ContextMap，而 ContextMap 的外部构造入口
     * 依赖私有的 ContextKeySet，所以这里手动处理各类 SlotDisplay。
     */
    private static List<ItemStack> stacksOf(SlotDisplay display) {
        if (display instanceof SlotDisplay.ItemStackSlotDisplay single) {
            ItemStack stack = single.stack();
            return stack.isEmpty() ? List.of() : List.of(stack);
        }
        if (display instanceof SlotDisplay.ItemSlotDisplay single) {
            ItemStack stack = new ItemStack(single.item().value());
            return stack.isEmpty() ? List.of() : List.of(stack);
        }
        if (display instanceof SlotDisplay.Composite composite) {
            List<ItemStack> out = new ArrayList<>();
            for (SlotDisplay child : composite.contents()) {
                out.addAll(stacksOf(child));
            }
            return out;
        }
        // 合成剩余物：产出以 input 为准
        if (display instanceof SlotDisplay.WithRemainder remainder) {
            return stacksOf(remainder.input());
        }
        // 标签：展开成标签内的物品（常见于输入槽，输出偶尔也会用）
        if (display instanceof SlotDisplay.TagSlotDisplay tag) {
            List<ItemStack> out = new ArrayList<>();
            for (var holder : BuiltInRegistries.ITEM.getTagOrEmpty(tag.tag())) {
                if (out.size() >= TAG_LIMIT) {
                    break;
                }
                Item item = holder.value();
                if (item != null) {
                    out.add(new ItemStack(item));
                }
            }
            return out;
        }
        // Empty / AnyFuel / SmithingTrimDemo 没有确定的单品结果
        return List.of();
    }

    /** 收集该命名空间下所有带组件的产出入 ItemStack（按 /give 写法的身份键去重）。 */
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
            return "该命名空间没有可导出的物品（配方、战利品表、函数里都没有带组件的东西）";
        }
        List<Target> targets = new ArrayList<>(stacks.size());
        int i = 0;
        for (ItemStack stack : stacks) {
            // 用序号做 path，保证输出文件名唯一；registerName 仍然写完整 /give 写法
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath(namespace, "dp" + (++i));
            Target target = Target.item(id, stack);
            // 名字取物品自身的显示名（数据包通常用 item_name 组件指定）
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

    // ---------------------------------------------------------------- 战利品表

    /**
     * 从 {@code data/<ns>/loot_table/**} 里提取带组件的物品。
     *
     * <p>不少武器/道具类数据包不写配方，而是用战利品表定义物品：
     * {@code {"type":"minecraft:item","name":"minecraft:iron_sword",
     *    "functions":[{"function":"minecraft:set_components",
     *      "components":{"minecraft:item_model":"example:blade"}}]}}。
     * 这里只处理能直接还原成 ItemStack 的部分：基底物品 + {@code set_components} / {@code set_name}。
     */
    private static void collectLootTables(Map<String, Integer> counts,
            Map<String, Map<String, ItemStack>> byGive) {
        try {
            ResourceManager rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            for (String root : LOOT_ROOTS) {
                var map = rm.listResources(root, id -> id.getPath().endsWith(".json"));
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
     * <p>支持的形态：{@code minecraft:item}（含 set_components / set_name）、
     * {@code minecraft:loot_table} 引用（递归、带深度限制防环）、
     * 以及 children/alternatives/group/sequence 组合。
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

    /** 基底物品 + functions → ItemStack；没有可还原的组件/名称时返回 null。 */
    private static ItemStack buildStack(JsonObject entry) {
        Item item;
        try {
            ResourceLocation itemId = ResourceLocation.tryParse(entry.get("name").getAsString());
            item = itemId == null ? null : itemById(itemId);
        } catch (Throwable t) {
            return null;
        }
        if (item == null) {
            return null;
        }
        ItemStack stack = new ItemStack(item);
        Component name = null;
        String nameTarget = "custom_name";
        if (entry.has("functions") && entry.get("functions").isJsonArray()) {
            for (JsonElement fn : entry.getAsJsonArray("functions")) {
                if (!fn.isJsonObject()) {
                    continue;
                }
                JsonObject f = fn.getAsJsonObject();
                String key = f.has("function") ? f.get("function").getAsString() : "";
                if ("minecraft:set_components".equals(key) && f.has("components")) {
                    applyComponents(stack, f.get("components"));
                } else if ("minecraft:set_name".equals(key) && f.has("name")) {
                    Component parsed = componentFromJson(f.get("name"));
                    if (parsed != null) {
                        name = parsed;
                        nameTarget = f.has("target") ? f.get("target").getAsString() : "custom_name";
                    }
                }
            }
        }
        // 只有 set_name 时补上名称组件，保证 /give 能复现出同一个名字
        if (name != null) {
            DataComponentType<Component> type = "item_name".equals(nameTarget)
                    ? DataComponents.ITEM_NAME : DataComponents.CUSTOM_NAME;
            if (!stack.has(type)) {
                stack.set(type, name);
            }
        }
        if (!hasComponents(stack)) {
            return null;
        }
        return stack;
    }

    /**
     * 把 {@code minecraft:set_components} 的组件 JSON 应用到 ItemStack 上。
     *
     * <p>1.20.5+ 的组件 JSON 与 {@link DataComponentPatch#CODEC} 的形状一致（组件 id → 组件值），
     * 所以直接用官方 codec 解码后整体套用，不用手写每个组件的解析。
     */
    private static void applyComponents(ItemStack stack, JsonElement components) {
        if (components == null || !components.isJsonObject()) {
            return;
        }
        DataComponentPatch patch = DataComponentPatch.CODEC
                .parse(jsonOps(), components).result().orElse(null);
        if (patch == null) {
            ExporterLog.LOG.debug("组件解析失败: {}", components);
            return;
        }
        stack.applyComponents(patch);
    }

    /** 名称 JSON（字符串或文本组件对象）→ Component。 */
    private static Component componentFromJson(JsonElement json) {
        if (json == null) {
            return null;
        }
        if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isString()) {
            return Component.literal(json.getAsString());
        }
        return ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, json).result().orElse(null);
    }

    /** 读取一张战利品表 JSON（带缓存；先占位再读，引用环不会无限递归）。 */
    private static JsonObject lootTableJson(String ns, String path) {
        String key = ns + ":" + path;
        if (CACHE.containsKey(key)) {
            return CACHE.get(key);
        }
        CACHE.put(key, null);
        try {
            ResourceManager rm = dataResourceManager();
            if (rm == null) {
                return null;
            }
            for (String root : LOOT_ROOTS) {
                ResourceLocation rl = ResourceLocation.fromNamespaceAndPath(ns, root + "/" + path + ".json");
                var res = rm.getResource(rl);
                if (res.isEmpty()) {
                    continue;
                }
                try (var in = res.get().open()) {
                    JsonObject json = JsonParser.parseReader(
                            new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                    CACHE.put(key, json);
                    return json;
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 函数

    /** 从 {@code data/<ns>/function/**} 的 {@code /give}、{@code /item replace}、{@code /summon} 里提取物品。 */
    private static void collectFunctions(Map<String, Integer> counts,
            Map<String, Map<String, ItemStack>> byGive) {
        try {
            ResourceManager rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            for (String root : FUNCTION_ROOTS) {
                var map = rm.listResources(root, id -> id.getPath().endsWith(".mcfunction"));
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
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描函数失败: {}", t.toString());
        }
    }

    /** 识别 give <target> <item>[组件]、item replace ... with <item>[组件] 与 summon ... {Item:{...}}。 */
    private static void scanCommand(String line, String ns,
            Map<String, Map<String, ItemStack>> byGive) {
        if (line == null) {
            return;
        }
        String text = line.trim();
        if (text.startsWith("#") || text.isEmpty()) {
            return;
        }
        if (text.startsWith("summon ")) {
            scanSummon(text, ns, byGive);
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
        ItemStack stack = parseItemArgument(text.substring(start).trim());
        if (stack != null) {
            putDedup(byGive, ns, stack);
        }
    }

    /**
     * 解析 {@code id[组件=值,...]} 形式的物品参数。
     *
     * <p>直接复用游戏自己的 {@link ItemParser}（{@code /give} 用的就是它），
     * 组件语法、引号、负号、组件删除写法都不用自己实现。
     */
    private static ItemStack parseItemArgument(String argument) {
        if (argument.indexOf('[') < 0) {
            // 没有组件参数 = 纯原版物品，不属于数据包
            return null;
        }
        HolderLookup.Provider registries = registries();
        if (registries == null) {
            return null;
        }
        try {
            ItemParser.ItemResult result = new ItemParser(registries).parse(new StringReader(argument));
            if (result == null) {
                return null;
            }
            Item item = result.item().value();
            if (item == null || item == Items.AIR) {
                return null;
            }
            ItemStack stack = new ItemStack(item);
            stack.applyComponents(result.components());
            return hasComponents(stack) ? stack : null;
        } catch (Throwable t) {
            // 单条命令解析失败不影响其它
            return null;
        }
    }

    /**
     * summon 里的物品：实体 NBT 仍是 NBT，物品子标签在 1.20.5+ 是
     * {@code {id:"...",count:1,components:{...}}}，可以直接交给 {@link ItemStack#parseOptional}。
     */
    private static void scanSummon(String text, String ns,
            Map<String, Map<String, ItemStack>> byGive) {
        int brace = text.indexOf('{');
        if (brace <= 0) {
            return;
        }
        HolderLookup.Provider registries = registries();
        if (registries == null) {
            return;
        }
        CompoundTag tag;
        try {
            tag = TagParser.parseTag(text.substring(brace).trim());
        } catch (Throwable t) {
            return;
        }
        if (tag == null) {
            return;
        }
        // 主手物品
        addItemTag(tag.get("Item"), ns, byGive, registries);
        // 1.20.5+ 的装备槽写法是 equipment:{mainhand:{...},...}
        if (tag.get("equipment") instanceof CompoundTag equipment) {
            for (String slot : equipment.getAllKeys()) {
                addItemTag(equipment.get(slot), ns, byGive, registries);
            }
        }
    }

    private static void addItemTag(Tag tag, String ns,
            Map<String, Map<String, ItemStack>> byGive, HolderLookup.Provider registries) {
        if (!(tag instanceof CompoundTag itemTag) || !itemTag.contains("components")) {
            return;
        }
        try {
            ItemStack stack = ItemStack.parseOptional(registries, itemTag);
            if (stack == null || stack.isEmpty() || !hasComponents(stack)) {
                return;
            }
            putDedup(byGive, ns, stack);
        } catch (Throwable ignored) {
            // 解析失败就算了
        }
    }

    // ------------------------------------------------------------------ 去重

    private static boolean hasComponents(ItemStack stack) {
        return !stack.getComponentsPatch().isEmpty();
    }

    private static Item itemById(ResourceLocation id) {
        Item item = BuiltInRegistries.ITEM.getValue(id);
        return item == null || item == Items.AIR ? null : item;
    }

    /**
     * 物品身份键（组件版）。
     *
     * <p>同一件物品常被多个来源各定义一次，组件文本会因为写法不同而不同（Lore 文案、
     * 是否附带附魔、耐久状态）。游戏里看是同一件物品，因此不能按组件全串去重：
     * <ul>
     *   <li>有 {@code minecraft:custom_data} 或 {@code minecraft:item_model} 时，
     *       它们才是数据包给物品"起名"的地方，用「物品 id + 这些组件」判定；</li>
     *   <li>都没有时退回「物品 id + 完整组件补丁」，但忽略 damage/lore/enchantments。</li>
     * </ul>
     */
    private static String identityKey(ItemStack stack) {
        String id = String.valueOf(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        StringBuilder key = new StringBuilder(id);
        boolean identified = false;
        CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom != null && !custom.copyTag().isEmpty()) {
            key.append("#custom_data:").append(custom.copyTag());
            identified = true;
        }
        Object model = ITEM_MODEL == null ? null : stack.get(ITEM_MODEL);
        if (model != null) {
            key.append("#item_model:").append(model);
            identified = true;
        }
        if (identified) {
            return key.toString();
        }
        return id + filteredPatch(stack);
    }

    /** 组件补丁编码成 NBT 文本，去掉不影响身份的组件。 */
    private static String filteredPatch(ItemStack stack) {
        Tag encoded = DataComponentPatch.CODEC
                .encodeStart(nbtOps(), stack.getComponentsPatch()).result().orElse(null);
        if (encoded instanceof CompoundTag tag) {
            for (String ignored : IGNORED_COMPONENTS) {
                tag.remove(ignored);
            }
            return tag.toString();
        }
        return "{}";
    }

    /** 按身份键去重：重复时保留信息更完整的那份（/give 写法更长）。 */
    private static void putDedup(Map<String, Map<String, ItemStack>> byGive, String ns,
            ItemStack stack) {
        Map<String, ItemStack> bucket = byGive.computeIfAbsent(ns, k -> new LinkedHashMap<>());
        String key = identityKey(stack);
        ItemStack old = bucket.get(key);
        if (old == null) {
            bucket.put(key, stack);
            return;
        }
        if (PreviewWriter.giveName(stack).length() > PreviewWriter.giveName(old).length()) {
            bucket.put(key, stack);
        }
    }
}
