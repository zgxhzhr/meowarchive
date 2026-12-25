package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.DatapackItemExport;
import io.github.zgxhzhr.meowarchive.exporter.scan.NamespaceIndex;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureCapture;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.Block;
import net.minecraft.entity.EntityList;
import net.minecraft.item.Item;
import net.minecraft.potion.Potion;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 来源目录：把注册表（物品 / 实体 / 效果 / 流体）、结构模板、群系与维度按命名空间归并成「来源」。
 * 每个来源带多个提供方片段（原版 / 模组 / 数据包），供界面显示来源标签与内容标签。
 */
final class SourceCatalog {

    static final String ORIGIN_VANILLA = "原版";
    static final String ORIGIN_MOD = "模组";
    static final String ORIGIN_PACK = "数据包";

    static final String KIND_ITEM = "物品";
    static final String KIND_ENTITY = "实体";
    static final String KIND_EFFECT = "效果";
    static final String KIND_FLUID = "流体";
    static final String KIND_STRUCTURE = "结构";
    static final String KIND_BIOME = "群系";
    static final String KIND_DIMENSION = "维度";
    static final String[] KINDS = {
            KIND_ITEM, KIND_ENTITY, KIND_EFFECT, KIND_FLUID, KIND_STRUCTURE, KIND_BIOME, KIND_DIMENSION
    };

    private SourceCatalog() {
    }

    /** 来源标签的缩写：混装来源时写成「结构·模/包」。 */
    static String originAbbr(String origin) {
        if (ORIGIN_VANILLA.equals(origin)) {
            return "原";
        }
        if (ORIGIN_PACK.equals(origin)) {
            return "包";
        }
        return "模";
    }

    static String originLabel(String origin) {
        return origin == null ? ORIGIN_MOD : origin;
    }

    /** 一个来源里由某一方（原版 / 模组 / 数据包）提供的内容。 */
    static final class Part {
        final String origin;
        final Set<String> kinds = new LinkedHashSet<String>();
        final List<String> itemContents = new ArrayList<String>();
        int itemCount;
        int packCount;
        int structureCount;

        Part(String origin) {
            this.origin = origin;
        }

        /** 汇总成一行例如「原版 物品、实体」「模组 结构 ×3」。 */
        String summary() {
            List<String> labels = new ArrayList<String>();
            for (String kind : KINDS) {
                if (!kinds.contains(kind)) {
                    continue;
                }
                if (KIND_STRUCTURE.equals(kind) && structureCount > 0) {
                    labels.add(kind + "×" + structureCount);
                } else if (KIND_ITEM.equals(kind) && itemCount > 0) {
                    labels.add(kind + " " + itemCount);
                } else {
                    labels.add(kind);
                }
            }
            if (packCount > 0) {
                labels.add("物品 " + packCount + "(数据包)");
            }
            if (labels.isEmpty()) {
                return origin;
            }
            StringBuilder sb = new StringBuilder(origin).append(' ');
            for (int i = 0; i < labels.size(); i++) {
                if (i > 0) {
                    sb.append('、');
                }
                sb.append(labels.get(i));
            }
            return sb.toString();
        }

        String tooltip() {
            StringBuilder sb = new StringBuilder(origin);
            List<String> labels = new ArrayList<String>();
            labels.addAll(kinds);
            if (packCount > 0 && !kinds.contains(KIND_ITEM)) {
                labels.add("数据包物品");
            }
            if (labels.isEmpty()) {
                sb.append("：无内容");
            } else {
                sb.append("：").append(join(labels, "、"));
            }
            if (!itemContents.isEmpty()) {
                sb.append('\n');
                for (int i = 0; i < itemContents.size(); i++) {
                    if (i > 0) {
                        sb.append("、");
                    }
                    sb.append(itemContents.get(i));
                }
            }
            return sb.toString();
        }
    }

    /** 一个来源：同一归属方名下的多个命名空间。 */
    static final class Source {
        final String key;
        final String name;
        final List<String> ids = new ArrayList<String>();
        final List<Part> parts = new ArrayList<Part>();
        /** 由构建阶段赋值：在列表中的序号（子项用父项序号 + 自身序号表示）。 */
        int index;
        boolean expanded;
        boolean pack;

        Source(String key, String name) {
            this.key = key;
            this.name = name;
        }

