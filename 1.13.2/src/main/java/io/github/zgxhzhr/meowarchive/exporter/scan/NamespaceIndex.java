package io.github.zgxhzhr.meowarchive.exporter.scan;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.moddiscovery.ModInfo;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 命名空间 → 归属方（模组 / 数据包）的反查索引（旧版 Java 8 兼容实现）。
 *
 * <p>1.7.10 / 1.8.9 / 1.12.2 的结构模板放在 {@code assets/<ns>/structures/*.nbt}，
 * 数据包型内容放在 {@code data/<ns>/...}；这里两种路径都扫，用来给来源列表标注
 * 内容类型（结构 / 群系 / 维度）与提供方（模组 / 数据包）。
 */
public final class NamespaceIndex {
    /** 属于加载器 / 原版的公共命名空间，不参与归属反查。 */
    private static final String[] RESERVED = {
            "minecraft", "forge", "fml", "java", "mcp", "neoforge", "fabric", "c"
    };

    /** 命名空间归属方：key 用于归并同一来源的命名空间，name 用于界面显示。 */
    public static final class Owner {
        public final String key;
        public final String name;

        public Owner(String key, String name) {
            this.key = key;
            this.name = name;
        }
    }

    private static Map<String, Owner> owners;
    private static Set<String> scannedNamespaces;
    private static Map<String, Owner> packOwners;

    /** 内容类型位标记：用于标明这个模组 / 数据包到底提供了哪些内容。 */
    public static final int KIND_STRUCTURE = 1;
    public static final int KIND_BIOME = 2;
    public static final int KIND_DIMENSION = 4;
    /** 命名空间 → 模组包内实际存在的内容类型（结构 / 群系 / 维度）。 */
    private static final Map<String, Integer> MOD_KINDS = new HashMap<String, Integer>();
    /** 命名空间 → 外部数据包内实际存在的内容类型。 */
    private static final Map<String, Integer> PACK_KINDS = new HashMap<String, Integer>();

    private NamespaceIndex() {
    }

    /** 该命名空间在模组 jar / 目录里实际提供的内容类型位掩码。 */
    public static synchronized int modKinds(String namespace) {
        index();
        return namespace == null ? 0
                : getInt(MOD_KINDS, namespace.toLowerCase(Locale.ROOT));
    }

    /** 该命名空间在外部数据包里实际提供的内容类型位掩码。 */
    public static synchronized int packKinds(String namespace) {
        index();
        return namespace == null ? 0
                : getInt(PACK_KINDS, namespace.toLowerCase(Locale.ROOT));
    }

    private static int getInt(Map<String, Integer> map, String key) {
        Integer value = map.get(key);
        return value == null ? 0 : value.intValue();
    }

    private static void mergeKind(Map<String, Integer> map, String key, int kind) {
        if (kind == 0 || key == null || key.isEmpty()) {
            return;
        }
        int old = getInt(map, key);
        map.put(key, old | kind);
    }

    public static boolean isPackOwner(Owner owner) {
        return owner != null && owner.key != null && owner.key.startsWith("pack:");
    }

    /**
     * 该路径是否是「数据包型模组」：jar / 目录根有 pack.mcmeta、有 data/，但没有 assets/ 与业务类。
     */
    public static boolean isDatapackRoot(Path root) {
        if (root == null) {
            return false;
        }
        try {
            if (Files.isDirectory(root)) {
                if (!Files.isRegularFile(root.resolve("pack.mcmeta"))) {
                    return false;
                }
                if (Files.isDirectory(root.resolve("assets"))) {
                    return false;
                }
                return Files.isDirectory(root.resolve("data"));
            }
            if (!Files.isRegularFile(root)) {
                return false;
            }
            ZipFile zip = new ZipFile(root.toFile());
            try {
                if (zip.getEntry("pack.mcmeta") == null) {
                    return false;
                }
                boolean hasData = false;
                boolean hasAssets = false;
                boolean hasRealClass = false;
                java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String name = entry.getName();
                    if (name.startsWith("data/")) {
                        hasData = true;
                    } else if (name.startsWith("assets/")) {
                        hasAssets = true;
                    } else if (name.endsWith(".class") && !name.startsWith("com/modrinth/")) {
                        hasRealClass = true;
                    }
                }
                return hasData && !hasAssets && !hasRealClass;
            } finally {
                zip.close();
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 根据 data/ 下相对命名空间之后的路径判断内容类型。 */
    private static int dataKind(String rest) {
        if (rest == null) {
            return 0;
        }
        if (rest.startsWith("worldgen/biome/") || rest.startsWith("worldgen/biomes/")
                || rest.startsWith("biomes/")) {
            return KIND_BIOME;
        }
        if (rest.startsWith("dimension/") || rest.startsWith("dimensions/")
                || rest.startsWith("worldgen/dimension_type/")) {
            return KIND_DIMENSION;
        }
        if (rest.startsWith("structure/") || rest.startsWith("structures/")
                || rest.startsWith("worldgen/structure/") || rest.startsWith("worldgen/structures/")
                || rest.startsWith("worldgen/structure_set/")
                || rest.startsWith("worldgen/template_pool/")) {
            return KIND_STRUCTURE;
        }
        return 0;
    }

    /** 旧版结构模板路径：assets/&lt;ns&gt;/structures/*.nbt。 */
    private static int assetKind(String rest) {
        if (rest == null) {
            return 0;
        }
        if (rest.startsWith("structures/") || rest.startsWith("structure/")) {
            return KIND_STRUCTURE;
        }
        return 0;
    }

    /** 该命名空间归属的模组 / 数据包；判断不出来时返回 null。 */
    public static synchronized Owner owner(String namespace) {
        if (namespace == null || namespace.isEmpty()) {
            return null;
        }
        String key = namespace.toLowerCase(Locale.ROOT);
        index();
        if (packOwners.containsKey(key)) {
            return packOwners.get(key);
        }
        ClientPlatform.NamespaceOwner base = ClientPlatform.namespaceOwner(key);
        if (base != null) {
            return new Owner(base.key, base.name);
        }
        return owners.get(key);
    }

    /** 界面上显示的归属名：模组名 / 数据包名；都没有时退回命名空间本身。 */
    public static String displayName(String namespace) {
        Owner owner = owner(namespace);
        return owner == null ? namespace : owner.name;
    }

    /**
     * 索引里出现过的全部命名空间（含只在 assets/data 里加了结构或数据的内容）。
     * 只返回真实扫描到的命名空间，模组 id 不算。
     */
    public static synchronized Set<String> knownNamespaces() {
        index();
        return new HashSet<String>(scannedNamespaces);
    }

    private static Map<String, Owner> index() {
        if (owners != null) {
            return owners;
        }
        owners = new HashMap<String, Owner>();
        packOwners = new HashMap<String, Owner>();
        scannedNamespaces = new HashSet<String>();
        MOD_KINDS.clear();
        PACK_KINDS.clear();
        try {
            buildModIndex();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("建立命名空间索引失败: {}", t.toString());
        }
        try {
            buildPackIndex();
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描数据包失败: {}", t.toString());
        }
        return owners;
    }

    private static void buildModIndex() {
        List<ModInfo> mods = new ArrayList<ModInfo>();
        try {
            mods.addAll(ModList.get().getMods());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("读取模组列表失败: {}", t.toString());
        }
        Map<String, Boolean> seenRoots = new LinkedHashMap<String, Boolean>();
        for (ModInfo mod : mods) {
            if (mod == null) {
                continue;
            }
            Path root = null;
            try {
                if (mod.getOwningFile() != null && mod.getOwningFile().getFile() != null) {
                    root = mod.getOwningFile().getFile().getFilePath();
                }
            } catch (Throwable ignored) {
            }
            if (root == null) {
                continue;
            }
            String abs = root.toAbsolutePath().toString();
            if (seenRoots.containsKey(abs)) {
                continue;
            }
            seenRoots.put(abs, Boolean.TRUE);
            if (isDatapackRoot(root)) {
                // 放在 mods 目录里的数据包包装 jar：按数据包归属
                String name = mod.getModId() == null || mod.getModId().isEmpty()
                        ? root.getFileName() == null ? abs : root.getFileName().toString()
                        : mod.getModId();
                scanPackRoot(root, new Owner("pack:" + abs, name));
            } else {
                scanModRoot(root);
            }
        }
    }

    /** 扫描数据包型模组 jar / 目录：命名空间归入数据包 owner，内容类型记进 PACK_KINDS。 */
    private static void scanPackRoot(Path root, Owner packOwner) {
        if (Files.isDirectory(root)) {
            Path data = root.resolve("data");
            if (!Files.isDirectory(data)) {
                return;
            }
            try {
                Stream<Path> children = Files.list(data);
                try {
                    children.forEach(child -> {
                        if (Files.isDirectory(child) && child.getFileName() != null) {
                            addPackNamespace(child.getFileName().toString(), packOwner);
                        }
                    });
                } finally {
                    children.close();
                }
            } catch (Throwable e) {
                ExporterLog.LOG.debug("扫描数据包模组目录失败 {}: {}", root, e.toString());
            }
            scanDataDir(data, true);
            return;
        }
        try {
            ZipFile zip = new ZipFile(root.toFile());
            try {
                java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (!name.startsWith("data/") || entry.isDirectory()) {
                        continue;
                    }
                    int end = name.indexOf('/', 5);
                    if (end > 5) {
                        addPackNamespace(name.substring(5, end), packOwner);
                    }
                    scanPackDataEntry(name);
                }
            } finally {
                zip.close();
            }
        } catch (Throwable e) {
            ExporterLog.LOG.debug("扫描数据包模组失败 {}: {}", root, e.toString());
        }
    }

    private static void scanDataDir(Path dataDir, boolean pack) {
        if (!Files.isDirectory(dataDir)) {
            return;
        }
        try {
            Stream<Path> walk = Files.walk(dataDir, 7);
            try {
                walk.filter(Files::isRegularFile).forEach(file -> {
                    Path rel = dataDir.relativize(file);
                    if (rel.getNameCount() < 3) {
                        return;
                    }
                    String ns = rel.getName(0).toString();
                    String rest = rel.subpath(1, rel.getNameCount()).toString().replace('\\', '/');
                    int kind = dataKind(rest);
                    if (kind == 0) {
                        return;
                    }
                    if (pack) {
                        mergeKind(PACK_KINDS, ns.toLowerCase(Locale.ROOT), kind);
                    } else {
                        mergeKind(MOD_KINDS, ns.toLowerCase(Locale.ROOT), kind);
                    }
                });
            } finally {
                walk.close();
            }
        } catch (Throwable e) {
            ExporterLog.LOG.debug("扫描内容类型失败 {}: {}", dataDir, e.toString());
        }
    }

    private static void scanPackDataEntry(String name) {
        if (!name.startsWith("data/") || name.endsWith("/")) {
            return;
        }
        String tail = name.substring(5);
        int slash = tail.indexOf('/');
        if (slash <= 0 || slash >= tail.length() - 1) {
            return;
        }
        int kind = dataKind(tail.substring(slash + 1));
        mergeKind(PACK_KINDS, tail.substring(0, slash).toLowerCase(Locale.ROOT), kind);
    }

    private static void scanModDataEntry(String name) {
        if (!name.startsWith("data/")) {
            return;
        }
        String tail = name.substring(5);
        int slash = tail.indexOf('/');
        if (slash <= 0 || slash >= tail.length() - 1) {
            return;
        }
        int kind = dataKind(tail.substring(slash + 1));
        mergeKind(MOD_KINDS, tail.substring(0, slash).toLowerCase(Locale.ROOT), kind);
    }

    /** 从模组 jar / 目录反查它注册过的命名空间（assets 与 data 两个顶层目录）。 */
    private static void scanModRoot(Path root) {
        if (Files.isDirectory(root)) {
            for (String top : new String[]{"assets", "data"}) {
                Path dir = root.resolve(top);
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                try {
                    Stream<Path> children = Files.list(dir);
                    try {
                        children.forEach(child -> {
                            if (Files.isDirectory(child) && child.getFileName() != null) {
                                addModNamespace(child.getFileName().toString());
                            }
                        });
                    } finally {
                        children.close();
                    }
                } catch (Throwable e) {
                    ExporterLog.LOG.debug("扫描模组目录失败 {}: {}", root, e.toString());
                }
                if ("data".equals(top)) {
                    scanDataDir(dir, false);
                } else {
                    scanAssetDir(dir);
                }
            }
            return;
        }
        if (!Files.isRegularFile(root)) {
            return;
        }
        try {
            ZipFile zip = new ZipFile(root.toFile());
            try {
                java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    for (String top : new String[]{"assets", "data"}) {
                        if (!name.startsWith(top + "/")) {
                            continue;
                        }
                        int end = name.indexOf('/', top.length() + 1);
                        if (end > top.length() + 1) {
                            String ns = name.substring(top.length() + 1, end);
                            addModNamespace(ns);
                            String rest = name.substring(end + 1);
                            if ("assets".equals(top)) {
                                int kind = assetKind(rest);
                                mergeKind(MOD_KINDS, ns.toLowerCase(Locale.ROOT), kind);
                            } else {
                                mergeKind(MOD_KINDS, ns.toLowerCase(Locale.ROOT), dataKind(rest));
                            }
                        }
                    }
                    scanModDataEntry(name);
                }
            } finally {
                zip.close();
            }
        } catch (Throwable e) {
            ExporterLog.LOG.debug("扫描模组包失败 {}: {}", root, e.toString());
        }
    }

    /** 目录形式的 assets/&lt;ns&gt;/structures 扫描。 */
    private static void scanAssetDir(Path assetsDir) {
        if (!Files.isDirectory(assetsDir)) {
            return;
        }
        try {
            Stream<Path> walk = Files.walk(assetsDir, 5);
            try {
                walk.filter(Files::isRegularFile).forEach(file -> {
                    Path rel = assetsDir.relativize(file);
                    if (rel.getNameCount() < 3) {
                        return;
                    }
                    String ns = rel.getName(0).toString();
                    String rest = rel.subpath(1, rel.getNameCount()).toString().replace('\\', '/');
                    mergeKind(MOD_KINDS, ns.toLowerCase(Locale.ROOT), assetKind(rest));
                });
            } finally {
                walk.close();
            }
        } catch (Throwable e) {
            ExporterLog.LOG.debug("扫描结构模板目录失败 {}: {}", assetsDir, e.toString());
        }
    }

    private static void addModNamespace(String namespace) {
        if (namespace == null || isReserved(namespace)) {
            return;
        }
        String key = namespace.toLowerCase(Locale.ROOT);
        scannedNamespaces.add(key);
        if (!owners.containsKey(key)) {
            ClientPlatform.NamespaceOwner base = ClientPlatform.namespaceOwner(key);
            if (base != null) {
                owners.put(key, new Owner(base.key, base.name));
            } else {
                owners.put(key, new Owner("ns:" + key, key));
            }
        }
    }

    private static void addPackNamespace(String namespace, Owner owner) {
        if (namespace == null || isReserved(namespace)) {
            return;
        }
        String key = namespace.toLowerCase(Locale.ROOT);
        scannedNamespaces.add(key);
        packOwners.put(key, owner);
    }

    private static boolean isReserved(String namespace) {
        String key = namespace.toLowerCase(Locale.ROOT);
        for (String reserved : RESERVED) {
            if (reserved.equals(key)) {
                return true;
            }
        }
        return false;
    }

    /** 数据包：内容放在 datapacks 目录里的模组，界面显示数据包名。 */
    private static void buildPackIndex() {
        Path gameDir = ClientPlatform.gameDir();
        if (gameDir == null) {
            return;
        }
        scanPackDir(gameDir.resolve("datapacks"));
        Path saves = gameDir.resolve("saves");
        if (Files.isDirectory(saves)) {
            try {
                Stream<Path> worlds = Files.list(saves);
                try {
                    worlds.filter(Files::isDirectory).forEach(world -> scanPackDir(world.resolve("datapacks")));
                } finally {
                    worlds.close();
                }
            } catch (Throwable e) {
                ExporterLog.LOG.debug("扫描存档数据包失败: {}", e.toString());
            }
        }
    }

    private static void scanPackDir(Path dir) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try {
            Stream<Path> packs = Files.list(dir);
            try {
                packs.forEach(pack -> scanPack(pack));
            } finally {
                packs.close();
            }
        } catch (Throwable e) {
            ExporterLog.LOG.debug("读取数据包目录失败 {}: {}", dir, e.toString());
        }
    }

    private static void scanPack(Path pack) {
        String name = pack.getFileName() == null ? "" : pack.getFileName().toString();
        try {
            String title;
            List<String> namespaces = new ArrayList<String>();
            if (Files.isDirectory(pack)) {
                title = readPackDescription(pack.resolve("pack.mcmeta"), null, null, name);
                Path data = pack.resolve("data");
                if (Files.isDirectory(data)) {
                    try {
                        Stream<Path> children = Files.list(data);
                        try {
                            children.filter(Files::isDirectory).forEach(child -> {
                                if (child.getFileName() != null) {
                                    namespaces.add(child.getFileName().toString());
                                }
                            });
                        } finally {
                            children.close();
                        }
                    } catch (Throwable ignored) {
                    }
                    scanDataDir(data, true);
                }
            } else {
                ZipFile zip = new ZipFile(pack.toFile());
                try {
                    title = readPackDescription(null, zip, zip.getEntry("pack.mcmeta"), name);
                    java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        String entry = entries.nextElement().getName();
                        if (!entry.startsWith("data/")) {
                            continue;
                        }
                        int end = entry.indexOf('/', 5);
                        if (end > 5) {
                            namespaces.add(entry.substring(5, end));
                        }
                        scanPackDataEntry(entry);
                    }
                } finally {
                    zip.close();
                }
            }
            if (namespaces.isEmpty()) {
                return;
            }
            Owner owner = new Owner("pack:" + pack.toAbsolutePath(), title);
            for (String namespace : namespaces) {
                addPackNamespace(namespace, owner);
            }
        } catch (Throwable e) {
            ExporterLog.LOG.debug("读取数据包失败 {}: {}", pack, e.toString());
        }
    }

    /** 数据包名取 pack.mcmeta 的 description；解析不出来时退回文件名。 */
    private static String readPackDescription(Path metaFile, ZipFile zip, ZipEntry entry, String fallback) {
        try {
            if (metaFile != null && Files.isRegularFile(metaFile)) {
                return parseDescription(new String(Files.readAllBytes(metaFile), StandardCharsets.UTF_8), fallback);
            }
            if (zip != null && entry != null) {
                InputStream in = zip.getInputStream(entry);
                try {
                    byte[] buffer = new byte[4096];
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        out.write(buffer, 0, read);
                    }
                    return parseDescription(new String(out.toByteArray(), StandardCharsets.UTF_8), fallback);
                } finally {
                    in.close();
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static final Pattern DESCRIPTION = Pattern.compile(
            "\"description\"\\s*:\\s*\"([^\"]+)\"|\"description\"\\s*:\\s*\\{[^}]*\"text\"\\s*:\\s*\"([^\"]+)\"");

    private static String parseDescription(String json, String fallback) {
        if (json == null || json.isEmpty()) {
            return fallback;
        }
        Matcher matcher = DESCRIPTION.matcher(json);
        if (matcher.find()) {
            String value = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            if (value != null && !value.trim().isEmpty()) {
                return value.replaceAll("§.", "").trim();
            }
        }
        return fallback;
    }
}
