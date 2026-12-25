package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.RecipeManager;
import net.minecraft.nbt.JsonToNBT;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.resources.IResource;
import net.minecraft.resources.IResourceManager;
import net.minecraft.resources.IReloadableResourceManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.world.World;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.moddiscovery.ModInfo;
import net.minecraftforge.registries.ForgeRegistries;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 数据包物品导出。
 *
 * <p>纯数据包模组不注册任何物品，机器等内容是「原版物品 + NBT」。
 * 这类内容无法通过注册表扫描得到，只能从数据包里的定义提取：
 * 配方产出、战利品表条目、函数里的 {@code /give} 命令，
 * 再按 {@code /give} 写法去重，就是这批「虚拟物品」。
 */
public final class DatapackItemExport {

    /** 战利品表 JSON 缓存（解析引用时避免反复读盘）。 */
    private static final Map<String, JsonObject> CACHE = new LinkedHashMap<>();

    /** 与模组图标混选时，图标任务跑完后再依次启动的数据包物品导出队列。 */
    private static final java.util.Deque<String> PENDING = new java.util.ArrayDeque<>();
    private static String queueError = "";

    private static final String[] LOOT_ROOTS = {"loot_table", "loot_tables"};
    private static final String[] FUNCTION_ROOTS = {"function", "functions"};
    private static final String[] RECIPE_ROOTS = {"recipe", "recipes"};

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