        boolean hasOrigin(String origin) {
            for (Part part : parts) {
                if (part.origin.equals(origin)) {
                    return true;
                }
            }
            return false;
        }

        /** 该来源包含的提供方（原版 / 模组 / 数据包），按内容非空判断。 */
        List<String> origins() {
            List<String> out = new ArrayList<String>();
            for (Part part : parts) {
                if (!part.kinds.isEmpty() && !out.contains(part.origin)) {
                    out.add(part.origin);
                }
            }
            return out;
        }

        boolean hasKind(String kind) {
            for (Part part : parts) {
                if (part.kinds.contains(kind)) {
                    return true;
                }
            }
            return false;
        }

        String originLabel() {
            if (pack) {
                return ORIGIN_PACK;
            }
            boolean vanilla = hasOrigin(ORIGIN_VANILLA);
            boolean mod = hasOrigin(ORIGIN_MOD);
            if (vanilla && !mod) {
                return ORIGIN_VANILLA;
            }
            if (!vanilla && mod) {
                return ORIGIN_MOD;
            }
            if (vanilla) {
                return ORIGIN_VANILLA;
            }
            return ORIGIN_MOD;
        }

        List<String> availableKinds() {
            List<String> out = new ArrayList<String>();
            for (String kind : KINDS) {
                if (hasKind(kind)) {
                    out.add(kind);
                }
            }
            return out;
        }

        String tooltip() {
            StringBuilder sb = new StringBuilder();
            sb.append(name).append("  [").append(originLabel()).append("]\n");
            for (int i = 0; i < ids.size(); i++) {
                if (i >= 12) {
                    sb.append("… 共 ").append(ids.size()).append(" 个命名空间");
                    break;
                }
                if (i > 0) {
                    sb.append("、");
                }
                sb.append(ids.get(i));
            }
            sb.append('\n');
            for (int i = 0; i < parts.size(); i++) {
                if (i > 0) {
                    sb.append('\n');
                }
                sb.append(parts.get(i).tooltip());
            }
            return sb.toString();
        }

