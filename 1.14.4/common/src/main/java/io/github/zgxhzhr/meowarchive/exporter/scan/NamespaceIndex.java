package io.github.zgxhzhr.meowarchive.exporter.scan;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;

import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 命名空间 → 归属方（模组 / 数据包）的反查索引。
 *
 * <p>注册名里的命名空间常常和模组 id 对不上：一个模组可以注册多个命名空间，
 * 一个 jar 里还可以打包多个模组模块（Jaffas 就是 5 个模块共用一个 jar），
 * 也有模组用 {@code c}、{@code malilib} 这类看不出归属的命名空间，还有内容是通过
 * 数据包塞进来的。归属以「模组源文件」为单位，先按 modId 匹配，再从
 * {@code assets/<ns>}、{@code data/<ns>} 反查，最后查世界数据包。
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
    /** 从 {@code assets/}、{@code data/} 或数据包里真正扫到的命名空间，不含模组 id。 */
    private static java.util.Set<String> scannedNamespaces;

    /** 内容类型位标记：用于标明这个模组 / 数据包到底提供了哪些内容。 */
    public static final int KIND_STRUCTURE = 1;
    public static final int KIND_BIOME = 2;
    public static final int KIND_DIMENSION = 4;
    /** 命名空间 → 模组包内实际存在的内容类型（结构 / 群系 / 维度）。 */
    private static final Map<String, Integer> MOD_KINDS = new HashMap<>();
    /** 命名空间 → 外部数据包内实际存在的内容类型（模组命名空间被数据包追加内容时两者都有）。 */
    private static final Map<String, Integer> PACK_KINDS = new HashMap<>();

    private NamespaceIndex() {
    }

    /** 该命名空间在模组 jar / 目录里实际提供的内容类型位掩码。 */
    public static synchronized int modKinds(String namespace) {
        index();
        return namespace == null ? 0
                : MOD_KINDS.getOrDefault(namespace.toLowerCase(Locale.ROOT), 0);
    }

    /** 该命名空间在外部数据包里实际提供的内容类型位掩码。 */
    public static synchronized int packKinds(String namespace) {
        index();
        return namespace == null ? 0
                : PACK_KINDS.getOrDefault(namespace.toLowerCase(Locale.ROOT), 0);
    }

    public static boolean isPackOwner(Owner owner) {
        return owner != null && owner.key != null && owner.key.startsWith("pack:");
    }

    /**
     * 该路径是否是「数据包型模组」：Modrinth 等处会把纯数据包套一层 mod 元数据放进 mods 目录，
     * jar 根目录有 pack.mcmeta、有 data/ 内容，但没有 assets/ 和模组业务类（只有包装类）。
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
            try (ZipFile zip = new ZipFile(root.toFile())) {
                if (zip.getEntry("pack.mcmeta") == null) {
                    return false;
                }
                boolean hasData = false;
                boolean hasAssets = false;
                boolean hasRealClass = false;
                java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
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
        if (rest.startsWith("worldgen/biome/") || rest.startsWith("worldgen/biomes/")) {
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

    private static void recordModKind(Map<String, Owner> out, Owner owner, String ns, int kind) {
        if (kind == 0 || ns == null || ns.isEmpty()) {
            return;
        }
        Owner cur = out.get(ns.toLowerCase(Locale.ROOT));
        if (cur != owner) {
            return;
        }
        MOD_KINDS.merge(ns.toLowerCase(Locale.ROOT), kind, (a, b) -> a | b);
    }

    private static void recordPackKind(String ns, int kind) {
        if (kind == 0 || ns == null || ns.isEmpty()) {
            return;
        }
        PACK_KINDS.merge(ns.toLowerCase(Locale.ROOT), kind, (a, b) -> a | b);
    }

    /** 扫描 zip 里一条 data/ 资源路径，记录它属于哪个命名空间的哪类内容。 */
    private static void scanModDataEntry(Map<String, Owner> out, Owner owner, String name) {
        if (!name.startsWith("data/")) {
            return;
        }
        String tail = name.substring(5);
        int slash = tail.indexOf('/');
        if (slash <= 0 || slash >= tail.length() - 1) {
            return;
        }
        String ns = tail.substring(0, slash);
        int kind = dataKind(tail.substring(slash + 1));
        recordModKind(out, owner, ns, kind);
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
        recordPackKind(tail.substring(0, slash), dataKind(tail.substring(slash + 1)));
    }

    /** 目录形式的模组 / 数据包：遍历 data/ 下的文件识别结构、群系、维度。 */
    private static void scanDataDir(Path dataDir, Map<String, Owner> out, Owner owner, boolean pack) {
        if (!Files.isDirectory(dataDir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dataDir, 7)) {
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
                    recordPackKind(ns, kind);
                } else {
                    recordModKind(out, owner, ns, kind);
                }
            });
        } catch (Throwable e) {
            ExporterLog.LOG.debug("扫描内容类型失败 {}: {}", dataDir, e.toString());
        }
    }

    /** 该命名空间归属的模组 / 数据包；判断不出来时返回 null。 */
    public static synchronized Owner owner(String namespace) {
        if (namespace == null || namespace.isEmpty()) {
            return null;
        }
        return index().get(namespace.toLowerCase(Locale.ROOT));
    }

    /** 界面上显示的归属名：模组名 / 数据包名；都没有时退回命名空间本身。 */
    public static String displayName(String namespace) {
        Owner owner = owner(namespace);
        return owner == null ? namespace : owner.name;
    }

    /**
     * 索引里出现过的全部命名空间（含只在 data/ 里加了配方、标签的数据包型模组，
     * 它们的命名空间不在注册表里，只靠注册表扫不出来）。
     *
     * <p>只返回真实扫描到的命名空间，模组 id 不算：像 {@code mixinextras} 这类库模组
     * 只有 id 没有资源，混进来会被当成一个可选命名空间显示。
     */
    public static synchronized java.util.Set<String> knownNamespaces() {
        index();
        return new java.util.HashSet<>(scannedNamespaces);
    }

    private static Map<String, Owner> index() {
        if (owners != null) {
            return owners;
        }
        Map<String, Owner> out = new HashMap<>();
        java.util.Set<String> scanned = new java.util.HashSet<>();
        MOD_KINDS.clear();
        PACK_KINDS.clear();
        try {
            buildModIndex(out, scanned);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("建立命名空间索引失败: {}", t.toString());
        }
        try {
            buildPackIndex(out, scanned);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("扫描数据包失败: {}", t.toString());
        }
        owners = out;
        scannedNamespaces = scanned;
        return out;
    }

    /**
     * 只有真实文件系统上的文件 / 目录能用来区分模组。Fabric 对 jar 模组返回的根路径
     * 是 jar 内部文件系统的 {@code /}，所有模组相同，必须排除。
     */
    private static boolean isRealPath(java.nio.file.Path path) {
        try {
            return path != null
                    && path.getFileSystem() == java.nio.file.FileSystems.getDefault()
                    && (Files.isRegularFile(path) || Files.isDirectory(path));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void buildModIndex(Map<String, Owner> out, java.util.Set<String> scanned) {
        List<String> modIds = new ArrayList<>();
        try {
            modIds.addAll(Services.PLATFORM.loadedModIds());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("读取模组列表失败: {}", t.toString());
        }
        Map<String, List<Path>> sources;
        try {
            sources = Services.PLATFORM.modSourcePaths();
        } catch (Throwable t) {
            sources = Collections.emptyMap();
        }
        // 一个 jar 里的多个模组模块共用一个归属方：按第一个根路径归并
        Map<String, List<String>> modIdsByKey = new LinkedHashMap<>();
        Map<String, List<Path>> rootsByKey = new LinkedHashMap<>();
        for (String modId : modIds) {
            if (modId == null || modId.isEmpty()) {
                continue;
            }
            List<Path> roots = new ArrayList<>();
            List<Path> raw = sources.get(modId);
            if (raw != null) {
                for (Path path : raw) {
                    if (isRealPath(path) && !roots.contains(path)) {
                        roots.add(path);
                    }
                }
            }
            String key = roots.isEmpty()
                    ? "mod:" + modId.toLowerCase(Locale.ROOT)
                    : "src:" + roots.get(0).toAbsolutePath();
            List<String> ids = modIdsByKey.get(key);
            if (ids == null) {
                ids = new ArrayList<>();
                modIdsByKey.put(key, ids);
            }
            ids.add(modId);
            List<Path> grouped = rootsByKey.get(key);
            if (grouped == null) {
                grouped = new ArrayList<>();
                rootsByKey.put(key, grouped);
            }
            grouped.addAll(roots);
        }
        Map<String, Owner> ownerByKey = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : modIdsByKey.entrySet()) {
            Owner owner = new Owner(entry.getKey(), groupName(entry.getValue()));
            ownerByKey.put(entry.getKey(), owner);
            for (String modId : entry.getValue()) {
                out.put(modId.toLowerCase(Locale.ROOT), owner);
            }
        }
        for (Map.Entry<String, List<Path>> entry : rootsByKey.entrySet()) {
            Owner owner = ownerByKey.get(entry.getKey());
            for (Path root : entry.getValue()) {
                if (isDatapackRoot(root)) {
                    // 放在 mods 目录里的数据包包装 jar：按数据包归属，不按模组
                    Owner packOwner = new Owner("pack:" + root.toAbsolutePath(),
                            owner == null || owner.name == null || owner.name.trim().isEmpty()
                                    ? root.getFileName().toString() : owner.name);
                    scanPackOnlyRoot(root, packOwner, out, scanned);
                } else {
                    scanModRoot(root, owner, out, scanned);
                }
            }
        }
    }

    /** 扫描数据包型模组 jar / 目录：命名空间归入数据包 owner，内容类型记进 PACK_KINDS。 */
    private static void scanPackOnlyRoot(Path root, Owner packOwner, Map<String, Owner> out,
            java.util.Set<String> scanned) {
        if (Files.isDirectory(root)) {
            Path data = root.resolve("data");
            if (!Files.isDirectory(data)) {
                return;
            }
            try (Stream<Path> children = Files.list(data)) {
                children.filter(Files::isDirectory)
                        .forEach(child -> addNamespace(out, scanned, child.getFileName().toString(), packOwner));
            } catch (Throwable e) {
                ExporterLog.LOG.debug("扫描数据包模组目录失败 {}: {}", root, e.toString());
            }
            scanDataDir(data, out, packOwner, true);
            return;
        }
        try (ZipFile zip = new ZipFile(root.toFile())) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("data/") || entry.isDirectory()) {
                    continue;
                }
                int end = name.indexOf('/', 5);
                if (end > 5) {
                    addNamespace(out, scanned, name.substring(5, end), packOwner);
                }
                scanPackDataEntry(name);
            }
        } catch (Throwable e) {
            ExporterLog.LOG.debug("扫描数据包模组失败 {}: {}", root, e.toString());
        }
    }

    /**
     * 一组同源模组模块的显示名：优先选 modId 与文件名对得上的那个模块
     * （jaffas_0.7.3.jar → modId jaffas），否则取最短 modId 的主模块。
     */
    private static String groupName(List<String> modIds) {
        String jarBase = "";
        try {
            Map<String, List<Path>> sources = Services.PLATFORM.modSourcePaths();
            for (String modId : modIds) {
                List<Path> roots = sources.get(modId);
                if (roots != null && !roots.isEmpty() && roots.get(0).getFileName() != null) {
                    jarBase = normalize(roots.get(0).getFileName().toString());
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        String best = null;
        int bestLen = -1;
        if (!jarBase.isEmpty()) {
            for (String modId : modIds) {
                String norm = normalize(modId);
                if (!norm.isEmpty() && jarBase.startsWith(norm) && norm.length() > bestLen) {
                    best = modId;
                    bestLen = norm.length();
                }
            }
        }
        if (best == null) {
            for (String modId : modIds) {
                if (best == null || modId.length() < best.length()) {
                    best = modId;
                }
            }
        }
        if (best != null) {
            try {
                String name = Services.PLATFORM.modName(best);
                if (name != null && !name.trim().isEmpty()) {
                    return name;
                }
            } catch (Throwable ignored) {
            }
            return best;
        }
        return modIds.isEmpty() ? "未知模组" : modIds.get(0);
    }

    /** 转小写并只留下字母数字，便于把 "jaffas_0.7.3.jar" 和 "jaffas-power" 对上。 */
    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (char c : value.toLowerCase(Locale.ROOT).toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 从模组 jar / 目录反查它注册过的命名空间（assets 与 data 两个顶层目录）。 */
    private static void scanModRoot(Path root, Owner owner, Map<String, Owner> out,
            java.util.Set<String> scanned) {
        for (String top : new String[]{"assets", "data"}) {
            Path dir = root.resolve(top);
            if (Files.isDirectory(dir)) {
                try (Stream<Path> children = Files.list(dir)) {
                    children.filter(Files::isDirectory)
                            .forEach(child -> addNamespace(out, scanned,
                                    child.getFileName().toString(), owner));
                } catch (Throwable e) {
                    ExporterLog.LOG.debug("扫描模组目录失败 {}: {}", root, e.toString());
                }
                if (top.equals("data")) {
                    scanDataDir(dir, out, owner, false);
                }
            }
            if (!Files.isRegularFile(root)) {
                continue;
            }
            try (ZipFile zip = new ZipFile(root.toFile())) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (!name.startsWith(top + "/")) {
                        continue;
                    }
                    int end = name.indexOf('/', top.length() + 1);
                    if (end > top.length() + 1) {
                        addNamespace(out, scanned, name.substring(top.length() + 1, end), owner);
                    }
                    if (top.equals("data")) {
                        scanModDataEntry(out, owner, name);
                    }
                }
            } catch (Throwable e) {
                ExporterLog.LOG.debug("扫描模组包失败 {}: {}", root, e.toString());
            }
        }
    }

    private static void addNamespace(Map<String, Owner> out, java.util.Set<String> scanned,
            String namespace, Owner owner) {
        if (namespace == null || namespace.isEmpty()) {
            return;
        }
        String key = namespace.toLowerCase(Locale.ROOT);
        for (String reserved : RESERVED) {
            if (reserved.equals(key)) {
                return;
            }
        }
        if (!out.containsKey(key)) {
            out.put(key, owner);
        }
        scanned.add(key);
    }

    /** 数据包：内容放在 datapacks 目录里的模组，界面显示数据包名。 */
    private static void buildPackIndex(Map<String, Owner> out, java.util.Set<String> scanned) {
        Path gameDir = Services.PLATFORM.gameDir();
        if (gameDir == null) {
            return;
        }
        scanPackDir(gameDir.resolve("datapacks"), out, scanned);
        Path saves = gameDir.resolve("saves");
        if (Files.isDirectory(saves)) {
            try (Stream<Path> worlds = Files.list(saves)) {
                worlds.filter(Files::isDirectory)
                        .forEach(world -> scanPackDir(world.resolve("datapacks"), out, scanned));
            } catch (Throwable e) {
                ExporterLog.LOG.debug("扫描存档数据包失败: {}", e.toString());
            }
        }
    }

    private static void scanPackDir(Path dir, Map<String, Owner> out, java.util.Set<String> scanned) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> packs = Files.list(dir)) {
            packs.forEach(pack -> scanPack(pack, out, scanned));
        } catch (Throwable e) {
            ExporterLog.LOG.debug("读取数据包目录失败 {}: {}", dir, e.toString());
        }
    }

    private static void scanPack(Path pack, Map<String, Owner> out, java.util.Set<String> scanned) {
        String name = pack.getFileName() == null ? "" : pack.getFileName().toString();
        Owner owner;
        try {
            String title;
            List<String> namespaces = new ArrayList<>();
            if (Files.isDirectory(pack)) {
                title = readPackDescription(pack.resolve("pack.mcmeta"), null, null, name);
                Path data = pack.resolve("data");
                if (Files.isDirectory(data)) {
                    try (Stream<Path> children = Files.list(data)) {
                        children.filter(Files::isDirectory)
                                .forEach(child -> namespaces.add(child.getFileName().toString()));
                    }
                    scanDataDir(data, out, null, true);
                }
            } else {
                try (ZipFile zip = new ZipFile(pack.toFile())) {
                    title = readPackDescription(null, zip, zip.getEntry("pack.mcmeta"), name);
                    Enumeration<? extends ZipEntry> entries = zip.entries();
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
                }
            }
            if (namespaces.isEmpty()) {
                return;
            }
            owner = new Owner("pack:" + pack.toAbsolutePath(), title);
            for (String namespace : namespaces) {
                addNamespace(out, scanned, namespace, owner);
            }
        } catch (Throwable e) {
            ExporterLog.LOG.debug("读取数据包失败 {}: {}", pack, e.toString());
        }
    }

    /** 数据包名取 pack.mcmeta 的 description；解析不出来时退回文件名。 */
    private static String readPackDescription(Path metaFile, ZipFile zip, ZipEntry entry, String fallback) {
        try {
            if (metaFile != null && Files.isRegularFile(metaFile)) {
                return parseDescription(readText(Files.readAllBytes(metaFile)), fallback);
            }
            if (zip != null && entry != null) {
                try (InputStream in = zip.getInputStream(entry)) {
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        buffer.write(buf, 0, n);
                    }
                    return parseDescription(new String(buffer.toByteArray(), StandardCharsets.UTF_8), fallback);
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static String readText(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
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
                // 数据包描述里常带 §a 这类格式码，界面上显示会变成乱码
                return value.replaceAll("§.", "").trim();
            }
        }
        return fallback;
    }
}