    /**
     * 数据包资源管理器。
     *
     * <p>loot_tables / functions 属于服务端数据包，客户端的资源管理器只加载 assets，
     * 拿不到这些；单人下必须走整合服务器的资源管理器。
     */
    private static IResourceManager dataResourceManager() {
        try {
            MinecraftServer server = Minecraft.getInstance().getIntegratedServer();
            if (server != null) {
                IReloadableResourceManager manager = server.getResourceManager();
                if (manager != null) {
                    return manager;
                }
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

    private static boolean hasPackFile(Set<String> files, String ns, String type, String path,
                                       String[] roots) {
        if (path == null) {
            return false;
        }
        if (files.contains(packFileKey(ns, type, path))) {
            return true;
        }
        for (String root : roots) {
            if (path.startsWith(root + "/")) {
                return files.contains(packFileKey(ns, type, path.substring(root.length() + 1)));
            }
        }
        return false;
    }

    /**
     * 收集当前存档 + 全局 datapacks 目录里所有外部数据包的文件索引。
     * 只有真正放在数据包目录里的配方 / 战利品表 / 函数才算数据包物品；
     * 模组 jar 自带的 data 资源不参与，避免把模组内部数据误判成数据包。
     */
    private static Set<String> externalPackFiles() {
        Set<String> out = new HashSet<>();
        List<Path> dirs = new ArrayList<>();
        try {
            Path gameDir = io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform.gameDir();
            if (gameDir != null) {
                dirs.add(gameDir.resolve("datapacks"));
                Path saves = gameDir.resolve("saves");
                if (Files.isDirectory(saves)) {
                    try (Stream<Path> list = Files.list(saves)) {
                        list.forEach(save -> dirs.add(save.resolve("datapacks")));
                    } catch (Throwable ignored) {
                    }
                }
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
            for (ModInfo mod : ModList.get().getMods()) {
                Path root = sourceOf(mod);
                if (root != null && seen.add(root.toAbsolutePath())
                        && io.github.zgxhzhr.meowarchive.exporter.scan.NamespaceIndex
                                .isDatapackRoot(root)) {
                    scanExternalPack(root, out);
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
                    Enumeration<? extends ZipEntry> entries = zip.entries();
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
        String root = matchedRoot(rest, RECIPE_ROOTS);
        if (root != null && rest.endsWith(".json")) {
            String path = rest.substring(root.length() + 1);
            out.add(packFileKey(ns, "R", path.substring(0, path.length() - 5)));
            return;
        }
        root = matchedRoot(rest, LOOT_ROOTS);
        if (root != null && rest.endsWith(".json")) {
            out.add(packFileKey(ns, "L", rest.substring(root.length() + 1)));
            return;
        }
        root = matchedRoot(rest, FUNCTION_ROOTS);
        if (root != null && rest.endsWith(".mcfunction")) {
            out.add(packFileKey(ns, "F", rest.substring(root.length() + 1)));
        }
    }

    private static String matchedRoot(String rest, String[] roots) {
        for (String root : roots) {
            if (rest.startsWith(root + "/")) {
                return root;
            }
        }
        return null;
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
            IResourceManager manager = dataResourceManager();
            if (manager == null) {
                return;
            }
            Collection<ResourceLocation> found = manager.getAllResourceLocations("loot_tables",
                    name -> name.endsWith(".json"));
            for (ResourceLocation id : found) {
                String namespace = id.getNamespace();
                if (!hasPackFile(packFiles, namespace, "L", id.getPath(), LOOT_ROOTS)) {
                    continue;
                }
                if (!counts.containsKey(namespace)) {
                    counts.put(namespace, 0);
                }
                JsonObject json;
                try (IResource resource = manager.getResource(id);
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
                    walkPool(pool, namespace, byGive);
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描战利品表失败: {}", t.toString());
        }
    }

    private static void walkPool(JsonElement pool, String namespace,
            Map<String, Map<String, ItemStack>> byGive) {
        if (pool == null || !pool.isJsonObject()) {
            return;
        }
        JsonObject obj = pool.getAsJsonObject();
        if (obj.has("entries") && obj.get("entries").isJsonArray()) {
            for (JsonElement element : obj.getAsJsonArray("entries")) {
                walkEntry(element, namespace, byGive, 0);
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
    private static void walkEntry(JsonElement element, String namespace,
            Map<String, Map<String, ItemStack>> byGive, int depth) {
        if (element == null || !element.isJsonObject() || depth > 8) {
            return;
        }
        JsonObject entry = element.getAsJsonObject();
        String type = entry.has("type") ? entry.get("type").getAsString() : "";

        // 组合类型（alternatives / group / sequence）：children 里继续找
        if (entry.has("children") && entry.get("children").isJsonArray()) {
            for (JsonElement child : entry.getAsJsonArray("children")) {
                walkEntry(child, namespace, byGive, depth + 1);
            }
            return;
        }

        // 引用另一张战利品表：递归解析
        if ("minecraft:loot_table".equals(type) && entry.has("value")) {
            String ref = entry.get("value").getAsString();
            String refNamespace = ref.contains(":") ? ref.substring(0, ref.indexOf(':')) : "minecraft";
            String refPath = ref.contains(":") ? ref.substring(ref.indexOf(':') + 1) : ref;
            JsonObject nested = lootTableJson(refNamespace, refPath);
            if (nested != null && nested.has("pools")) {
                for (JsonElement pool : nested.getAsJsonArray("pools")) {
                    walkPool(pool, refNamespace, byGive);
                }
            }
            return;
        }

        if (!"minecraft:item".equals(type) || !entry.has("name")) {
            return;
        }
        ItemStack built = buildStack(entry);
        if (built != null) {
            putDedup(byGive, namespace, built);
        }
    }

    /** 基底物品 + functions → ItemStack；没有可还原的 NBT/名称时返回 null。 */
    private static ItemStack buildStack(JsonObject entry) {
        ItemStack stack;
        try {
            Item item = itemOf(entry.get("name").getAsString());
            if (item == null) {
                return null;
            }
            stack = new ItemStack(item);
        } catch (Throwable t) {
            return null;
        }
        NBTTagCompound tag = new NBTTagCompound();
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
                        NBTTagCompound parsed = JsonToNBT.getTagFromJson(f.get("tag").getAsString());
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
        if (displayName != null && !tag.hasKey("display")) {
            NBTTagCompound display = new NBTTagCompound();
            try {
                display.setTag("Name", JsonToNBT.getTagFromJson(displayName));
            } catch (Throwable ignored) {
                display.setString("Name", displayName);
            }
            tag.setTag("display", display);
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
        ResourceLocation key = stack.getItem().getRegistryName();
        String id = key == null ? "" : key.toString();
        NBTTagCompound tag = cleanTag(stack.getTag());
        if (tag == null) {
            return id + "{}";
        }
        String cmd = tag.hasKey("CustomModelData") ? tag.getTag("CustomModelData").toString() : "";
        if (!cmd.isEmpty()) {
            // 药水等还要带上 Potion，否则同 CMD 的不同药水会被合并
            String potion = tag.hasKey("Potion") ? tag.getString("Potion") : "";
            return id + "#cmd:" + cmd + (potion.isEmpty() ? "" : "#p:" + potion);
        }
        return id + "{" + tag + "}";
    }

    /** 按身份键去重：重复时保留 NBT 更完整的那份（字符串更长）。 */
    private static void putDedup(Map<String, Map<String, ItemStack>> byGive, String namespace,
            ItemStack stack) {
        Map<String, ItemStack> bucket = byGive.get(namespace);
        if (bucket == null) {
            bucket = new LinkedHashMap<>();
            byGive.put(namespace, bucket);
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
    private static JsonObject lootTableJson(String namespace, String path) {
        String key = namespace + ":" + path;
        if (CACHE.containsKey(key)) {
            return CACHE.get(key);
        }
        CACHE.put(key, null);
        try {
            IResourceManager manager = dataResourceManager();
            ResourceLocation location = new ResourceLocation(namespace, "loot_tables/" + path + ".json");
            try (IResource resource = manager.getResource(location);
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
            Map<String, Map<String, ItemStack>> byGive, Set<String> packFiles) {
        try {
            IResourceManager manager = dataResourceManager();
            if (manager == null) {
                return;
            }
            Collection<ResourceLocation> found = manager.getAllResourceLocations("functions",
                    name -> name.endsWith(".mcfunction"));
            for (ResourceLocation id : found) {
                String namespace = id.getNamespace();
                if (!hasPackFile(packFiles, namespace, "F", id.getPath(), FUNCTION_ROOTS)) {
                    continue;
                }
                if (!counts.containsKey(namespace)) {
                    counts.put(namespace, 0);
                }
                List<String> lines = new ArrayList<>();
                try (IResource resource = manager.getResource(id);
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
                    scanCommand(line, namespace, byGive);
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描函数失败: {}", t.toString());
        }
    }

    /** 识别 give &lt;target&gt; &lt;item&gt;{nbt}、item replace ... with &lt;item&gt;{nbt} 与 summon 里的 Item 子标签。 */
    private static void scanCommand(String line, String namespace,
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
                    NBTTagCompound tag = JsonToNBT.getTagFromJson(nbtText);
                    if (tag != null && tag.hasKey("Item")) {
                        NBTTagCompound itemTag = tag.getCompound("Item");
                        String itemId = itemTag.getString("id");
                        if (!itemId.isEmpty()) {
                            Item item = itemOf(itemId);
                            if (item != null) {
                                ItemStack stack = new ItemStack(item);
                                if (itemTag.hasKey("tag")) {
                                    stack.setTag(itemTag.getCompound("tag"));
                                }
                                if (stack.getTag() != null && !stack.getTag().isEmpty()) {
                                    putDedup(byGive, namespace, stack);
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
            Item registered = itemOf(id);
            if (registered == null) {
                return;
            }
            stack = new ItemStack(registered);
            NBTTagCompound tag = JsonToNBT.getTagFromJson(nbtText);
            if (tag == null || tag.isEmpty()) {
                return;
            }
            stack.setTag(tag);
        } catch (Throwable t) {
            return;
        }
        putDedup(byGive, namespace, stack);
    }

    /** 按注册名取物品；不存在或为空气时返回 null。 */
    private static Item itemOf(String id) {
        try {
            Item item = ForgeRegistries.ITEMS.getValue(new ResourceLocation(id));
            if (item == null || item == Items.AIR) {
                return null;
            }
            return item;
        } catch (Throwable t) {
            return null;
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
        Set<String> packFiles = externalPackFiles();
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
                    ResourceLocation recipeId = null;
                    try {
                        recipeId = recipe.getId();
                    } catch (Throwable ignored) {
                        // 个别动态配方没有 id
                    }
                    if (recipeId == null || !hasPackFile(packFiles, recipeId.getNamespace(), "R",
                            recipeId.getPath(), RECIPE_ROOTS)) {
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
        // 第二个来源：数据包常用 loot_tables 定义物品（铁剑 + set_nbt），这类没有配方
        collectLootTables(counts, byGive, packFiles);
        // 第三个来源：functions 里的 /give、/item replace（武器包常见做法）
        collectFunctions(counts, byGive, packFiles);
        // 兜底：配方还没同步到客户端时，至少把 data/<ns>/recipes 里的命名空间列出来
        for (String namespace : namespacesFromResources(packFiles)) {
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

    /** 去掉与默认物品等价的空标记（Damage:0、RepairCost:0），避免 give 里出现多余 NBT。 */
    private static NBTTagCompound cleanTag(NBTTagCompound tag) {
        if (tag == null) {
            return null;
        }
        NBTTagCompound copy = tag.copy();
        if (copy.hasKey("Damage") && copy.getInt("Damage") == 0) {
            copy.removeTag("Damage");
        }
        if (copy.hasKey("RepairCost") && copy.getInt("RepairCost") == 0) {
            copy.removeTag("RepairCost");
        }
        return copy.isEmpty() ? null : copy;
    }

    /** 收集该命名空间下所有带 NBT 的产出入 ItemStack（按 /give 写法去重）。 */
    public static List<ItemStack> collect(String namespace) {
        List<ItemStack> list = snapshot().items.get(namespace);
        return list == null ? Collections.<ItemStack>emptyList() : list;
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

    /** 由客户端 tick 每帧驱动：当前没有任务在跑就启动队列里的下一个。 */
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
            // 数据包物品没有可查的翻译键：同一个显示名分别按 zh_cn / en_us 解析
            String[] names = RegistryScanner.localizedDisplayName(stack::getDisplayName);
            if (!names[0].isEmpty() || !names[1].isEmpty()) {
                target.nameZh = names[0];
                target.nameEn = names[1];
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
    public static String giveName(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "";
        }
        ResourceLocation id = stack.getItem().getRegistryName();
        String base = id == null ? "minecraft:air" : id.toString();
        NBTTagCompound tag = stack.getTag();
        return tag == null ? base : base + tag.toString();
    }

    /**
     * 兜底：只统计外部数据包里带 recipes 的命名空间，避免模组 jar 自带 data 混进来。
     */
    private static Set<String> namespacesFromResources(Set<String> packFiles) {
        Set<String> out = new LinkedHashSet<>();
        for (String key : packFiles) {
            if (key.contains("|R|")) {
                out.add(key.substring(0, key.indexOf('|')));
            }
        }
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
