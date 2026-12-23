package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.core.DatapackItemExport;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import io.github.zgxhzhr.meowarchive.exporter.scan.NamespaceIndex;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureCapture;
import io.github.zgxhzhr.meowarchive.exporter.structure.WorldCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 合并命名空间与数据包后的统一来源目录。
 *
 * <p>每个来源由若干 part 组成：part 记录「提供方（原版 / 模组 / 数据包）+ 实际提供的内容类型」。
 * 同一个命名空间可以同时有模组 part 与数据包 part（例如模组提供物品、追加数据包提供结构），
 * 这样界面能直接标出 结构·模 / 结构·包，并在导出时按内容类型决定走哪条链路。
 */
final class SourceCatalog {
    static final String ORIGIN_VANILLA = "vanilla";
    static final String ORIGIN_MOD = "mod";
    static final String ORIGIN_PACK = "datapack";

    static final String KIND_ITEM = "物品";
    static final String KIND_ENTITY = "实体";
    static final String KIND_EFFECT = "效果";
    static final String KIND_FLUID = "流体";
    static final String KIND_STRUCTURE = "结构";
    static final String KIND_BIOME = "群系";
    static final String KIND_DIMENSION = "维度";

    /** 来源里按提供方拆分的 part。 */
    static final class Part {
        final String origin;
        final Set<String> kinds = new LinkedHashSet<>();
        /** 模组 / 原版的注册表物品数量（避免把数据包追加物品数误当成模组物品总数）。 */
        int registryItemCount;
        /** 数据包追加的额外组件物品数量（不含模组注册物品）。 */
        int packItemCount;
        int packStructureCount;

        Part(String origin) {
            this.origin = origin;
        }
    }

    static final class Source {
        final String key;
        final String name;
        final List<String> ids = new ArrayList<>();
        final List<Part> parts = new ArrayList<>();

        Source(String key, String name) {
            this.key = key;
            this.name = name;
        }

        Part part(String origin) {
            for (Part part : parts) {
                if (part.origin.equals(origin)) {
                    return part;
                }
            }
            Part created = new Part(origin);
            parts.add(created);
            return created;
        }

        boolean hasKind(String kind) {
            for (Part part : parts) {
                if (part.kinds.contains(kind)) {
                    return true;
                }
            }
            return false;
        }

        /** 某个提供方是否提供指定内容。 */
        boolean hasKind(String origin, String kind) {
            for (Part part : parts) {
                if (part.origin.equals(origin) && part.kinds.contains(kind)) {
                    return true;
                }
            }
            return false;
        }

        List<String> origins() {
            List<String> out = new ArrayList<>();
            for (String origin : new String[]{ORIGIN_VANILLA, ORIGIN_MOD, ORIGIN_PACK}) {
                for (Part part : parts) {
                    if (part.origin.equals(origin)) {
                        out.add(origin);
                        break;
                    }
                }
            }
            return out;
        }

        String tooltip() {
            StringBuilder sb = new StringBuilder(name);
            for (Part part : parts) {
                if (part.kinds.isEmpty()) {
                    continue;
                }
                sb.append('\n').append(originLabel(part.origin)).append("：");
                boolean first = true;
                for (String kind : part.kinds) {
                    if (!first) {
                        sb.append(" / ");
                    }
                    first = false;
                    if (KIND_ITEM.equals(kind)) {
                        if (ORIGIN_PACK.equals(part.origin)) {
                            sb.append("追加物品 ").append(part.packItemCount).append(" 个");
                        } else {
                            sb.append("物品 ").append(part.registryItemCount).append(" 个");
                        }
                    } else {
                        sb.append(kind);
                    }
                }
                if (ORIGIN_PACK.equals(part.origin) && part.packItemCount > 0) {
                    sb.append("\n  （来自外部数据包的额外组件物品，与模组物品分开导出）");
                }
            }
            return sb.toString();
        }
    }

    /** 一次构建的完整结果，同时保存界面与导出调度需要的各类命名空间集合。 */
    static final class Data {
        final List<Source> sources = new ArrayList<>();
        final Map<String, Source> byNs = new HashMap<>();
        final Set<String> namespaces = new LinkedHashSet<>();
        /** 数据包虚拟物品数量（命名空间 → 可导出物品数）。 */
        final Map<String, Integer> packItems = new HashMap<>();
        final Set<String> registryItems = new HashSet<>();
        final Set<String> registryEntities = new HashSet<>();
        final Set<String> registryEffects = new HashSet<>();
        final Set<String> registryFluids = new HashSet<>();

        List<String> namespacesWithKind(String kind) {
            List<String> out = new ArrayList<>();
            for (String ns : namespaces) {
                Source src = byNs.get(ns);
                if (src != null && src.hasKind(kind)) {
                    out.add(ns);
                }
            }
            return out;
        }

