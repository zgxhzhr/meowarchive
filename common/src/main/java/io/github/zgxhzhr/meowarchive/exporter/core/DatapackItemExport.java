package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 数据包物品导出。
 *
 * <p>纯数据包（如 Factory Mechanics）不注册任何物品，机器是"原版物品 + 数据组件"。
 * 这类内容无法通过注册表扫描得到，只能从数据包内容里提取，共三个来源：
 * <ol>
 *   <li>配方：遍历指定命名空间的配方 → 取每个 {@link RecipeDisplay#result()} → 解析成带组件的 ItemStack；</li>
 *   <li>战利品表：{@code data/<ns>/loot_table/**} 里 {@code minecraft:item} 条目 +
 *       {@code minecraft:set_components} / {@code minecraft:set_name} 函数；</li>
 *   <li>函数：{@code data/<ns>/function/**} 里的 {@code give}、{@code item replace}、
 *       {@code summon} 中可确定还原的物品字段。</li>
 * </ol>
 * 三种来源都按"身份键"去重，最终得到能直接用 {@code /give} 写法复现的物品列表。
 */
public final class DatapackItemExport {

    /** 战利品表 JSON 缓存（解析引用时避免反复读盘）。 */
    private static final Map<String, JsonObject> CACHE = new LinkedHashMap<>();

    /** 与模组图标混选时，图标任务跑完后再依次启动的数据包物品导出队列。 */
    private static final java.util.Deque<String> PENDING = new java.util.ArrayDeque<>();
    private static String queueError = "";

    /** 战利品表引用递归深度上限（防环）。 */
    private static final int MAX_DEPTH = 8;

    /**
     * 1.21 起数据包目录改名为单数（{@code loot_table}、{@code function}），
     * 旧写法仍可能出现在包里，两个都扫。
     */
    private static final List<String> LOOT_DIRS = List.of("loot_table", "loot_tables");
    private static final List<String> FUNCTION_DIRS = List.of("function", "functions");
    private static final List<String> RECIPE_DIRS = List.of("recipe", "recipes");

    /** 判定物品身份时忽略的组件：只影响状态/展示，不构成新物品。 */
    private static final List<String> IGNORED_IDENTITY_COMPONENTS = List.of(
            "minecraft:damage", "minecraft:lore", "minecraft:enchantments", "minecraft:stored_enchantments");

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

    private static RegistryAccess registryAccess() {
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null) {
            return server.registryAccess();
        }
        var level = Minecraft.getInstance().level;
        return level == null ? null : level.registryAccess();
    }

    /**
     * 数据包资源管理器。
     *
     * <p>loot_table / function 属于服务端数据包（{@code PackType.SERVER_DATA}），客户端的
     * ResourceManager 只加载 assets，用它扫描会得到空结果；单人下必须走 IntegratedServer 的。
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

    /** 组件编解码器优先带注册表信息（附魔/药水等组件依赖它），取不到时退回纯 NBT。 */
    private static DynamicOps<Tag> nbtOps() {
        try {
            RegistryAccess access = registryAccess();
            if (access != null) {
                return RegistryOps.create(NbtOps.INSTANCE, access);
            }
        } catch (Throwable ignored) {
            // 退回纯 NBT
        }
        return NbtOps.INSTANCE;
    }

    /** 外部数据包中某个文件对应的键：命名空间|类型(R 配方 / L 战利品表 / F 函数)|路径。 */
    private static String packFileKey(String ns, String type, String path) {
        return ns + "|" + type + "|" + path;
    }

    /**
     * 收集当前世界 + 全局 datapacks 目录里所有外部数据包的文件索引。
     * 只有真正放在数据包目录里的配方 / 战利品表 / 函数才算数据包物品；
     * 模组 jar 自带的 data 资源不参与，避免把模组内部数据误判成数据包。
     */
    private static Set<String> externalPackFiles() {
        Set<String> out = new HashSet<>();
        List<Path> dirs = new ArrayList<>();
        try {
            Path gameDir = io.github.zgxhzhr.meowarchive.exporter.platform.Services.PLATFORM.gameDir();
            if (gameDir != null) {
                dirs.add(gameDir.resolve("datapacks"));
            }
        } catch (Throwable ignored) {
        }
        try {
            var server = Minecraft.getInstance().getSingleplayerServer();
            if (server != null) {
                dirs.add(server.getWorldPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR));
            }
        } catch (Throwable ignored) {
        }
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> packs = Files.list(dir)) {
                packs.forEach(pack -> scanExternalPack(pack, out));
            } catch (Throwable ignored) {
            }
        }
        // 放在 mods 目录里的纯数据包包装 jar（Modrinth 包装）也算外部数据包来源
        try {
            Set<Path> seen = new HashSet<>();
            for (List<Path> roots : io.github.zgxhzhr.meowarchive.exporter.platform.Services.PLATFORM
                    .modSourcePaths().values()) {
                for (Path root : roots) {
                    if (root != null && seen.add(root.toAbsolutePath())
                            && io.github.zgxhzhr.meowarchive.exporter.scan.NamespaceIndex
                                    .isDatapackRoot(root)) {
                        scanExternalPack(root, out);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void scanExternalPack(Path pack, Set<String> out) {
        try {
            if (Files.isDirectory(pack)) {
                Path data = pack.resolve("data");
                if (!Files.isDirectory(data)) {
                    return;
                }
                try (Stream<Path> walk = Files.walk(data, 8)) {
                    walk.filter(Files::isRegularFile).forEach(file -> {
                        Path rel = data.relativize(file);
                        if (rel.getNameCount() < 2) {
                            return;
                        }
                        String ns = rel.getName(0).toString();
                        String rest = rel.subpath(1, rel.getNameCount()).toString().replace('\\', '/');
                        recordExternalFile(ns, rest, out);
                    });
                }
            } else if (Files.isRegularFile(pack)) {
                try (ZipFile zip = new ZipFile(pack.toFile())) {
                    var entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        String name = entry.getName();
                        if (entry.isDirectory() || !name.startsWith("data/")) {
                            continue;
                        }
                        String tail = name.substring(5);
                        int slash = tail.indexOf('/');
                        if (slash <= 0 || slash >= tail.length() - 1) {
                            continue;
                        }
                        recordExternalFile(tail.substring(0, slash), tail.substring(slash + 1), out);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void recordExternalFile(String ns, String rest, Set<String> out) {
        if (endsWithRoot(rest, RECIPE_DIRS, ".json")) {
            String root = matchedRoot(rest, RECIPE_DIRS);
            String path = rest.substring(root.length() + 1);
            out.add(packFileKey(ns, "R", path.substring(0, path.length() - 5)));
            return;
        }
        if (endsWithRoot(rest, LOOT_DIRS, ".json")) {
            String root = matchedRoot(rest, LOOT_DIRS);
            out.add(packFileKey(ns, "L", rest.substring(root.length() + 1)));
            return;
        }
        if (endsWithRoot(rest, FUNCTION_DIRS, ".mcfunction")) {
            String root = matchedRoot(rest, FUNCTION_DIRS);
            out.add(packFileKey(ns, "F", rest.substring(root.length() + 1)));
        }
    }

    private static boolean endsWithRoot(String rest, List<String> roots, String suffix) {
        return matchedRoot(rest, roots) != null && rest.endsWith(suffix);
    }

    private static String matchedRoot(String rest, List<String> roots) {
        for (String root : roots) {
            if (rest.startsWith(root + "/")) {
                return root;
            }
        }
        return null;
    }

    private static String stripRoot(String path, List<String> roots) {
        if (path == null) {
            return "";
        }
        for (String root : roots) {
            if (path.startsWith(root + "/")) {
                return path.substring(root.length() + 1);
            }
        }
        return path;
    }

    /**
     * 兜底来源：直接看资源管理器里 {@code data/<ns>/recipe/*.json} 的命名空间。
     * 即使配方还没同步到客户端（例如刚进世界），也能把数据包列出来。
     */
    private static Set<String> namespacesFromResources(Set<String> packFiles) {
        Set<String> out = new java.util.LinkedHashSet<>();
        Set<String> packNamespaces = new HashSet<>();
        for (String key : packFiles) {
            if (key.contains("|R|")) {
                packNamespaces.add(key.substring(0, key.indexOf('|')));
            }
        }
        try {
            var rm = dataResourceManager();
            var map = rm.listResources("data", id -> id.getPath().endsWith(".json"));
            for (var id : map.keySet()) {
                String path = id.getPath();
                int slash = path.indexOf('/');
                if (slash <= 0) {
                    continue;
                }
                String ns = path.substring(0, slash);
                if (!packNamespaces.contains(ns)) {
                    continue;
                }
                for (String root : RECIPE_DIRS) {
                    if (path.contains("/" + root + "/")) {
                        out.add(ns);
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
     * 只遍历一次，同时得到命名空间列表与各命名空间的物品。
     * 界面与导出都走这里，避免按命名空间反复全量扫描（命名空间多时是平方级开销）。
     */
    private static Snapshot cachedSnapshot;
    private static long cachedSnapshotAt;

    /** 界面反复打开时复用快照，避免每次都重新遍历全部配方 / 战利品表 / 函数。 */
    public static synchronized Snapshot snapshot() {
        long now = System.currentTimeMillis();
        if (cachedSnapshot != null && now - cachedSnapshotAt < 8_000L) {
            return cachedSnapshot;
        }
        Snapshot built = buildSnapshot();
        cachedSnapshot = built;
        cachedSnapshotAt = now;
        return built;
    }

    private static Snapshot buildSnapshot() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, Map<String, ItemStack>> byGive = new LinkedHashMap<>();
        // 只有外部数据包（当前世界 / 全局 datapacks 目录）里存在的资源才算数据包物品；
        // 模组 jar 内自带 data/ 的配方、战利品表、函数一律跳过
        Set<String> packFiles = externalPackFiles();
        for (RecipeHolder<?> holder : allRecipes()) {
            Identifier recipeId = holder.id().identifier();
            if (recipeId == null) {
                continue;
            }
            String ns = recipeId.getNamespace();
            if (!packFiles.contains(packFileKey(ns, "R", recipeId.getPath()))) {
                continue;
            }
            counts.merge(ns, 1, Integer::sum);
            for (RecipeDisplay display : holder.value().display()) {
                for (ItemStack stack : stacksOf(display.result())) {
                    if (stack.isEmpty()) {
                        continue;
                    }
                    // 只要带组件的：纯原版物品不属于这个数据包
                    if (PreviewWriter.giveName(stack).indexOf('[') < 0) {
                        continue;
                    }
                    putDedup(byGive, ns, stack);
                }
            }
        }
        // 第二个来源：数据包常用 loot_table 定义物品（基底物品 + set_components），这类没有配方
        collectLootTables(counts, byGive, packFiles);
        // 第三个来源：function 里的 give / item replace / summon（武器包常见做法）
        collectFunctions(counts, byGive, packFiles);
        // 兜底：配方尚未同步到客户端时，至少把外部数据包里的配方命名空间列出来
        for (String ns : namespacesFromResources(packFiles)) {
            counts.putIfAbsent(ns, 0);
        }
        // 战利品表引用可能落在别的命名空间，保证它也有计数项，否则界面上看不到
        for (String ns : byGive.keySet()) {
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
     * <p>26.x 的 {@code resolveForStacks} 需要 ContextMap，而 ContextMap 只能由私有的
     * ContextKeySet 构造，所以这里手动处理各类 SlotDisplay。
     */
    private static List<ItemStack> stacksOf(SlotDisplay display) {
        if (display instanceof SlotDisplay.ItemStackSlotDisplay single) {
            ItemStack stack = single.stack().create();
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
        // 带组件包裹：内层才是实际显示的内容
        if (display instanceof SlotDisplay.OnlyWithComponent wrapped) {
            return limit(stacksOf(wrapped.source()));
        }
        // 合成剩余物：产出以 input 为准
        if (display instanceof SlotDisplay.WithRemainder remainder) {
            return stacksOf(remainder.input());
        }
        // 标签：展开成标签内的物品（常见于输入槽，输出偶尔也会用）
        if (display instanceof SlotDisplay.TagSlotDisplay tag) {
            List<ItemStack> out = new ArrayList<>();
            // 26.3 起 TagSlotDisplay 直接持有 HolderSet，不再给 TagKey
            for (var holder : tag.tag()) {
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
        // Empty / AnyFuel / WithAnyPotion / DyedSlotDemo / SmithingTrimDemo 没有确定的单品结果
        return List.of();
    }

    private static List<ItemStack> limit(List<ItemStack> stacks) {
        return stacks.size() <= TAG_LIMIT ? stacks : new ArrayList<>(stacks.subList(0, TAG_LIMIT));
    }

    // ------------------------------------------------------------------
    // 战利品表
    // ------------------------------------------------------------------

    /**
     * 从 {@code data/<ns>/loot_table/**} 里提取带组件的物品。
     *
     * <p>不少武器/道具类数据包不写配方，而是用战利品表定义物品：
     * {@code {"type":"minecraft:item","name":"minecraft:iron_sword",
     *    "functions":[{"function":"minecraft:set_components",
     *                  "components":{"minecraft:item_model":"ns:blade"}}]}}。
     * 这里只处理能直接还原成 ItemStack 的部分：基底物品 + set_components / set_name。
     */
    private static void collectLootTables(Map<String, Integer> counts,
            Map<String, Map<String, ItemStack>> byGive, Set<String> packFiles) {
        try {
            var rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            List<Map.Entry<Identifier, net.minecraft.server.packs.resources.Resource>> files =
                    new ArrayList<>();
            for (String dir : LOOT_DIRS) {
                files.addAll(rm.listResources(dir, id -> id.getPath().endsWith(".json")).entrySet());
            }
            for (var entry : files) {
                String ns = entry.getKey().getNamespace();
                String rel = stripRoot(entry.getKey().getPath(), LOOT_DIRS);
                if (!packFiles.contains(packFileKey(ns, "L", rel))) {
                    continue;
                }
                counts.putIfAbsent(ns, 0);
                JsonObject json;
                try (var in = entry.getValue().open()) {
                    json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                            .getAsJsonObject();
                } catch (Throwable t) {
                    continue;
                }
                if (json == null || !json.has("pools") || !json.get("pools").isJsonArray()) {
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
     * <p>支持的形态：{@code minecraft:item}（含 set_components / set_name）、
     * {@code minecraft:loot_table} 引用（递归、带深度限制防环）、
     * 以及 children/alternatives/group/sequence 组合。
     */
    private static void walkEntry(JsonElement element, String ns,
            Map<String, Map<String, ItemStack>> byGive, int depth) {
        if (element == null || !element.isJsonObject() || depth > MAX_DEPTH) {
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
            JsonElement refValue = entry.get("value");
            if (refValue.isJsonObject()) {
                // 内联表：直接展开自己的 pools
                JsonObject inline = refValue.getAsJsonObject();
                if (inline.has("pools") && inline.get("pools").isJsonArray()) {
                    for (JsonElement pool : inline.getAsJsonArray("pools")) {
                        walkPoolWithDepth(pool, ns, byGive, depth + 1);
                    }
                }
                return;
            }
            String ref = refValue.getAsString();
            int colon = ref.indexOf(':');
            String refNs = colon > 0 ? ref.substring(0, colon) : "minecraft";
            String refPath = colon > 0 ? ref.substring(colon + 1) : ref;
            JsonObject nested = lootTableJson(refNs, refPath);
            if (nested != null && nested.has("pools") && nested.get("pools").isJsonArray()) {
                for (JsonElement pool : nested.getAsJsonArray("pools")) {
                    walkPoolWithDepth(pool, refNs, byGive, depth + 1);
                }
            }
            return;
        }

        if (!"minecraft:item".equals(type) || !entry.has("name")) {
            return;
        }
        ItemStack built = buildStack(entry, ns);
        if (built != null) {
            putDedup(byGive, ns, built);
        }
    }

    /** 引用展开后继续按深度限制递归（条目层继续走 walkEntry）。 */
    private static void walkPoolWithDepth(JsonElement pool, String ns,
            Map<String, Map<String, ItemStack>> byGive, int depth) {
        if (pool == null || !pool.isJsonObject() || depth > MAX_DEPTH) {
            return;
        }
        JsonObject obj = pool.getAsJsonObject();
        if (obj.has("entries") && obj.get("entries").isJsonArray()) {
            for (JsonElement e : obj.getAsJsonArray("entries")) {
                walkEntry(e, ns, byGive, depth);
            }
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
            var rm = dataResourceManager();
            if (rm == null) {
                return null;
            }
            for (String dir : LOOT_DIRS) {
                var rl = Identifier.fromNamespaceAndPath(ns, dir + "/" + path + ".json");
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
        } catch (Throwable t) {
            return null;
        }
        return null;
    }

    /** 战利品表条目 → ItemStack：基底物品 + set_components / set_name。 */
    private static ItemStack buildStack(JsonObject entry, String ns) {
        String itemId;
        try {
            itemId = entry.get("name").getAsString();
        } catch (Throwable t) {
            return null;
        }
        JsonObject components = new JsonObject();
        if (entry.has("functions") && entry.get("functions").isJsonArray()) {
            for (JsonElement fn : entry.getAsJsonArray("functions")) {
                if (!fn.isJsonObject()) {
                    continue;
                }
                JsonObject f = fn.getAsJsonObject();
                String name = f.has("function") ? f.get("function").getAsString() : "";
                if ("minecraft:set_components".equals(name) && f.has("components")
                        && f.get("components").isJsonObject()) {
                    // 组件是合并语义：后面的函数覆盖同名的前一个
                    for (var e : f.getAsJsonObject("components").entrySet()) {
                        if (e.getKey().startsWith("!")) {
                            // "!" 前缀是移除组件，导出时没法落在成品上，跳过
                            continue;
                        }
                        components.add(e.getKey(), e.getValue());
                    }
                } else if ("minecraft:set_name".equals(name) && f.has("name")) {
                    // target 缺省是 custom_name，item_name 会替换物品默认名
                    String target = f.has("target") ? f.get("target").getAsString() : "custom_name";
                    String key = "item_name".equals(target)
                            ? "minecraft:item_name" : "minecraft:custom_name";
                    components.add(key, f.get("name"));
                }
            }
        }
        return stackOf(itemId, components);
    }

    /**
     * 组件 JSON → ItemStack。
     *
     * <p>用 {@link DataComponentPatch#CODEC} 把组件表解码成补丁再套到基底物品上，
     * 这样每个组件的取值格式（文本组件、枚举、注册表引用…）都由游戏自己的编解码器负责。
     *
     * @return null 表示不是可还原的物品（物品不存在、没有组件、组件解析失败）
     */
    private static ItemStack stackOf(String itemId, JsonObject components) {
        if (itemId == null || itemId.isEmpty() || components == null || components.isEmpty()) {
            return null;
        }
        try {
            Identifier rl = Identifier.tryParse(itemId);
            if (rl == null) {
                return null;
            }
            Item item = BuiltInRegistries.ITEM.getValue(rl);
            if (item == null || item == Items.AIR) {
                return null;
            }
            Tag encoded = componentsToNbt(components);
            if (!(encoded instanceof CompoundTag componentsTag) || componentsTag.isEmpty()) {
                return null;
            }
            var result = DataComponentPatch.CODEC.parse(nbtOps(), componentsTag);
            DataComponentPatch patch = result.result().orElse(null);
            if (patch == null || patch.isEmpty()) {
                ExporterLog.LOG.debug("DPEXPORT|components-fail|{}|{}", itemId,
                        result.error().map(err -> err.message()).orElse(""));
                return null;
            }
            ItemStack stack = new ItemStack(item);
            stack.applyComponents(patch);
            return stack;
        } catch (Throwable t) {
            ExporterLog.LOG.debug("DPEXPORT|components-error|{}|{}", itemId, t.toString());
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 函数（.mcfunction）
    // ------------------------------------------------------------------

    /** 从 {@code data/<ns>/function/**} 的 {@code /give}、{@code /item replace}、{@code /summon} 里提取物品。 */
    private static void collectFunctions(Map<String, Integer> counts,
            Map<String, Map<String, ItemStack>> byGive, Set<String> packFiles) {
        try {
            var rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            List<Map.Entry<Identifier, net.minecraft.server.packs.resources.Resource>> files =
                    new ArrayList<>();
            for (String dir : FUNCTION_DIRS) {
                files.addAll(rm.listResources(dir, id -> id.getPath().endsWith(".mcfunction")).entrySet());
            }
            for (var entry : files) {
                String ns = entry.getKey().getNamespace();
                String rel = stripRoot(entry.getKey().getPath(), FUNCTION_DIRS);
                if (!packFiles.contains(packFileKey(ns, "F", rel))) {
                    continue;
                }
                counts.putIfAbsent(ns, 0);
                List<String> lines;
                try (var in = entry.getValue().open()) {
                    lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))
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

    /** 识别 give &lt;target&gt; &lt;item&gt;[组件] 与 item replace ... with &lt;item&gt;[组件]。 */
    private static void scanCommand(String line, String ns,
            Map<String, Map<String, ItemStack>> byGive) {
        if (line == null) {
            return;
        }
        String text = line.trim();
        if (text.isEmpty() || text.startsWith("#")) {
            return;
        }
        if (text.startsWith("give ")) {
            // 跳过 give 与目标选择器，剩下的是物品参数
            int firstSpace = text.indexOf(' ');
            int secondSpace = text.indexOf(' ', firstSpace + 1);
            if (secondSpace > 0) {
                scanItemArgument(text, secondSpace + 1, ns, byGive);
            }
            return;
        }
        if (text.startsWith("summon ")) {
            scanSummon(text, ns, byGive);
            return;
        }
        if (text.startsWith("item replace")) {
            int with = text.indexOf(" with ");
            if (with > 0) {
                scanItemArgument(text, with + 6, ns, byGive);
            }
        }
    }

    /** 解析 {@code <物品id>[组件=值,组件=值]} 形式的物品参数。 */
    private static void scanItemArgument(String text, int start, String ns,
            Map<String, Map<String, ItemStack>> byGive) {
        if (start < 0 || start >= text.length()) {
            return;
        }
        int end = endOfArgument(text, start);
        String item = text.substring(start, Math.min(end, text.length())).trim();
        int bracket = item.indexOf('[');
        int close = item.lastIndexOf(']');
        if (bracket <= 0 || close <= bracket) {
            // 没有组件参数就不是数据包物品
            return;
        }
        String itemId = item.substring(0, bracket).trim();
        JsonObject components = new JsonObject();
        parseComponentList(item.substring(bracket + 1, close), components);
        ItemStack stack = stackOf(itemId, components);
        if (stack != null) {
            putDedup(byGive, ns, stack);
        }
    }

    /** summon 实体 NBT 里的 {@code Item:{id:...,count:1,components:{...}}}。 */
    private static void scanSummon(String text, String ns,
            Map<String, Map<String, ItemStack>> byGive) {
        int brace = text.indexOf('{');
        if (brace < 0) {
            return;
        }
        Tag root = parseSnbt(text.substring(brace).trim());
        if (!(root instanceof CompoundTag entity)) {
            return;
        }
        if (!(entity.get("Item") instanceof CompoundTag itemTag)) {
            return;
        }
        JsonElement itemJson = NbtOps.INSTANCE.convertTo(JsonOps.INSTANCE, itemTag);
        if (!itemJson.isJsonObject()) {
            return;
        }
        JsonObject item = itemJson.getAsJsonObject();
        String itemId = item.has("id") ? item.get("id").getAsString() : "";
        JsonObject components = item.has("components") && item.get("components").isJsonObject()
                ? item.getAsJsonObject("components") : null;
        ItemStack stack = stackOf(itemId, components);
        if (stack != null) {
            putDedup(byGive, ns, stack);
        }
    }

    /** 把 {@code 组件=值,组件=值} 拆开，每个值按 SNBT 解析后转成组件 JSON。 */
    private static void parseComponentList(String listText, JsonObject out) {
        for (String part : splitTopLevel(listText, ',')) {
            String piece = part.trim();
            if (piece.isEmpty()) {
                continue;
            }
            int eq = indexOfTopLevel(piece, '=');
            if (eq <= 0) {
                // "!组件" 或直接写组件名（无值）：不带可还原的值
                continue;
            }
            String key = piece.substring(0, eq).trim();
            if (key.isEmpty() || key.startsWith("!")) {
                continue;
            }
            Tag value = parseSnbt(piece.substring(eq + 1).trim());
            if (value == null) {
                continue;
            }
            JsonElement json = NbtOps.INSTANCE.convertTo(JsonOps.INSTANCE, value);
            if (isNameComponent(key) && json.isJsonPrimitive() && json.getAsJsonPrimitive().isString()) {
                // /give 里文本组件常写成 JSON 字符串（'{"text":"..."}'），能还原就还原成结构化组件
                JsonElement structured = parseJsonText(json.getAsString());
                if (structured != null) {
                    json = structured;
                }
            }
            out.add(key, json);
        }
    }

    /** 需要按文本组件还原的组件名。 */
    private static boolean isNameComponent(String key) {
        return "minecraft:item_name".equals(key) || "minecraft:custom_name".equals(key);
    }

    /** 字符串形式的文本组件（JSON）：解析成功时返回结构化结果，否则 null。 */
    private static JsonElement parseJsonText(String text) {
        String trimmed = text.trim();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            return null;
        }
        try {
            JsonElement json = JsonParser.parseString(trimmed);
            return json.isJsonObject() || json.isJsonArray() ? json : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 解析一段 SNBT，失败返回 null。 */
    private static Tag parseSnbt(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        try {
            return TagParser.create(NbtOps.INSTANCE).parseFully(text);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 物品参数到空白为止：括号与引号内的空格不算结束。 */
    private static int endOfArgument(String text, int start) {
        int depth = 0;
        char quote = 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{' || c == '[' || c == '(') {
                depth++;
            } else if (c == '}' || c == ']' || c == ')') {
                depth--;
            } else if (depth <= 0 && Character.isWhitespace(c)) {
                return i;
            }
        }
        return text.length();
    }

    /** 按顶层分隔符切分，忽略括号与引号内的分隔符。 */
    private static List<String> splitTopLevel(String text, char separator) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{' || c == '[' || c == '(') {
                depth++;
            } else if (c == '}' || c == ']' || c == ')') {
                depth--;
            } else if (c == separator && depth == 0) {
                out.add(text.substring(start, i));
                start = i + 1;
            }
        }
        out.add(text.substring(start));
        return out;
    }

    /** 顶层某个字符的位置（括号与引号内不算），找不到返回 -1。 */
    private static int indexOfTopLevel(String text, char target) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{' || c == '[' || c == '(') {
                depth++;
            } else if (c == '}' || c == ']' || c == ')') {
                depth--;
            } else if (c == target && depth == 0) {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // 去重
    // ------------------------------------------------------------------

    /** 物品的组件补丁（编码成 NBT，和 /give 写法同源）。 */
    private static CompoundTag componentsOf(ItemStack stack) {
        Tag encoded = DataComponentPatch.CODEC.encodeStart(nbtOps(), stack.getComponentsPatch())
                .result().orElse(null);
        return encoded instanceof CompoundTag tag ? tag : null;
    }

    /**
     * 物品身份键：同一件物品可能被多个来源定义，组件表会因为写法、是否附带耐久/附魔而不同，
     * 但游戏里是同一个东西。
     *
     * <p>有 {@code minecraft:custom_data} 或 {@code minecraft:item_model} 时只认该组件
     * （数据包正是靠它区分同一原版物品的不同"虚拟物品"），否则用完整组件补丁，
     * 并忽略只影响状态/展示的 damage、lore、enchantments。
     */
    private static String identityKey(ItemStack stack) {
        Identifier key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        String id = key == null ? "" : key.toString();
        CompoundTag components = componentsOf(stack);
        if (components == null || components.isEmpty()) {
            return id + "[]";
        }
        Tag customData = components.get("minecraft:custom_data");
        if (customData != null) {
            return id + "#custom_data:" + customData;
        }
        Tag itemModel = components.get("minecraft:item_model");
        if (itemModel != null) {
            return id + "#item_model:" + itemModel;
        }
        CompoundTag filtered = components.copy();
        for (String ignored : IGNORED_IDENTITY_COMPONENTS) {
            filtered.remove(ignored);
        }
        return id + "[" + filtered + "]";
    }

    /** 按身份键去重：重复时保留信息更完整的那份（give 写法更长）。 */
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

    /** 组件 JSON → NBT 的小工具：统一走 JsonOps → NbtOps 的转换。 */
    private static Tag componentsToNbt(JsonObject json) {
        return JsonOps.INSTANCE.convertTo(NbtOps.INSTANCE, json);
    }

    // ------------------------------------------------------------------
    // 对外入口
    // ------------------------------------------------------------------

    /** 只收集本次请求的命名空间；注册表条目已先加入，完全相同的物品保留注册表元数据。 */
    static void appendTargets(List<Target> targets, Set<String> namespaces, Snapshot snapshot) {
        if (namespaces.stream().noneMatch(ns -> snapshot.count(ns) > 0)) {
            return;
        }
        Map<String, Map<ItemIdentity, Target>> seen = new LinkedHashMap<>();
        Set<Identifier> usedIds = new java.util.HashSet<>();
        for (Target target : targets) {
            if (!namespaces.contains(target.namespace()) || snapshot.count(target.namespace()) == 0) {
                continue;
            }
            usedIds.add(target.id);
            if (target.kind == Target.Kind.ITEM) {
                seen.computeIfAbsent(target.namespace(), k -> new LinkedHashMap<>())
                        .putIfAbsent(new ItemIdentity(target.stack), target);
            }
        }
        for (String ns : namespaces) {
            Map<ItemIdentity, Target> known = seen.computeIfAbsent(ns, k -> new LinkedHashMap<>());
            int i = 0;
            for (ItemStack stack : snapshot.items.getOrDefault(ns, List.of())) {
                Identifier id;
                do {
                    id = Identifier.fromNamespaceAndPath(ns, "dp" + (++i));
                } while (BuiltInRegistries.ITEM.getOptional(id).isPresent() || !usedIds.add(id));
                ItemIdentity key = new ItemIdentity(stack);
                Target existing = known.get(key);
                if (existing != null) {
                    if (existing.itemSource == Target.ItemSource.REGISTRY) {
                        existing.itemSource = Target.ItemSource.BOTH;
                    }
                    continue;
                }
                Target target = Target.item(id, stack.copyWithCount(1));
                target.itemSource = Target.ItemSource.DATAPACK;
                known.put(key, target);
                String[] names = RegistryScanner.localizedDisplayName(target.stack::getHoverName);
                target.nameZh = names[0];
                target.nameEn = names[1];
                targets.add(target);
            }
        }
    }

    /** 收集该命名空间下所有带组件的产出入 ItemStack（按身份键去重）。 */
    public static List<ItemStack> collect(String namespace) {
        List<ItemStack> list = snapshot().items.get(namespace);
        return list == null ? List.of() : list;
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
            Identifier id = Identifier.fromNamespaceAndPath(namespace, "dp" + (++i));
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
}
