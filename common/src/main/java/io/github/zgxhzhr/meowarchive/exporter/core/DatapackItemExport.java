package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.nbt.TagParser;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.InputStream;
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

/** 从外部数据包的配方、战利品表和函数提取物品，按命名空间、物品及完整 NBT 去重。 */
public final class DatapackItemExport {

    /** 1.20.x 数据包目录名（1.21 起才改成单数 loot_table / recipe / function）。 */
    private static final String[] RECIPE_ROOTS = {"recipes", "recipe"};
    private static final String[] LOOT_ROOTS = {"loot_tables", "loot_table"};
    private static final String[] FUNCTION_ROOTS = {"functions", "function"};

    private DatapackItemExport() {
    }

    /** 配方列表挂在服务端 RecipeManager 上（单机即 IntegratedServer）。 */
    private static RecipeManager recipeManager() {
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? null : server.getRecipeManager();
    }

    private static RegistryAccess registryAccess() {
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null) {
            return server.registryAccess();
        }
        return Minecraft.getInstance().level == null ? null : Minecraft.getInstance().level.registryAccess();
    }

    private static Collection<Recipe<?>> allRecipes() {
        RecipeManager rm = recipeManager();
        return rm == null ? List.of() : rm.getRecipes();
    }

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

    /** 列出某类数据包资源（兼容 1.17 Collection 与 1.18 Map 两种 listResources 返回）。 */
    @SuppressWarnings("unchecked")
    private static List<ResourceLocation> listIds(ResourceManager rm, String root, String suffix) {
        List<ResourceLocation> ids = new ArrayList<>();
        if (rm == null) {
            return ids;
        }
        java.util.function.Predicate<Object> filter = o -> o instanceof ResourceLocation id
                ? id.getPath().endsWith(suffix)
                : String.valueOf(o).endsWith(suffix);
        for (String name : new String[]{"listResources", "getResources"}) {
            try {
                java.lang.reflect.Method method = ResourceManager.class.getMethod(name, String.class,
                        java.util.function.Predicate.class);
                Object value = method.invoke(rm, root, filter);
                if (value instanceof Map<?, ?> map) {
                    for (Object key : map.keySet()) {
                        if (key instanceof ResourceLocation id) {
                            ids.add(id);
                        }
                    }
                } else if (value instanceof Collection<?> found) {
                    for (Object element : found) {
                        if (element instanceof ResourceLocation id) {
                            ids.add(id);
                        }
                    }
                }
                break;
            } catch (Throwable t) {
                // 换下一个候选接口
            }
        }
        return ids;
    }

    private static JsonObject readJson(ResourceManager rm, ResourceLocation id) {
        try {
            Resource res = rm.getResource(id);
            if (res == null) {
                return null;
            }
            try (InputStream in = res.getInputStream()) {
                JsonElement parsed = new JsonParser().parse(new InputStreamReader(in, StandardCharsets.UTF_8));
                return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static List<String> readLines(ResourceManager rm, ResourceLocation id) {
        List<String> lines = new ArrayList<>();
        try {
            Resource res = rm.getResource(id);
            if (res == null) {
                return lines;
            }
            try (InputStream in = res.getInputStream();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    lines.add(line);
                }
            }
        } catch (Throwable t) {
            // 单个函数文件读不出来不影响其它
        }
        return lines;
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
            for (String root : RECIPE_ROOTS) {
                for (ResourceLocation id : listIds(rm, root, ".json")) {
                    String ns = id.getNamespace();
                    if (packNamespaces.contains(ns)) {
                        out.add(ns);
                    }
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
    private static void collectLootTables(Map<String, Integer> counts,
            ItemBuckets byGive, Set<String> packFiles) {
        try {
            var rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            for (String root : LOOT_ROOTS) {
                for (ResourceLocation id : listIds(rm, root, ".json")) {
                    String ns = id.getNamespace();
                    String rel = stripRoot(id.getPath(), LOOT_ROOTS);
                    if (!packFiles.contains(packFileKey(ns, "L", rel))) {
                        continue;
                    }
                    counts.putIfAbsent(ns, 0);
                    JsonObject json = readJson(rm, id);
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

    static void walkPool(JsonElement pool, String ns, ItemBuckets byGive) {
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
     * 以及 children/alternatives 组合。
     */
    private static void walkEntry(JsonElement element, String ns,
            ItemBuckets byGive, int depth) {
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

        // 外部战利品表已按文件逐一遍历。再次追踪引用会引入循环和模组内置表。
        if (!"minecraft:item".equals(type) || !entry.has("name")) {
            return;
        }
        ItemStack built = buildStack(entry);
        if (built != null) {
            byGive.add(ns, built);
        }
    }

    /** 基底物品 + functions → ItemStack；没有可还原的 NBT/名称时返回 null。 */
    private static ItemStack buildStack(JsonObject entry) {
        ItemStack stack;
        try {
            var item = Registry.ITEM.get(new ResourceLocation(entry.get("name").getAsString()));
            if (item == null || item == net.minecraft.world.item.Items.AIR) {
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
        // 1.20.1 的 display.Name 是 JSON 字符串，保留已有 Lore 等字段。
        if (displayName != null) {
            CompoundTag display = tag.getCompound("display");
            display.putString("Name", displayName);
            tag.put("display", display);
        }
        if (tag.isEmpty()) {
            return null;
        }
        stack.setTag(tag);
        return stack;
    }

    static final class ItemBuckets {
        final Map<String, Map<ItemIdentity, ItemStack>> items = new LinkedHashMap<>();

        void add(String namespace, ItemStack stack) {
            items.computeIfAbsent(namespace, k -> new LinkedHashMap<>())
                    .putIfAbsent(new ItemIdentity(stack), stack);
        }
    }

    /** 从 {@code data/<ns>/functions/**} 的 {@code /give}、{@code /item replace} 里提取物品。 */
    private static void collectFunctions(Map<String, Integer> counts,
            ItemBuckets byGive, Set<String> packFiles) {
        try {
            var rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            for (String root : FUNCTION_ROOTS) {
                for (ResourceLocation id : listIds(rm, root, ".mcfunction")) {
                    String ns = id.getNamespace();
                    String rel = stripRoot(id.getPath(), FUNCTION_ROOTS);
                    if (!packFiles.contains(packFileKey(ns, "F", rel))) {
                        continue;
                    }
                    counts.putIfAbsent(ns, 0);
                    for (String line : readLines(rm, id)) {
                        scanCommand(line, ns, byGive);
                    }
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描函数失败: {}", t.toString());
        }
    }

    /** 识别 give <target> <item>{nbt} 与 item replace ... with <item>{nbt}。 */
    static void scanCommand(String line, String ns,
            ItemBuckets byGive) {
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
                    var tag = TagParser.parseTag(nbtText);
                    if (tag != null && tag.contains("Item")) {
                        var itemTag = tag.getCompound("Item");
                        String itemId = itemTag.getString("id");
                        if (!itemId.isEmpty()) {
                            var rl = new ResourceLocation(itemId);
                            var item = Registry.ITEM.get(rl);
                            if (item != null && item != net.minecraft.world.item.Items.AIR) {
                                ItemStack stack = new ItemStack(item);
                                if (itemTag.contains("tag")) {
                                    stack.setTag(itemTag.getCompound("tag"));
                                }
                                if (stack.getTag() != null && !stack.getTag().isEmpty()) {
                                    byGive.add(ns, stack);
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
        ItemStack stack;
        try {
            var rl = new ResourceLocation(id);
            var registered = Registry.ITEM.get(rl);
            if (registered == null || registered == net.minecraft.world.item.Items.AIR) {
                return;
            }
            stack = new ItemStack(registered);
            // 读取完整 SNBT，避免把可选数量一起交给 NBT 解析器。
            var reader = new com.mojang.brigadier.StringReader(nbtText);
            var tag = new TagParser(reader).readStruct();
            reader.skipWhitespace();
            if (reader.canRead() && !reader.getRemaining().matches("[0-9]+")) return;
            if (tag.isEmpty()) {
                return;
            }
            stack.setTag(tag);
        } catch (Throwable t) {
            return;
        }
        byGive.add(ns, stack);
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

    private static Snapshot buildSnapshot() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        ItemBuckets byGive = new ItemBuckets();
        // 只有外部数据包（当前世界 / 全局 datapacks 目录）里存在的资源才算数据包物品；
        // 模组 jar 内自带 data/ 的配方、战利品表、函数一律跳过
        Set<String> packFiles = externalPackFiles();
        RegistryAccess access = registryAccess();
        for (Recipe<?> recipe : allRecipes()) {
            ResourceLocation id;
            ItemStack result;
            try {
                id = recipe.getId();
                if (id == null) {
                    continue;
                }
                result = recipe.getResultItem();
            } catch (Throwable t) {
                // 少数配方需要真实容器才能算产出，跳过即可
                continue;
            }
            String ns = id.getNamespace();
            if (!packFiles.contains(packFileKey(ns, "R", id.getPath()))) {
                continue;
            }
            counts.merge(ns, 1, Integer::sum);
            if (result == null || result.isEmpty()) {
                continue;
            }
            CompoundTag tag = result.getTag();
            // 只要带 NBT 的：纯原版物品不属于这个数据包
            if (tag == null || tag.isEmpty()) {
                continue;
            }
            byGive.add(ns, result);
        }
        // 第二个来源：数据包常用 loot_tables 定义物品（铁剑 + set_nbt），这类没有配方
        collectLootTables(counts, byGive, packFiles);
        // 第三个来源：functions 里的 /give、/item replace（武器包常见做法）
        collectFunctions(counts, byGive, packFiles);
        // 兜底：配方尚未同步到客户端时，至少把外部数据包里的配方命名空间列出来
        for (String ns : namespacesFromResources(packFiles)) {
            counts.putIfAbsent(ns, 0);
        }
        List<String> ordered = new ArrayList<>(counts.keySet());
        ordered.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a)));
        Map<String, List<ItemStack>> items = new LinkedHashMap<>();
        byGive.items.forEach((ns, m) -> items.put(ns, new ArrayList<>(m.values())));
        ExporterLog.LOG.info("DPEXPORT|namespaces={}|{}", ordered.size(), counts);
        return new Snapshot(ordered, counts, items);
    }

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
                    id = new ResourceLocation(ns, "dp" + (++i));
                } while (Registry.ITEM.containsKey(id) || !usedIds.add(id));
                ItemIdentity key = new ItemIdentity(stack);
                Target existing = known.get(key);
                if (existing != null) {
                    if (existing.itemSource == Target.ItemSource.REGISTRY) {
                        existing.itemSource = Target.ItemSource.BOTH;
                    }
                    continue;
                }
                Target target = Target.item(id, single(stack));
                target.itemSource = Target.ItemSource.DATAPACK;
                known.put(key, target);
                String[] names = RegistryScanner.localizedDisplayName(target.stack::getHoverName);
                target.nameZh = names[0];
                target.nameEn = names[1];
                targets.add(target);
            }
        }
    }

    public static String giveName(ItemStack stack) {
        if (stack.isEmpty()) {
            return "";
        }
        ResourceLocation key = Registry.ITEM.getKey(stack.getItem());
        String id = key == null ? "" : key.toString();
        CompoundTag tag = stack.getTag();
        return tag == null || tag.isEmpty() ? id : id + tag;
    }

    private static ItemStack single(ItemStack stack) {
        ItemStack copy = stack.copy();
        copy.setCount(1);
        return copy;
    }
}
