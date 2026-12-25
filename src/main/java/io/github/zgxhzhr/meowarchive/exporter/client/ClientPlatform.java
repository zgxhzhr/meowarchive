package io.github.zgxhzhr.meowarchive.exporter.client;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 1.12.2 客户端环境信息：游戏目录、配置目录、已加载模组。
 */
@SideOnly(Side.CLIENT)
public final class ClientPlatform {

    private ClientPlatform() {
    }

    public static Path gameDir() {
        return Minecraft.getMinecraft().mcDataDir.toPath();
    }

    public static Path configDir() {
        return new File(Minecraft.getMinecraft().mcDataDir, "config").toPath();
    }

    public static List<String> loadedModIds() {
        List<String> out = new ArrayList<>();
        try {
            for (ModContainer mod : Loader.instance().getModList()) {
                out.add(mod.getModId());
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("读取模组列表失败: {}", t.toString());
        }
        return out;
    }

    public static String modName(String modId) {
        try {
            ModContainer mod = Loader.instance().getIndexedModList().get(modId);
            if (mod != null && mod.getName() != null && !mod.getName().isEmpty()) {
                return mod.getName();
            }
        } catch (Throwable ignored) {
        }
        return modId;
    }

    public static boolean isDevelopmentEnvironment() {
        // 开发环境中运行目录下会有 gradle 生成的临时标记文件
        return new File(".").getAbsoluteFile().getName().equals("run");
    }

    /**
     * 命名空间归属方。归属以模组源文件（jar）为单位：一个 jar 里常打包多个模组模块
     * （Jaffas 就是 5 个模块共用一个 jar），界面需要把它们归并成一行。
     */
    public static final class NamespaceOwner {
        /** 归并键：源文件路径。 */
        public final String key;
        /** 界面显示名：代表模组名，取不到时用文件名。 */
        public final String name;

        NamespaceOwner(String key, String name) {
            this.key = key;
            this.name = name;
        }
    }

    private static Map<String, NamespaceOwner> namespaceOwners;

    /**
     * 该命名空间归属的模组；判断不出来时返回 null。
     *
     * <p>先按 modId 匹配（注册域大小写不敏感），再从模组源文件里的
     * assets/&lt;ns&gt;、data/&lt;ns&gt; 目录反查，用于解决「一个模组注册了多个命名空间」
     * 和「命名空间看不出属于哪个模组」。
     */
    public static synchronized NamespaceOwner namespaceOwner(String namespace) {
        if (namespace == null || namespace.isEmpty()) {
            return null;
        }
        return namespaceOwners().get(namespace.toLowerCase(Locale.ROOT));
    }

    private static Map<String, NamespaceOwner> namespaceOwners() {
        if (namespaceOwners != null) {
            return namespaceOwners;
        }
        Map<String, NamespaceOwner> out = new HashMap<>();
        List<ModContainer> mods = new ArrayList<>();
        try {
            mods.addAll(Loader.instance().getModList());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("读取模组列表失败: {}", t.toString());
        }
        // 同一个 jar 里的所有模组模块共用一个归属方
        Map<String, List<ModContainer>> bySource = new java.util.LinkedHashMap<>();
        for (ModContainer mod : mods) {
            File source = mod.getSource();
            String key = source == null ? "mods" : source.getAbsolutePath();
            List<ModContainer> group = bySource.get(key);
            if (group == null) {
                group = new ArrayList<>();
                bySource.put(key, group);
            }
            group.add(mod);
        }
        Map<String, NamespaceOwner> ownerByKey = new HashMap<>();
        for (Map.Entry<String, List<ModContainer>> entry : bySource.entrySet()) {
            ownerByKey.put(entry.getKey(), new NamespaceOwner(entry.getKey(),
                    groupName(entry.getValue())));
            for (ModContainer mod : entry.getValue()) {
                String id = mod.getModId();
                if (id != null && !id.isEmpty()) {
                    out.put(id.toLowerCase(Locale.ROOT), ownerByKey.get(entry.getKey()));
                }
            }
        }
        for (Map.Entry<String, List<ModContainer>> entry : bySource.entrySet()) {
            NamespaceOwner owner = ownerByKey.get(entry.getKey());
            for (ModContainer mod : entry.getValue()) {
                try {
                    scanSourceNamespaces(mod.getSource(), owner, out);
                } catch (Throwable e) {
                    ExporterLog.LOG.debug("扫描模组资源失败 {}: {}", mod.getModId(), e.toString());
                }
            }
        }
        namespaceOwners = out;
        return out;
    }

    /**
     * 一组同源模组模块的显示名：优先选 modId 与文件名对得上的那个模块
     * （jaffas_0.7.3.jar → modId "jaffas"），否则取最短 modId 的主模块，
     * 都没有时退回文件名。
     */
    private static String groupName(List<ModContainer> mods) {
        File source = mods.get(0).getSource();
        String jarBase = source == null ? "" : normalize(source.getName());
        ModContainer best = null;
        int bestLen = -1;
        for (ModContainer mod : mods) {
            String id = mod.getModId();
            if (id == null || id.isEmpty()) {
                continue;
            }
            String norm = normalize(id);
            if (!jarBase.isEmpty() && !norm.isEmpty() && jarBase.startsWith(norm)
                    && norm.length() > bestLen) {
                best = mod;
                bestLen = norm.length();
            }
        }
        if (best == null) {
            for (ModContainer mod : mods) {
                String id = mod.getModId();
                if (id == null || id.isEmpty()) {
                    continue;
                }
                if (best == null || id.length() < best.getModId().length()) {
                    best = mod;
                }
            }
        }
        if (best != null) {
            String name = modName(best.getModId());
            if (name != null && !name.isEmpty()) {
                return name;
            }
        }
        return source == null ? "未知模组" : source.getName();
    }

    /** 转小写并只留下字母数字，便于把 "jaffas_0.7.3.jar" 和 "Jaffas-Power" 对上。 */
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

    /** 从模组 jar / 目录的 assets、data 顶层目录反查它注册过的命名空间。 */
    private static void scanSourceNamespaces(File source, NamespaceOwner owner,
                                             Map<String, NamespaceOwner> out) throws Exception {
        if (source == null || !source.exists()) {
            return;
        }
        if (source.isDirectory()) {
            for (String top : new String[]{"assets", "data"}) {
                File[] children = new File(source, top).listFiles();
                if (children == null) {
                    continue;
                }
                for (File child : children) {
                    if (child.isDirectory()) {
                        addNamespace(out, child.getName(), owner);
                    }
                }
            }
            return;
        }
        ZipFile zip = new ZipFile(source);
        try {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (!name.startsWith("assets/") && !name.startsWith("data/")) {
                    continue;
                }
                int end = name.indexOf('/', 7);
                if (end > 7) {
                    addNamespace(out, name.substring(7, end), owner);
                }
            }
        } finally {
            zip.close();
        }
    }

    private static void addNamespace(Map<String, NamespaceOwner> out, String namespace,
                                     NamespaceOwner owner) {
        if (namespace == null || namespace.isEmpty()) {
            return;
        }
        String key = namespace.toLowerCase(Locale.ROOT);
        // 模组 jar 里常带原版资源覆盖，不能让它们抢走 minecraft 等公共命名空间
        if ("minecraft".equals(key) || "forge".equals(key) || "fml".equals(key)
                || "java".equals(key) || "mcp".equals(key)) {
            return;
        }
        out.putIfAbsent(key, owner);
    }
}
