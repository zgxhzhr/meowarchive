package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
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
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.RecipeManager;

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
 * 这类内容无法通过注册表扫描得到，只能从数据包里提取，共三个来源：
 * <ul>
 *   <li>配方：遍历配方 → 取每个配方的产出 {@link net.minecraft.world.item.crafting.Recipe#getResultItem(HolderLookup.Provider)}，
 *       只保留带组件的；</li>
 *   <li>战利品表：{@code data/<ns>/loot_table/**} 里 {@code minecraft:item} 条目 +
 *       {@code minecraft:set_components} / {@code minecraft:set_name} 函数；</li>
 *   <li>函数：{@code data/<ns>/function/**.mcfunction} 里的 {@code give}、{@code item replace}、
 *       {@code summon} 物品参数。</li>
 * </ul>
 * 三类候选在各自的输出命名空间内按物品和完整组件判等，随后与注册表条目合并。
 */
public final class DatapackItemExport {

    /** 1.21 起数据包目录改名单数，旧版是复数；两种都扫，兼容 pack_format 不一致的数据包。 */
    private static final String[] LOOT_ROOTS = {"loot_table", "loot_tables"};
    private static final String[] FUNCTION_ROOTS = {"function", "functions"};
    private static final String[] RECIPE_ROOTS = {"recipe", "recipes"};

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
            Path gameDir = Services.PLATFORM.gameDir();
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
            java.util.Set<Path> seen = new java.util.HashSet<>();
            for (List<Path> roots : Services.PLATFORM.modSourcePaths().values()) {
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
        if (endsWithRoot(rest, RECIPE_ROOTS, ".json")) {
            String root = matchedRoot(rest, RECIPE_ROOTS);
            String path = rest.substring(root.length() + 1);
            out.add(packFileKey(ns, "R", path.substring(0, path.length() - 5)));
            return;
        }
        if (endsWithRoot(rest, LOOT_ROOTS, ".json")) {
            String root = matchedRoot(rest, LOOT_ROOTS);
            out.add(packFileKey(ns, "L", rest.substring(root.length() + 1)));
            return;
        }
        if (endsWithRoot(rest, FUNCTION_ROOTS, ".mcfunction")) {
            String root = matchedRoot(rest, FUNCTION_ROOTS);
            out.add(packFileKey(ns, "F", rest.substring(root.length() + 1)));
        }
    }

    private static boolean endsWithRoot(String rest, String[] roots, String suffix) {
        return matchedRoot(rest, roots) != null && rest.endsWith(suffix);
    }

    private static String matchedRoot(String rest, String[] roots) {
        for (String root : roots) {
            if (rest.startsWith(root + "/")) {
                return root;
            }
        }
        return null;
    }

    /**
     * 兜底来源：直接看资源管理器里 {@code data/<ns>/recipe/*.json} 的命名空间。
     * 即使配方还没同步到客户端（例如刚进世界），也能把数据包列出来。
     */
    private static java.util.Set<String> namespacesFromResources(Set<String> packFiles) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        Set<String> packNamespaces = new HashSet<>();
        for (String key : packFiles) {
            if (key.contains("|R|")) {
                packNamespaces.add(key.substring(0, key.indexOf('|')));
            }
        }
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
                String ns = path.substring(0, slash);
                if (!packNamespaces.contains(ns)) {
                    continue;
                }
                for (String root : RECIPE_ROOTS) {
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
     * 只遍历一次配方，同时得到命名空间列表与各命名空间的物品。
     * 界面与导出都走这里，避免按命名空间反复全量扫描（命名空间多时是平方级开销）。
     */
    private static Snapshot cachedSnapshot;
    private static long cachedSnapshotAt;
    private static java.lang.ref.WeakReference<RecipeManager> cachedManager;

    /** 界面反复打开时复用快照，避免每次都重新遍历全部配方 / 战利品表 / 函数。 */
    public static synchronized Snapshot snapshot() {
        long now = System.currentTimeMillis();
        RecipeManager manager = recipeManager();
        if (manager == null) {
            return new Snapshot(List.of(), Map.of(), Map.of());
        }
        if (cachedSnapshot != null && cachedManager.get() == manager && now - cachedSnapshotAt < 8_000L) {
            return cachedSnapshot;
        }
        Snapshot built = buildSnapshot();
        cachedManager = new java.lang.ref.WeakReference<>(manager);
        cachedSnapshot = built;
        cachedSnapshotAt = now;
        return built;
    }

    private static String stripRoot(String path, String[] roots) {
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

    private static Snapshot buildSnapshot() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        ItemBuckets buckets = new ItemBuckets();
        HolderLookup.Provider registries = registries();
        // 只有外部数据包（当前世界 / 全局 datapacks 目录）里存在的资源才算数据包物品；
        // 模组 jar 内自带 data/ 的配方、战利品表、函数一律跳过
        Set<String> packFiles = externalPackFiles();
        for (RecipeHolder<?> holder : allRecipes()) {
            ResourceLocation recipeId = holder.id().location();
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
                    // 只要带组件的：纯原版物品不属于这个数据包
                    if (stack.isEmpty() || !hasComponents(stack)) {
                        continue;
                    }
                    buckets.add(ns, stack);
                }
            }
        }
        // 第二个来源：数据包常用 loot_table 定义物品（铁剑 + set_components），这类没有配方
        collectLootTables(counts, buckets, packFiles);
        // 第三个来源：function 里的 /give、/item replace、/summon（武器包常见做法）
        collectFunctions(counts, buckets, packFiles);
        // 兜底：配方尚未同步到客户端时，至少把外部数据包里的配方命名空间列出来
        for (String ns : namespacesFromResources(packFiles)) {
            counts.putIfAbsent(ns, 0);
        }
        List<String> ordered = new ArrayList<>(counts.keySet());
        ordered.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a)));
        Map<String, List<ItemStack>> items = new LinkedHashMap<>();
        buckets.items.forEach((ns, m) -> items.put(ns, List.copyOf(m.values())));
        ExporterLog.LOG.info("DPEXPORT|namespaces={}|{}", ordered.size(), counts);
        return new Snapshot(ordered, counts, items);
    }

    /** 只收集本次请求的命名空间；注册表条目已先加入，完全相同的物品保留注册表元数据。 */
    static void appendTargets(List<Target> targets, Set<String> namespaces, Snapshot snapshot) {
        if (namespaces.stream().noneMatch(ns -> snapshot.count(ns) > 0)) {
            return;
        }
        Map<String, Map<ItemIdentity, Target>> seen = new LinkedHashMap<>();
        Set<ResourceLocation> usedIds = new HashSet<>();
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
                // 先预留编号，再跳过重复项，避免后续条目因去重而整体错位。
                ResourceLocation id;
                do {
                    id = ResourceLocation.fromNamespaceAndPath(ns, "dp" + (++i));
                } while (BuiltInRegistries.ITEM.containsKey(id) || !usedIds.add(id));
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

    // ---------------------------------------------------------------- 战利品表

    /**
     * 从 {@code data/<ns>/loot_table/**} 里提取带组件的物品。
     *
     * <p>不少武器/道具类数据包不写配方，而是用战利品表定义物品：
     * {@code {"type":"minecraft:item","name":"minecraft:iron_sword",
     *    "functions":[{"function":"minecraft:set_components",
     *      "components":{"minecraft:custom_model_data":47}}]}}。
     * 这里只处理能直接还原成 ItemStack 的部分：基底物品 + {@code set_components} / {@code set_name}。
     */
    private static void collectLootTables(Map<String, Integer> counts,
            ItemBuckets buckets, Set<String> packFiles) {
        try {
            ResourceManager rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            for (String root : LOOT_ROOTS) {
                var map = rm.listResources(root, id -> id.getPath().endsWith(".json"));
                for (var entry : map.entrySet()) {
                    String ns = entry.getKey().getNamespace();
                    String rel = stripRoot(entry.getKey().getPath(), LOOT_ROOTS);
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
                    if (json == null || !json.has("pools")) {
                        continue;
                    }
                    for (JsonElement pool : json.getAsJsonArray("pools")) {
                        walkPool(pool, ns, buckets);
                    }
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描战利品表失败: {}", t.toString());
        }
    }

    private static void walkPool(JsonElement pool, String ns,
            ItemBuckets buckets) {
        if (pool == null || !pool.isJsonObject()) {
            return;
        }
        JsonObject obj = pool.getAsJsonObject();
        if (obj.has("entries") && obj.get("entries").isJsonArray()) {
            for (JsonElement e : obj.getAsJsonArray("entries")) {
                walkEntry(e, ns, buckets, 0);
            }
        }
    }

    /**
     * 递归处理战利品表条目。
     *
     * <p>支持的形态：{@code minecraft:item}（含 set_components / set_name）、
     * 以及 children/alternatives/group/sequence 组合。
     */
    private static void walkEntry(JsonElement element, String ns,
            ItemBuckets buckets, int depth) {
        if (element == null || !element.isJsonObject() || depth > 8) {
            return;
        }
        JsonObject entry = element.getAsJsonObject();
        String type = entry.has("type") ? entry.get("type").getAsString() : "";

        // 组合类型（alternatives / group / sequence）：children 里继续找
        if (entry.has("children") && entry.get("children").isJsonArray()) {
            for (JsonElement child : entry.getAsJsonArray("children")) {
                walkEntry(child, ns, buckets, depth + 1);
            }
            return;
        }

        // 所有外部表都由 collectLootTables 独立扫描。不能顺着引用越过外部包过滤，
        // 也不需要对循环引用的表进行递归。
        if (!"minecraft:item".equals(type) || !entry.has("name")) {
            return;
        }
        ItemStack built = buildStack(entry);
        if (built != null) {
            buckets.add(ns, built);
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

    // ------------------------------------------------------------------ 函数

    /** 从 {@code data/<ns>/function/**} 的 {@code /give}、{@code /item replace}、{@code /summon} 里提取物品。 */
    private static void collectFunctions(Map<String, Integer> counts,
            ItemBuckets buckets, Set<String> packFiles) {
        try {
            ResourceManager rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            for (String root : FUNCTION_ROOTS) {
                var map = rm.listResources(root, id -> id.getPath().endsWith(".mcfunction"));
                for (var entry : map.entrySet()) {
                    String ns = entry.getKey().getNamespace();
                    String rel = stripRoot(entry.getKey().getPath(), FUNCTION_ROOTS);
                    if (!packFiles.contains(packFileKey(ns, "F", rel))) {
                        continue;
                    }
                    counts.putIfAbsent(ns, 0);
                    List<String> lines;
                    try (var in = entry.getValue().open()) {
                        lines = new java.io.BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                                .lines().toList();
                    } catch (Throwable t) {
                        continue;
                    }
                    for (String line : lines) {
                        scanCommand(line, ns, buckets);
                    }
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描函数失败: {}", t.toString());
        }
    }

    /** 识别 give <target> <item>[组件]、item replace ... with <item>[组件] 与 summon ... {Item:{...}}。 */
    private static void scanCommand(String line, String ns,
            ItemBuckets buckets) {
        if (line == null) {
            return;
        }
        String text = line.trim();
        if (text.startsWith("#") || text.isEmpty()) {
            return;
        }
        if (text.startsWith("summon ")) {
            scanSummon(text, ns, buckets);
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
            buckets.add(ns, stack);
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
            ItemBuckets buckets) {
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
            Tag parsed = TagParser.create(NbtOps.INSTANCE).parseFully(text.substring(brace).trim());
            if (!(parsed instanceof CompoundTag compound)) {
                return;
            }
            tag = compound;
        } catch (Throwable t) {
            return;
        }
        // 主手物品
        addItemTag(tag.get("Item"), ns, buckets, registries);
        // 1.20.5+ 的装备槽写法是 equipment:{mainhand:{...},...}
        if (tag.get("equipment") instanceof CompoundTag equipment) {
            for (String slot : equipment.keySet()) {
                addItemTag(equipment.get(slot), ns, buckets, registries);
            }
        }
    }

    private static void addItemTag(Tag tag, String ns,
            ItemBuckets buckets, HolderLookup.Provider registries) {
        if (!(tag instanceof CompoundTag itemTag) || !itemTag.contains("components")) {
            return;
        }
        try {
            ItemStack stack = ItemStack.CODEC.parse(
                    registries.createSerializationContext(NbtOps.INSTANCE), itemTag)
                    .result().orElse(null);
            if (stack == null || stack.isEmpty() || !hasComponents(stack)) {
                return;
            }
            buckets.add(ns, stack);
        } catch (Throwable ignored) {
            // 解析失败就算了
        }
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

    // ------------------------------------------------------------------ 去重

    private static boolean hasComponents(ItemStack stack) {
        return !stack.getComponentsPatch().isEmpty();
    }

    private static Item itemById(ResourceLocation id) {
        Item item = BuiltInRegistries.ITEM.getValue(id);
        return item == null || item == Items.AIR ? null : item;
    }

    /** 配方、战利品表和函数共用一套规则。保留第一次出现的顺序。 */
    static final class ItemBuckets {
        final Map<String, Map<ItemIdentity, ItemStack>> items = new LinkedHashMap<>();

        void add(String namespace, ItemStack stack) {
            items.computeIfAbsent(namespace, k -> new LinkedHashMap<>())
                    .putIfAbsent(new ItemIdentity(stack), stack);
        }
    }
}