        List<String> namespacesWithOriginKind(String origin, String kind) {
            List<String> out = new ArrayList<>();
            for (String ns : namespaces) {
                Source src = byNs.get(ns);
                if (src != null && src.hasKind(origin, kind)) {
                    out.add(ns);
                }
            }
            return out;
        }

        boolean hasPackItems(String ns) {
            return packItems.getOrDefault(ns, 0) > 0;
        }
    }

    private SourceCatalog() {
    }

    static String originLabel(String origin) {
        return switch (origin) {
            case ORIGIN_VANILLA -> "原版";
            case ORIGIN_MOD -> "模组";
            default -> "数据包";
        };
    }

    static String originAbbr(String origin) {
        return switch (origin) {
            case ORIGIN_VANILLA -> "原";
            case ORIGIN_MOD -> "模";
            default -> "包";
        };
    }

    static Data build() {
        Data data = new Data();
        collectNamespaces(BuiltInRegistries.ITEM.keySet(), data.registryItems);
        collectNamespaces(BuiltInRegistries.ENTITY_TYPE.keySet(), data.registryEntities);
        collectNamespaces(BuiltInRegistries.MOB_EFFECT.keySet(), data.registryEffects);
        collectNamespaces(BuiltInRegistries.FLUID.keySet(), data.registryFluids);

        DatapackItemExport.Snapshot snapshot = null;
        try {
            snapshot = DatapackItemExport.snapshot();
        } catch (Throwable ignored) {
            // 配方还没同步等情况下拿不到，界面仍然可以显示注册表内容
        }
        if (snapshot != null) {
            for (String ns : snapshot.namespaces) {
                int count = snapshot.count(ns);
                if (count > 0) {
                    data.packItems.put(ns.toLowerCase(Locale.ROOT), count);
                }
            }
        }

        // 服务端注册表里额外存在的内容（代码注册、没有对应数据文件时静态扫描扫不到）只扫一遍
        Set<String> serverStructures = new HashSet<>();
        Set<String> serverBiomes = new HashSet<>();
        Set<String> serverDimensions = new HashSet<>();
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null) {
            try {
                for (ResourceLocation id : StructureCapture.listStructures(server, "")) {
                    serverStructures.add(id.getNamespace());
                }
                for (ResourceLocation id : StructureCapture.listTemplates(server, "")) {
                    serverStructures.add(id.getNamespace());
                }
                for (ResourceLocation id : WorldCapture.listBiomes(server, "")) {
                    serverBiomes.add(id.getNamespace());
                }
                for (ResourceLocation id : WorldCapture.listDimensions(server, "")) {
                    serverDimensions.add(id.getNamespace());
                }
            } catch (Throwable ignored) {
                // 没有世界或服端尚未就绪时，退回静态扫描结果
            }
        }

        Map<String, Integer> itemCounts = new HashMap<>();
        for (net.minecraft.world.item.Item item : BuiltInRegistries.ITEM) {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
            if (id != null) {
                itemCounts.merge(id.getNamespace(), 1, Integer::sum);
            }
        }