        boolean matches(String query) {
            if (query == null || query.isEmpty()) {
                return true;
            }
            String needle = query.toLowerCase(Locale.ROOT);
            if (name != null && name.toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
            if (key.toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
            for (String id : ids) {
                if (id.toLowerCase(Locale.ROOT).contains(needle)) {
                    return true;
                }
            }
            for (Part part : parts) {
                for (String kind : part.kinds) {
                    if (kind.toLowerCase(Locale.ROOT).contains(needle)) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** 直接按序号查内容命名空间：first 是该来源在界面里的根行序号。 */
        String idAt(int rowIndex) {
            int index = rowIndex - (this.index + 1);
            return index >= 0 && index < ids.size() ? ids.get(index) : null;
        }
    }

    /** 一次构建得到的不可变目录数据。 */
    static final class Data {
        final List<Source> sources = new ArrayList<Source>();
        final Map<String, Source> byNs = new LinkedHashMap<String, Source>();
        final List<String> namespaces = new ArrayList<String>();
        final Set<String> registryItems = new LinkedHashSet<String>();
        final Set<String> registryEntities = new LinkedHashSet<String>();
        final Set<String> registryEffects = new LinkedHashSet<String>();
        final Set<String> registryFluids = new LinkedHashSet<String>();
        final Set<String> registryBiomes = new LinkedHashSet<String>();
        final Set<String> registryDimensions = new LinkedHashSet<String>();
        final Map<String, Integer> itemCounts = new HashMap<String, Integer>();
        final DatapackItemExport.Snapshot packItems = DatapackItemExport.snapshot();

        int registrySize(String kind) {
            if (KIND_ITEM.equals(kind)) {
                return registryItems.size();
            }
            if (KIND_ENTITY.equals(kind)) {
                return registryEntities.size();
            }
            if (KIND_EFFECT.equals(kind)) {
                return registryEffects.size();
            }
            if (KIND_FLUID.equals(kind)) {
                return registryFluids.size();
            }
            if (KIND_BIOME.equals(kind)) {
                return registryBiomes.size();
            }
            if (KIND_DIMENSION.equals(kind)) {
                return registryDimensions.size();
            }
            return 0;
        }

        int itemCount(String ns) {
            int registry = itemCounts.containsKey(ns) ? itemCounts.get(ns) : 0;
            return registry + packItems.count(ns);
        }

        int packCount(String ns) {
            return packItems.count(ns);
        }

        boolean hasPackItems(Collection<String> selected) {
            if (selected == null || packItems.namespaces.isEmpty()) {
                return false;
            }
            for (String ns : selected) {
                if (packItems.count(ns) > 0) {
                    return true;
                }
            }
            return false;
        }

        /** 选中的命名空间里，哪些带有指定来源标签（原版 / 模组 / 数据包）。 */
        List<String> selectedWithOrigin(String origin, Collection<String> selected) {
            List<String> out = new ArrayList<String>();
            if (selected == null) {
                return out;
            }
            for (String ns : selected) {
                Source source = byNs.get(ns);
                if (source != null && source.hasOrigin(origin)) {
                    out.add(ns);
                }
            }
            return out;
        }
    }

    static Data build() {
        Data data = new Data();
        Map<String, Integer> itemCounts = new HashMap<String, Integer>();

        try {
            cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry<Item> registry =
                    GameData.getItemRegistry();
            for (Object keyObj : registry.getKeys()) {
                ResourceLocation id = toResourceLocation(String.valueOf(keyObj));
                add(data.registryItems, id);
                increment(itemCounts, id.getResourceDomain());
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("枚举物品注册表失败: {}", t.toString());
        }
        try {
            Map<String, Class> mapping = EntityList.stringToClassMapping;
            for (Map.Entry<String, Class> entry : mapping.entrySet()) {
                add(data.registryEntities, entityId(entry.getKey(), entry.getValue()));
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("枚举实体注册表失败: {}", t.toString());
        }
        try {
            for (Potion potion : Potion.potionTypes) {
                if (potion != null) {
                    data.registryEffects.add("minecraft");
                    break;
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("枚举效果注册表失败: {}", t.toString());
        }
        try {
            for (Map.Entry<String, Fluid> entry : FluidRegistry.getRegisteredFluids().entrySet()) {
                ResourceLocation id = fluidId(entry.getValue(), entry.getKey());
                add(data.registryFluids, id);
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("枚举流体注册表失败: {}", t.toString());
        }
        // 1.7.10 的群系没有命名空间注册表，只导出原版群系
        data.registryBiomes.add("minecraft");
        data.registryDimensions.add("minecraft");

        Set<String> allNamespaces = new LinkedHashSet<String>();
        allNamespaces.addAll(data.registryItems);
        allNamespaces.addAll(data.registryEntities);
        allNamespaces.addAll(data.registryEffects);
        allNamespaces.addAll(data.registryFluids);
        allNamespaces.addAll(data.registryBiomes);
        allNamespaces.addAll(data.registryDimensions);
        try {
            allNamespaces.addAll(NamespaceIndex.knownNamespaces());
        } catch (Throwable t) {
            ExporterLog.LOG.debug("读取命名空间索引失败: {}", t.toString());
        }
        try {
            allNamespaces.addAll(data.packItems.namespaces);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("读取数据包快照失败: {}", t.toString());
        }
        allNamespaces.remove("");

        Map<String, Source> byKey = new LinkedHashMap<String, Source>();
        for (String ns : allNamespaces) {
            NamespaceIndex.Owner owner = null;
            try {
                owner = NamespaceIndex.owner(ns);
            } catch (Throwable ignored) {
            }
            boolean packOwned = owner != null && NamespaceIndex.isPackOwner(owner);
            String origin;
            if (ns.equals("minecraft")) {
                origin = ORIGIN_VANILLA;
            } else if (packOwned || data.packItems.namespaces.contains(ns)) {
                origin = ORIGIN_PACK;
            } else {
                origin = ORIGIN_MOD;
            }
            String key = owner != null ? owner.key : "ns:" + ns;
            String name = owner != null ? owner.name : ns;
            Source source = byKey.get(key);
            if (source == null) {
                source = new Source(key, name);
                source.pack = ORIGIN_PACK.equals(origin);
                byKey.put(key, source);
            }
            source.ids.add(ns);
            if (ORIGIN_PACK.equals(origin)) {
                source.pack = true;
            }

            Set<String> kinds = new LinkedHashSet<String>();
            if (data.registryItems.contains(ns)) {
                kinds.add(KIND_ITEM);
            }
            if (data.registryEntities.contains(ns)) {
                kinds.add(KIND_ENTITY);
            }
            if (data.registryEffects.contains(ns)) {
                kinds.add(KIND_EFFECT);
            }
            if (data.registryFluids.contains(ns)) {
                kinds.add(KIND_FLUID);
            }
            if (data.registryBiomes.contains(ns)) {
                kinds.add(KIND_BIOME);
            }
            if (data.registryDimensions.contains(ns)) {
                kinds.add(KIND_DIMENSION);
            }
            int modBits = 0;
            int packBits = 0;
            try {
                modBits = NamespaceIndex.modKinds(ns);
                packBits = NamespaceIndex.packKinds(ns);
            } catch (Throwable ignored) {
            }
            addBits(kinds, modBits | packBits);
            if (!kinds.isEmpty()) {
                Part part = getOrCreatePart(source, origin);
                part.kinds.addAll(kinds);
                if (kinds.contains(KIND_ITEM)) {
                    int count = itemCounts.containsKey(ns) ? itemCounts.get(ns) : 0;
                    int packCount = data.packItems.count(ns);
                    part.itemCount = Math.max(part.itemCount, count);
                    part.packCount = Math.max(part.packCount, packCount);
                    if (count > 0) {
                        part.itemContents.add(ns + "(" + count + ")");
                    }
                    if (packCount > 0) {
                        part.itemContents.add(ns + "(数据包 " + packCount + ")");
                    }
                }
                if (kinds.contains(KIND_STRUCTURE)) {
                    int templates = countTemplates(ns);
                    part.structureCount = Math.max(part.structureCount, templates);
                }
            }
            // 数据包物品可能落在纯数据包命名空间里（旧版恒为空）
            if (data.packItems.count(ns) > 0) {
                Part part = getOrCreatePart(source, ORIGIN_PACK);
                part.kinds.add(KIND_ITEM);
                part.packCount = Math.max(part.packCount, data.packItems.count(ns));
                part.itemContents.add(ns + "(数据包 " + data.packItems.count(ns) + ")");
            }
        }

        // 同一来源里若同时有模组内容和数据包内容，拆成两个提供方片段
        List<Source> sources = new ArrayList<Source>(byKey.values());
        Collections.sort(sources, new Comparator<Source>() {
            @Override
            public int compare(Source a, Source b) {
                int av = a.hasOrigin(ORIGIN_VANILLA) ? 0 : 1;
                int bv = b.hasOrigin(ORIGIN_VANILLA) ? 0 : 1;
                if (av != bv) {
                    return av - bv;
                }
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        int row = 0;
        for (Source source : sources) {
            Collections.sort(source.ids, new Comparator<String>() {
                @Override
                public int compare(String a, String b) {
                    if ("minecraft".equals(a)) {
                        return "minecraft".equals(b) ? 0 : -1;
                    }
                    if ("minecraft".equals(b)) {
                        return 1;
                    }
                    return a.compareToIgnoreCase(b);
                }
            });
            source.index = row;
            row += 1 + source.ids.size();
            data.sources.add(source);
            for (String id : source.ids) {
                data.byNs.put(id, source);
            }
        }
        data.namespaces.addAll(allNamespaces);
        Collections.sort(data.namespaces, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                if ("minecraft".equals(a)) {
                    return "minecraft".equals(b) ? 0 : -1;
                }
                if ("minecraft".equals(b)) {
                    return 1;
                }
                return a.compareToIgnoreCase(b);
            }
        });
        data.itemCounts.putAll(itemCounts);
        return data;
    }

    private static Part getOrCreatePart(Source source, String origin) {
        for (Part part : source.parts) {
            if (part.origin.equals(origin)) {
                return part;
            }
        }
        Part part = new Part(origin);
        source.parts.add(part);
        return part;
    }

    private static void addBits(Set<String> kinds, int bits) {
        if ((bits & NamespaceIndex.KIND_STRUCTURE) != 0) {
            kinds.add(KIND_STRUCTURE);
        }
        if ((bits & NamespaceIndex.KIND_BIOME) != 0) {
            kinds.add(KIND_BIOME);
        }
        if ((bits & NamespaceIndex.KIND_DIMENSION) != 0) {
            kinds.add(KIND_DIMENSION);
        }
    }

    private static int countTemplates(String ns) {
        try {
            return StructureCapture.listTemplates(ns).size();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 1.7.10 驼峰实体名的原版映射，与 RegistryScanner 保持一致。 */
    private static final Map<String, String> VANILLA_ENTITY_IDS = new HashMap<String, String>();

    static {
        VANILLA_ENTITY_IDS.put("caveSpider", "cave_spider");
        VANILLA_ENTITY_IDS.put("enderDragon", "ender_dragon");
        VANILLA_ENTITY_IDS.put("entityHorse", "horse");
        VANILLA_ENTITY_IDS.put("fallingSand", "falling_block");
        VANILLA_ENTITY_IDS.put("lavaSlime", "magma_cube");
        VANILLA_ENTITY_IDS.put("mushroomCow", "mooshroom");
        VANILLA_ENTITY_IDS.put("ozelot", "ocelot");
        VANILLA_ENTITY_IDS.put("pigZombie", "zombie_pigman");
        VANILLA_ENTITY_IDS.put("primedTnt", "tnt");
        VANILLA_ENTITY_IDS.put("smallFireball", "small_fireball");
        VANILLA_ENTITY_IDS.put("snowMan", "snow_golem");
        VANILLA_ENTITY_IDS.put("villagerGolem", "iron_golem");
        VANILLA_ENTITY_IDS.put("witherBoss", "wither");
        VANILLA_ENTITY_IDS.put("xPOrb", "experience_orb");
        VANILLA_ENTITY_IDS.put("giant", "giant");
    }

    private static ResourceLocation entityId(String name, Class<?> entityClass) {
        if (name.indexOf(':') > 0) {
            return new ResourceLocation(name);
        }
        if (entityClass != null && entityClass.getName().startsWith("net.minecraft.")) {
            String mapped = VANILLA_ENTITY_IDS.get(name);
            if (mapped == null) {
                mapped = VANILLA_ENTITY_IDS.get(lowerFirst(name));
            }
            return new ResourceLocation("minecraft", mapped == null ? lowerFirst(name) : mapped);
        }
        int dot = name.indexOf('.');
        if (dot > 0) {
            return new ResourceLocation(name.substring(0, dot), name.substring(dot + 1));
        }
        return new ResourceLocation("unknown", lowerFirst(name));
    }

    private static String lowerFirst(String value) {
        if (value.isEmpty()) {
            return value;
        }
        return Character.toLowerCase(value.charAt(0)) + value.substring(1);
    }

    private static ResourceLocation toResourceLocation(String key) {
        return key.indexOf(':') > 0 ? new ResourceLocation(key)
                : new ResourceLocation("minecraft", key);
    }

    private static void add(Set<String> set, ResourceLocation id) {
        if (id != null && id.getResourceDomain() != null && !id.getResourceDomain().isEmpty()) {
            set.add(id.getResourceDomain());
        }
    }

    private static void increment(Map<String, Integer> map, String key) {
        Integer old = map.get(key);
        map.put(key, old == null ? 1 : old + 1);
    }

    /** 流体注册名：优先带块的注册名（带命名空间），取不到时退回流体名。 */
    private static ResourceLocation fluidId(Fluid fluid, String fallbackName) {
        String name = fluid == null ? null : fluid.getName();
        if (name == null || name.isEmpty()) {
            name = fallbackName;
        }
        if (name == null || name.isEmpty()) {
            return null;
        }
        if (name.indexOf(':') > 0) {
            try {
                return new ResourceLocation(name);
            } catch (Throwable ignored) {
            }
        }
        String path = name.toLowerCase(Locale.ROOT);
        String domain = "minecraft";
        try {
            Block block = fluid.getBlock();
            if (block != null) {
                String blockKey = GameData.getBlockRegistry().getNameForObject(block);
                if (blockKey != null && blockKey.indexOf(':') > 0) {
                    domain = blockKey.substring(0, blockKey.indexOf(':'));
                }
            }
        } catch (Throwable ignored) {
        }
        return new ResourceLocation(domain, path);
    }

    private static String join(List<String> parts, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append(sep);
            }
            sb.append(parts.get(i));
        }
        return sb.toString();
    }
}
