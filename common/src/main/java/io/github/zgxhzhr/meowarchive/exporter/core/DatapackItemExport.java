package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.nbt.TagParser;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
 * <p>纯数据包（如 Factory Mechanics）不注册任何物品，机器是"原版物品 + NBT"。
 * 这类内容无法通过注册表扫描得到，只能从配方产出里提取：
 * 遍历配方 → 取每个 {@link Recipe#getResultItem(RegistryAccess)} 的产出，只保留带 NBT 的，
 * 再按 {@code /give} 写法去重，就是这批"虚拟物品"。
 */
public final class DatapackItemExport {

    /** 战利品表 JSON 缓存（解析引用时避免反复读盘）。 */
    private static final Map<String, JsonObject> CACHE = new LinkedHashMap<>();

    /** 1.20.x 数据包目录名（1.21 起才改成单数 loot_table / recipe / function）。 */
    private static final String[] RECIPE_ROOTS = {"recipes", "recipe"};
    private static final String[] LOOT_ROOTS = {"loot_tables", "loot_table"};
    private static final String[] FUNCTION_ROOTS = {"functions", "function"};

    /** 与模组图标混选时，图标任务跑完后再依次启动的数据包物品导出队列。 */
    private static final java.util.Deque<String> PENDING = new java.util.ArrayDeque<>();
    private static String queueError = "";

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

    private static Collection<RecipeHolder<?>> allRecipes() {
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
                String rest = path.substring(slash + 1);
                for (String root : RECIPE_ROOTS) {
                    if (rest.startsWith(root + "/")) {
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

    /**
     * 从 {@code data/<ns>/loot_tables/**} 里提取带 NBT 的物品。
     *
     * <p>不少武器/道具类数据包不写配方，而是用战利品表定义物品：
     * {@code {"type":"minecraft:item","name":"minecraft:iron_sword",
     *    "functions":[{"function":"minecraft:set_nbt","tag":"{CustomModelData:47}"}]}}。
     * 这里只处理能直接还原成 ItemStack 的部分：基底物品 + {@code set_nbt}。
     */
    private static void collectLootTables(Map<String, Integer> counts,
            Map<String, Map<String, ItemStack>> byGive, Set<String> packFiles) {
        try {
            var rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            var map = rm.listResources("loot_tables", id -> id.getPath().endsWith(".json"));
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
        ItemStack built = buildStack(entry, byGive, ns);
        if (built != null) {
            putDedup(byGive, ns, built);
        }
    }

    /** 基底物品 + functions → ItemStack；没有可还原的 NBT/名称时返回 null。 */
    private static ItemStack buildStack(JsonObject entry,
            Map<String, Map<String, ItemStack>> byGive, String ns) {
        ItemStack stack;
        try {
            var item = BuiltInRegistries.ITEM.get(new ResourceLocation(entry.get("name").getAsString()));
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
        String id = String.valueOf(BuiltInRegistries.ITEM.getKey(stack.getItem()));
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
        Map<String, ItemStack> bucket = byGive.computeIfAbsent(ns, k -> new LinkedHashMap<>());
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
            var rm = dataResourceManager();
            var rl = new ResourceLocation(ns, "loot_tables/" + path + ".json");
            var res = rm.getResource(rl);
            if (res.isEmpty()) {
                return null;
            }
            try (var in = res.get().open()) {
                JsonObject json = JsonParser.parseReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                CACHE.put(key, json);
                return json;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从 {@code data/<ns>/functions/**} 的 {@code /give}、{@code /item replace} 里提取物品。 */
    private static void collectFunctions(Map<String, Integer> counts,
            Map<String, Map<String, ItemStack>> byGive, Set<String> packFiles) {
        try {
            var rm = dataResourceManager();
            if (rm == null) {
                return;
            }
            var map = rm.listResources("functions", id -> id.getPath().endsWith(".mcfunction"));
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
                            var item = BuiltInRegistries.ITEM.get(rl);
                            if (item != null && item != net.minecraft.world.item.Items.AIR) {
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
        putDedup(byGive, ns, stack);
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
        RegistryAccess access = registryAccess();
        for (RecipeHolder<?> holder : allRecipes()) {
            ResourceLocation id;
            ItemStack result;
            try {
                id = holder.id();
                if (id == null) {
                    continue;
                }
                result = holder.value().getResultItem(access);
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
            String give = giveName(result);
            byGive.computeIfAbsent(ns, k -> new LinkedHashMap<>()).putIfAbsent(give, result);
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
        byGive.forEach((ns, m) -> items.put(ns, new ArrayList<>(m.values())));
        ExporterLog.LOG.info("DPEXPORT|namespaces={}|{}", ordered.size(), counts);
        return new Snapshot(ordered, counts, items);
    }

    public static List<String> namespaces() {
        return snapshot().namespaces;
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
        return list == null ? List.of() : list;
    }

    /** 排队等待 ExportService 空闲后依次导出这些命名空间的数据包物品。 */
    public static synchronized void queue(java.util.Collection<String> namespaces) {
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

    /** 1.20.x 的 /give 写法是 {@code id{NBT}}；没有 NBT 时退化为纯注册名。 */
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