        Set<String> domains = new LinkedHashSet<>();
        domains.add("minecraft");
        domains.addAll(data.registryItems);
        domains.addAll(data.registryEntities);
        domains.addAll(data.registryEffects);
        domains.addAll(data.registryFluids);
        domains.addAll(NamespaceIndex.knownNamespaces());
        if (snapshot != null) {
            for (String ns : snapshot.namespaces) {
                if (data.hasPackItems(ns)) {
                    domains.add(ns);
                }
            }
        }
        for (String domain : domains) {
            String key = domain.toLowerCase(Locale.ROOT);
            if (isHiddenNamespace(key) && !key.equals("minecraft")) {
                continue;
            }
            boolean vanilla = key.equals("minecraft");
            NamespaceIndex.Owner owner = vanilla ? null : NamespaceIndex.owner(key);
            String groupKey;
            String name;
            if (vanilla) {
                groupKey = "minecraft";
                name = "Minecraft";
            } else if (owner != null) {
                groupKey = owner.key;
                name = owner.name == null || owner.name.isBlank() ? key : owner.name;
            } else {
                groupKey = "ns:" + key;
                name = platformName(key);
            }
            Source src = findOrCreate(data, groupKey, name);
            if (!src.ids.contains(key)) {
                src.ids.add(key);
            }
            data.byNs.put(key, src);
            data.namespaces.add(key);

            boolean ownerIsPack = NamespaceIndex.isPackOwner(owner);
            String baseOrigin = vanilla ? ORIGIN_VANILLA
                    : (ownerIsPack ? ORIGIN_PACK : ORIGIN_MOD);
            // 注册表内容：物品 / 实体 / 效果 / 流体
            if (data.registryItems.contains(key)) {
                Part base = src.part(baseOrigin);
                base.kinds.add(KIND_ITEM);
                base.registryItemCount += itemCounts.getOrDefault(key, 0);
            }
            if (data.registryEntities.contains(key)) {
                src.part(baseOrigin).kinds.add(KIND_ENTITY);
            }
            if (data.registryEffects.contains(key)) {
                src.part(baseOrigin).kinds.add(KIND_EFFECT);
            }
            if (data.registryFluids.contains(key)) {
                src.part(baseOrigin).kinds.add(KIND_FLUID);
            }

            // 数据包虚拟物品（配方 / 战利品表 / 函数）
            int packCount = data.hasPackItems(key) ? data.packItems.get(key) : 0;
            if (packCount > 0) {
                Part pack = src.part(ORIGIN_PACK);
                pack.kinds.add(KIND_ITEM);
                pack.packItemCount = packCount;
            }

            // 模组 jar / 数据包目录里实际存在的结构、群系、维度
            boolean structureAny = false;
            boolean biomeAny = false;
            boolean dimensionAny = false;
            int modMask = NamespaceIndex.modKinds(key);
            if ((modMask & NamespaceIndex.KIND_STRUCTURE) != 0) {
                src.part(baseOrigin).kinds.add(KIND_STRUCTURE);
                structureAny = true;
            }
            if ((modMask & NamespaceIndex.KIND_BIOME) != 0) {
                src.part(baseOrigin).kinds.add(KIND_BIOME);
                biomeAny = true;
            }
            if ((modMask & NamespaceIndex.KIND_DIMENSION) != 0) {
                src.part(baseOrigin).kinds.add(KIND_DIMENSION);
                dimensionAny = true;
            }
            int packMask = NamespaceIndex.packKinds(key);
            if ((packMask & NamespaceIndex.KIND_STRUCTURE) != 0) {
                Part pack = src.part(ORIGIN_PACK);
                pack.kinds.add(KIND_STRUCTURE);
                pack.packStructureCount = Math.max(1, pack.packStructureCount);
                structureAny = true;
            }
            if ((packMask & NamespaceIndex.KIND_BIOME) != 0) {
                src.part(ORIGIN_PACK).kinds.add(KIND_BIOME);
                biomeAny = true;
            }
            if ((packMask & NamespaceIndex.KIND_DIMENSION) != 0) {
                src.part(ORIGIN_PACK).kinds.add(KIND_DIMENSION);
                dimensionAny = true;
            }
            // 服务端注册表补充：代码注册的内容按命名空间归属方落 part
            String fallbackOrigin = ownerIsPack ? ORIGIN_PACK : baseOrigin;
            if (!structureAny && serverStructures.contains(key)) {
                src.part(fallbackOrigin).kinds.add(KIND_STRUCTURE);
            }
            if (!biomeAny && serverBiomes.contains(key)) {
                src.part(fallbackOrigin).kinds.add(KIND_BIOME);
            }
            if (!dimensionAny && serverDimensions.contains(key)) {
                src.part(fallbackOrigin).kinds.add(KIND_DIMENSION);
            }
            // 没有任何 part 时也补一个来源 part，界面可显示「暂无可导出内容」而不是空白
            if (src.parts.isEmpty()) {
                src.part(fallbackOrigin);
            }
        }

        Collator collator = Collator.getInstance(Locale.CHINA);
        Comparator<Source> cmp = (a, b) -> {
            boolean av = a.key.equals("minecraft");
            boolean bv = b.key.equals("minecraft");
            if (av != bv) {
                return av ? -1 : 1;
            }
            return collator.compare(a.name, b.name);
        };
        data.sources.sort(cmp);
        return data;
    }

    private static Source findOrCreate(Data data, String key, String name) {
        for (Source src : data.sources) {
            if (src.key.equals(key)) {
                if (src.name == null || src.name.isBlank()) {
                    // 名称不可变，忽略
                }
                return src;
            }
        }
        Source created = new Source(key, name);
        data.sources.add(created);
        return created;
    }

    private static String platformName(String domain) {
        try {
            String modName = Services.PLATFORM.modName(domain);
            if (modName != null && !modName.isBlank()) {
                return modName;
            }
        } catch (Throwable ignored) {
            // 取不到就用命名空间
        }
        return domain;
    }

    private static void collectNamespaces(Set<ResourceLocation> keys, Set<String> out) {
        for (ResourceLocation id : keys) {
            out.add(id.getNamespace());
        }
    }

    static boolean isHiddenNamespace(String id) {
        return id.equals("minecraft") || id.equals("java") || id.equals("forge")
                || id.equals("fml") || id.equals("mcp") || id.equals("neoforge")
                || id.startsWith("fabric");
    }
}
