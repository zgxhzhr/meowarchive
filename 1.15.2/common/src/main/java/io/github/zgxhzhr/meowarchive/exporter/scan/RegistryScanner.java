package io.github.zgxhzhr.meowarchive.exporter.scan;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemIdentity;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import net.minecraft.nbt.CompoundTag;
import java.util.HashSet;
import java.util.Set;
public final class RegistryScanner {
    private static final Gson GSON = new Gson();
    private static final String[] LANGUAGE_CLASS_NAMES = {
            "net.minecraft.locale.Language",          // 官方映射
            "net.minecraft.util.text.LanguageMap"     // 1.15.2 MCP
    };

    private static boolean languageApiChecked;
    private static Method languageForceData;
    private static Method languageGetInstance;
    private static Field languageStorage;
    private static final int MAX_VARIANTS = 256;
    private static Map<Item, String> creativeTabs;
    private static Map<Item, List<ItemStack>> creativeVariants;
    private static Map<Item, List<ItemStack>> searchVariants;

    private RegistryScanner() {
    }

    public static List<Target> scan(ExportRequest request) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        LanguagePair lang = loadLanguages();
        List<Target> out = new ArrayList<>();
        List<NameJob> nameJobs = new ArrayList<>();
        if (request.kinds.contains(Target.Kind.ITEM)) {
            for (Item item : Registry.ITEM) {
                ResourceLocation id = Registry.ITEM.getKey(item);
                if (item == Items.AIR || !request.namespaces.contains(id.getNamespace())) {
                    continue;
                }
                creativeTab(item, mc, lang);
                List<Variant> variants = itemVariants(item);
                if (variants.size() > 1) {
                    ExporterLog.LOG.info("创造栏变体 {}: {} 个", id, variants.size());
                }
                for (Variant variant : variants) {
                    ItemStack variantStack = variant.stack();
                    ResourceLocation variantId = variant.label().isEmpty() ? id
                            : new ResourceLocation(id.getNamespace(), id.getPath() + "_" + variant.label());
                    Target t = Target.item(variantId, variantStack);
                    t.searchVariant = variant.searchOnly();
                    nameJobs.add(new NameJob(t, item.getDescriptionId(), variantStack::getHoverName));
                    t.creativeTab = creativeTab(item, mc, lang);
                    t.tags = itemTags(item);
                    out.add(t);
                }
            }
        }
        if (request.kinds.contains(Target.Kind.EFFECT)) {
            for (MobEffect effect : Registry.MOB_EFFECT) {
                ResourceLocation id = Registry.MOB_EFFECT.getKey(effect);
                if (!request.namespaces.contains(id.getNamespace())) {
                    continue;
                }
                Target t = Target.effect(id, effect);
                nameJobs.add(new NameJob(t, effect.getDescriptionId(), effect::getDisplayName));
                t.effectCategory = effect.getCategory().name();
                t.color = effect.getColor();
                t.instant = effect.isInstantenous();
                out.add(t);
            }
        }
        if (request.kinds.contains(Target.Kind.ENTITY)) {
            if (mc.level == null) {
                throw new IllegalStateException("导出实体需要先进入世界");
            }
            for (EntityType<?> type : Registry.ENTITY_TYPE) {
                ResourceLocation id = Registry.ENTITY_TYPE.getKey(type);
                if (!request.namespaces.contains(id.getNamespace())) {
                    continue;
                }
                Target t = Target.entity(id, type);
                nameJobs.add(new NameJob(t, type.getDescriptionId(), type::getDescription));
                t.entityCategory = type.getCategory().name();
                t.width = type.getDimensions().width;
                t.height = type.getDimensions().height;
                try {
                    Entity entity = type.create(mc.level);
                    if (entity != null) {
                        if (entity instanceof net.minecraft.world.entity.LivingEntity) {
                            t.maxHealth = ((net.minecraft.world.entity.LivingEntity) entity).getMaxHealth();
                        }
                        t.fireImmune = entity.fireImmune();
                        t.tameable = entity instanceof TamableAnimal;
                        try {
                            t.renderer = mc.getEntityRenderDispatcher().getRenderer(entity).getClass().getName();
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable e) {
                    ExporterLog.LOG.debug("实体属性读取失败 {}: {}", id, e.toString());
                }
                out.add(t);
            }
        }
        if (request.kinds.contains(Target.Kind.FLUID)) {
            for (Fluid fluid : Registry.FLUID) {
                ResourceLocation id = Registry.FLUID.getKey(fluid);
                if (fluid == Fluids.EMPTY || !request.namespaces.contains(id.getNamespace())) {
                    continue;
                }
                // 流体注册表里 source 与 flowing 各一条，只导出 source
                if (!fluid.isSource(fluid.defaultFluidState())) {
                    continue;
                }
                Target t = Target.fluid(id, fluid);
                Item bucket = fluid.getBucket();
                if (bucket != Items.AIR) {
                    t.bucket = new ItemStack(bucket);
                }
                if (!t.bucket.isEmpty()) {
                    // 桶名已经带材质等参数（如格雷科技的 %s 桶），比原始键更可靠
                    nameJobs.add(new NameJob(t, t.bucket.getDescriptionId(), t.bucket::getHoverName));
                }
                t.stillTexture = Services.PLATFORM.fluidStillTexture(fluid);
                if (t.stillTexture == null) {
                    t.stillTexture = guessStillTexture(fluid);
                }
                t.flowingTexture = Services.PLATFORM.fluidFlowingTexture(fluid);
                t.fluidColor = Services.PLATFORM.fluidTint(fluid);
                if (fluid == Fluids.WATER && (t.fluidColor < 0 || (t.fluidColor & 0xFFFFFF) == 0xFFFFFF)) {
                    // 原版水靠群系着色，无状态接口常返回白色或未知，用默认水色
                    t.fluidColor = 0xFF3F76E4;
                }
                out.add(t);
            }
        }
        fillNames(nameJobs, lang);
        for (Target t : out) {
            if (t.kind == Target.Kind.ITEM && t.nameZh.trim().isEmpty() && t.nameEn.trim().isEmpty()) {
                // 中英文翻译都缺失时退化为本地化 key（item.foo.bar），避免 JSON 里名称为空
                String locKey = t.stack.getItem().getDescriptionId();
                t.nameZh = locKey;
                t.nameEn = locKey;
            }
        }
        for (Target t : out) {
            if (t.kind == Target.Kind.FLUID) {
                finishFluidName(t, lang);
            }
        }
        // 技术性实体（中英文名都缺失）不参与导出，需等名字解析完再剔除
        out.removeIf(t -> t.kind == Target.Kind.ENTITY
                && t.nameZh.trim().isEmpty() && t.nameEn.trim().isEmpty());
        return out;
    }

    /** 流体没有统一的 descriptionId：依次试 fluid / block / 桶物品，最后用注册名转写。 */
    private static void finishFluidName(Target t, LanguagePair lang) {
        String fromPlatform = Services.PLATFORM.fluidTranslationKey(t.fluid);
        String[] candidates = {
                fromPlatform,
                "fluid." + t.id.getNamespace() + "." + t.id.getPath(),
                "block." + t.id.getNamespace() + "." + t.id.getPath(),
                "item." + t.id.getNamespace() + "." + t.id.getPath() + "_bucket",
                "item." + t.id.getNamespace() + "." + t.id.getPath(),
        };
        for (String key : candidates) {
            if (key == null || key.trim().isEmpty()) {
                continue;
            }
            if (t.nameZh.trim().isEmpty()) {
                t.nameZh = resolve(lang.zh, key);
            }
            if (t.nameEn.trim().isEmpty()) {
                t.nameEn = resolve(lang.en, key);
            }
            if (!t.nameZh.trim().isEmpty() && !t.nameEn.trim().isEmpty()) {
                break;
            }
        }
        // 桶名（如“乙酸桶 / Acetic Acid Bucket”）属于容器，流体资料应显示为“乙酸流体 / Acetic Acid Fluid”
        t.nameZh = toFluidName(t.nameZh, true);
        t.nameEn = toFluidName(t.nameEn, false);
        fillFallbackName(t);
    }

    /** 把沿用的桶名改写成流体名：去掉结尾的「桶 / Bucket」，换成「流体 / Fluid」。 */
    private static String toFluidName(String name, boolean zh) {
        if (name == null || name.trim().isEmpty()) {
            return name;
        }
        String trimmed = name.trim();
        if (zh) {
            if (trimmed.endsWith("桶")) {
                String base = trimmed.substring(0, trimmed.length() - 1).trim();
                if (!base.isEmpty()) {
                    return base + "流体";
                }
            }
            return trimmed;
        }
        int suffix = "bucket".length();
        if (trimmed.length() > suffix
                && trimmed.regionMatches(true, trimmed.length() - suffix, "bucket", 0, suffix)) {
            String base = trimmed.substring(0, trimmed.length() - suffix).trim();
            if (!base.isEmpty()) {
                return base + " Fluid";
            }
        }
        return trimmed;
    }

    /** 模组漏写翻译时用注册名转写英文名，避免 JSON 里名称双空。 */
    private static void fillFallbackName(Target t) {
        if (!t.nameEn.trim().isEmpty()) {
            return;
        }
        if (!t.nameZh.trim().isEmpty()) {
            t.nameEn = t.nameZh;
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String part : t.id.getPath().split("_")) {
            if (part.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        t.nameEn = sb.toString();
    }

    /** 无平台接口时按原版命名习惯猜静止贴图。 */
    private static ResourceLocation guessStillTexture(Fluid fluid) {
        ResourceLocation id = Registry.FLUID.getKey(fluid);
        for (String dir : new String[]{"block", "fluid"}) {
            ResourceLocation candidate = new ResourceLocation(
                    id.getNamespace(), "textures/" + dir + "/" + id.getPath() + "_still.png");
            try {
                if (Minecraft.getInstance().getResourceManager().getResource(candidate) != null) {
                    return candidate;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 1.16.5 没有 ItemStack#getTags，从标签表反查该物品所属标签。 */
    private static String itemTags(Item item) {
        try {
            java.util.Collection<?> tags = ItemTags.getAllTags().getMatchingTags(item);
            List<String> ids = new ArrayList<>();
            for (Object tag : tags) {
                ids.add(String.valueOf(tag));
            }
            java.util.Collections.sort(ids);
            return "[" + String.join(",", ids) + "]";
        } catch (Throwable e) {
            return "[]";
        }
    }

    /**
     * 用物品/实体的显示名（Component）取值，而不是直接查语言表。
     *
     * <p>模组常用带参数的翻译（格雷科技的材料物品就是 {@code %s 桶} 这类），
     * 直接读语言表只能拿到带 {@code %s} 的模板；Component 会带上参数一起解析。
     * 两种语言靠反射替换语言单例的翻译表实现，取完立即归还。
     */
    private static void fillNames(List<NameJob> jobs, LanguagePair lang) {
        if (jobs.isEmpty()) {
            return;
        }
        Map<String, String> backup = snapshotLanguage();
        if (backup == null) {
            // 拿不到原语言表就不敢替换：直接用当前语言下的显示名兜底，避免导出模板
            for (NameJob job : jobs) {
                String value = clean(rawDisplayName(job));
                job.target.nameZh = value;
                job.target.nameEn = value;
            }
            return;
        }
        try {
            if (lang.zh != null && !lang.zh.isEmpty()) {
                applyLanguage(lang.zh);
                for (NameJob job : jobs) {
                    job.target.nameZh = resolveName(job, lang.zh);
                }
            }
            if (lang.en != null && !lang.en.isEmpty()) {
                applyLanguage(lang.en);
                for (NameJob job : jobs) {
                    job.target.nameEn = resolveName(job, lang.en);
                }
            }
        } finally {
            applyLanguage(backup);
        }
    }

    private static String resolveName(NameJob job, Map<String, String> language) {
        String value = clean(rawDisplayName(job));
        if (unresolved(value, job.key) || hasPlaceholder(value)) {
            return resolve(language, job.key);
        }
        return value;
    }

    private static String rawDisplayName(NameJob job) {
        try {
            Component name = job.displayName.get();
            return name == null ? "" : name.getString();
        } catch (Throwable e) {
            return "";
        }
    }

    /**
     * 官方映射与 1.15.2 MCP 的语言单例类名不同（Language / LanguageMap），
     * 编译期不能直接引用，运行时按序探测；成员名两边一致。
     */
    private static synchronized boolean checkLanguageApi() {
        if (languageApiChecked) {
            return languageForceData != null;
        }
        languageApiChecked = true;
        for (String name : LANGUAGE_CLASS_NAMES) {
            try {
                Class<?> clazz = Class.forName(name);
                Method forceData = clazz.getMethod("forceData", Map.class);
                Method getInstance = clazz.getMethod("getInstance");
                Field storage = clazz.getDeclaredField("storage");
                storage.setAccessible(true);
                languageForceData = forceData;
                languageGetInstance = getInstance;
                languageStorage = storage;
                return true;
            } catch (Throwable ignored) {
                // 该映射名不适用，继续试下一个
            }
        }
        ExporterLog.LOG.warn("找不到可用的语言单例，名称将退回语言表直查");
        return false;
    }

    private static void applyLanguage(Map<String, String> language) {
        if (language == null || !checkLanguageApi()) {
            return;
        }
        try {
            languageForceData.invoke(null, language);
        } catch (Throwable e) {
            ExporterLog.LOG.warn("语言表切换失败: {}", e.toString());
        }
    }

    /** 反射读出当前语言表的副本，替换前后用它还原。 */
    @SuppressWarnings("unchecked")
    private static Map<String, String> snapshotLanguage() {
        if (!checkLanguageApi()) {
            return null;
        }
        try {
            Object instance = languageGetInstance.invoke(null);
            Object value = languageStorage.get(instance);
            if (value instanceof Map) {
                return new HashMap<>((Map<String, String>) value);
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("语言表快照失败: {}", e.toString());
        }
        return null;
    }

    private static String resolve(Map<String, String> language, String key) {
        if (language == null) {
            return "";
        }
        String value = language.get(key);
        if (value == null || value.equals(key)) {
            String alternate = language.get(key + ".name");
            if (alternate != null && !alternate.equals(key + ".name")) {
                alternate = clean(alternate);
                return hasPlaceholder(alternate) ? "" : alternate;
            }
            return "";
        }
        value = clean(value);
        return hasPlaceholder(value) ? "" : value;
    }

    /** 模组名里常带 {@code §r} 这类格式码，写进 JSON 会变成乱码字符。 */
    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("§.", "").trim();
    }

    /** 翻译缺失时 Component 会原样返回键名，这类值视为无效。 */
    private static boolean unresolved(String value, String key) {
        return value == null || value.trim().isEmpty() || value.equals(key)
                || value.startsWith("item.") || value.startsWith("block.")
                || value.startsWith("entity.") || value.startsWith("effect.");
    }

    /** 原始翻译里可能残留 {@code %s} 这类占位符，导出后会露出模板，视为无效。 */
    private static boolean hasPlaceholder(String value) {
        return value != null && value.matches("(?s).*%\\d*\\$?[sSdDfFxX].*");
    }

    /**
     * 1.19.2 没有按语言代码加载整张语言表的公开接口，
     * 这里直接从资源包读取各命名空间的 lang 文件合并成表。
     */
    /** 数据包物品没有可查的翻译键：把同一个显示名分别按 zh_cn / en_us 渲染一次。 */
    public static String[] localizedDisplayName(Supplier<Component> name) {
        LanguagePair lang = loadLanguages();
        Map<String, String> backup = snapshotLanguage();
        String zh = "";
        String en = "";
        try {
            if (backup != null && lang.zh != null && !lang.zh.isEmpty()) {
                applyLanguage(lang.zh);
                zh = clean(rawDisplayName(name));
            }
            if (backup != null && lang.en != null && !lang.en.isEmpty()) {
                applyLanguage(lang.en);
                en = clean(rawDisplayName(name));
            }
        } finally {
            if (backup != null) {
                applyLanguage(backup);
            }
        }
        if (zh.isEmpty() || en.isEmpty()) {
            String raw = clean(rawDisplayName(name));
            if (zh.isEmpty()) {
                zh = raw;
            }
            if (en.isEmpty()) {
                en = raw;
            }
        }
        return new String[]{zh, en};
    }
    /** 当前语言下的显示名原文。 */
    private static String rawDisplayName(Supplier<Component> name) {
        try {
            Component component = name.get();
            return component == null ? "" : component.getString();
        } catch (Throwable e) {
            return "";
        }
    }

    private static LanguagePair cachedLanguages;
    private static long cachedLanguagesAt;

    private static LanguagePair loadLanguages() {
        long now = System.currentTimeMillis();
        if (cachedLanguages != null && now - cachedLanguagesAt < 60_000L) {
            return cachedLanguages;
        }
        LanguagePair pair = new LanguagePair();
        pair.zh = loadLanguage("zh_cn");
        pair.en = loadLanguage("en_us");
        cachedLanguages = pair;
        cachedLanguagesAt = now;
        return pair;
    }

    private static Map<String, String> loadLanguage(String code) {
        Map<String, String> out = new HashMap<>();
        boolean fromPack = false;
        try {
            net.minecraft.server.packs.resources.ResourceManager rm = Minecraft.getInstance().getResourceManager();
            java.util.Collection<ResourceLocation> files = rm.listResources("lang",
                    path -> path.endsWith("/" + code + ".json") || path.equals(code + ".json"));
            for (ResourceLocation file : files) {
                fromPack = true;
                try (java.io.InputStream in = rm.getResource(file).getInputStream()) {
                    mergeLanguage(out, in);
                } catch (Throwable ignored) {
                    // 单个语言文件损坏不影响其它命名空间
                }
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("语言表（资源包）加载失败 {}: {}", code, e.toString());
        }
        // 资源管理器在某些 loader/资源包组合下拿不到模组内置语言，再从 classpath 直接读一遍兜底。
        int direct = 0;
        try {
            java.util.LinkedHashSet<String> namespaces =
                    new java.util.LinkedHashSet<>(io.github.zgxhzhr.meowarchive.exporter.platform.Services.PLATFORM.loadedModIds());
            namespaces.add("minecraft");
            ClassLoader cl = RegistryScanner.class.getClassLoader();
            for (String ns : namespaces) {
                try (java.io.InputStream in = cl.getResourceAsStream("assets/" + ns + "/lang/" + code + ".json")) {
                    if (in == null) {
                        continue;
                    }
                    mergeLanguage(out, in);
                    direct++;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("语言表（classpath）加载失败 {}: {}", code, e.toString());
        }
        ExporterLog.LOG.info("语言 {} 加载完成：资源包={} classpath={} 键={}",
                code, fromPack, direct, out.size());
        return out;
    }

    private static void mergeLanguage(Map<String, String> out, java.io.InputStream in) {
        JsonObject json = GSON.fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), JsonObject.class);
        if (json == null) {
            return;
        }
        for (java.util.Map.Entry<String, com.google.gson.JsonElement> field : json.entrySet()) {
            if (field.getValue().isJsonPrimitive()) {
                out.put(field.getKey(), field.getValue().getAsString());
            }
        }
    }

    private static java.lang.ref.WeakReference<net.minecraft.client.multiplayer.ClientLevel> creativeLevel;

    private static String creativeTab(Item item, Minecraft mc, LanguagePair lang) {
        if (creativeTabs == null || creativeLevel.get() != mc.level) {
            creativeLevel = new java.lang.ref.WeakReference<>(mc.level);
            creativeTabs = new HashMap<>();
            creativeVariants = new HashMap<>();
            searchVariants = new HashMap<>();
            for (CreativeModeTab tab : CreativeModeTab.TABS) {
                if (tab == null) {
                    continue;
                }
                // 搜索页包含所有物品，会把真实分类覆盖掉。1.14.4～1.16.5 没有搜索页显示集合接口，
                // 这里直接填充搜索标签页，只收集带 NBT 的栈作为搜索栏补充候选，不参与分类。
                if (tab == CreativeModeTab.TAB_SEARCH) {
                    NonNullList<ItemStack> searchItems = NonNullList.create();
                    try {
                        tab.fillItemList(searchItems);
                    } catch (Throwable e) {
                        ExporterLog.LOG.warn("读取搜索标签页失败: {}", e.toString());
                        continue;
                    }
                    for (ItemStack stack : searchItems) {
                        if (stack != null && !stack.isEmpty() && stack.hasTag()) {
                            searchVariants.computeIfAbsent(stack.getItem(), k -> new ArrayList<>()).add(stack.copy());
                        }
                    }
                    continue;
                }
                // 快捷栏页在客户端填充时直接抛异常
                if (tab == CreativeModeTab.TAB_HOTBAR) {
                    continue;
                }
                String name;
                try {
                    // 1.15.2 的 getName() 直接返回翻译键（如 itemGroup.combat），需要自行查语言表
                    name = tabName(tab, lang);
                } catch (Throwable e) {
                    name = "未知";
                }
                NonNullList<ItemStack> items = NonNullList.create();
                try {
                    tab.fillItemList(items);
                } catch (Throwable e) {
                    ExporterLog.LOG.warn("读取标签页 {} 失败: {}", name, e.toString());
                    continue;
                }
                for (ItemStack stack : items) {
                        if (stack == null || stack.isEmpty()) {
                            continue;
                        }
                        creativeTabs.putIfAbsent(stack.getItem(), name);
                        creativeVariants.computeIfAbsent(stack.getItem(), k -> new ArrayList<>()).add(stack.copy());
                    }
            }
        }
        return creativeTabs.getOrDefault(item, "未知");
    }

    /** 把创造栏的翻译键（itemGroup.combat）翻成可读名。 */
    private static String tabName(CreativeModeTab tab, LanguagePair lang) {
        String raw = tab.getName();
        if (raw == null || raw.isEmpty()) {
            return "未知";
        }
        String zh = resolve(lang.zh, raw);
        if (!zh.isEmpty()) {
            return zh;
        }
        String en = resolve(lang.en, raw);
        if (!en.isEmpty()) {
            return en;
        }
        return raw;
    }

    /** 物品本体 + 该物品在创造物品栏里实际出现的 NBT 变体。 */
    private static List<Variant> itemVariants(Item item) {
        List<Variant> out = new ArrayList<>();
        out.add(new Variant(new ItemStack(item), "", false));
        if (creativeVariants == null && searchVariants == null) return out;
        if ((creativeVariants == null || !creativeVariants.containsKey(item))
                && (searchVariants == null || !searchVariants.containsKey(item))) return out;
        Set<ItemIdentity> seen = new HashSet<>();
        seen.add(new ItemIdentity(out.get(0).stack()));
        Set<String> labels = new HashSet<>();
        for (boolean searchOnly : new boolean[]{false, true}) {
            Map<Item, List<ItemStack>> source = searchOnly ? searchVariants : creativeVariants;
            List<ItemStack> candidates = source == null ? null : source.get(item);
            if (candidates == null) continue;
            for (ItemStack creative : candidates) {
                if (out.size() >= MAX_VARIANTS) return out;
                if (creative == null || creative.isEmpty() || !seen.add(new ItemIdentity(creative))) continue;
                ItemStack stack = creative.copy();
                stack.setCount(1);
                String label = uniqueLabel(labelOf(stack.hasTag() ? stack.getTag() : new CompoundTag(), out.size()), labels);
                out.add(new Variant(stack, label, searchOnly));
            }
        }
        return out;
    }

    /** 去掉耐久/附魔/名称等非身份 NBT，避免创造页里的多余 NBT 被带出去。 */
    private static String labelOf(CompoundTag tag, int ordinal) {
        if (tag.contains("Potion")) {
            return pathOf(tag.getString("Potion"));
        }
        if (tag.contains("CustomModelData")) {
            return "cmd" + tag.getInt("CustomModelData");
        }
        if (tag.contains("BlockEntityTag")) {
            CompoundTag blockEntity = tag.getCompound("BlockEntityTag");
            if (blockEntity.contains("id")) {
                return pathOf(blockEntity.getString("id"));
            }
        }
        if (tag.contains("EntityTag")) {
            CompoundTag entity = tag.getCompound("EntityTag");
            if (entity.contains("id")) {
                return pathOf(entity.getString("id"));
            }
        }
        return "v" + ordinal;
    }

    private static String pathOf(String id) {
        int colon = id.indexOf(':');
        return sanitize(colon >= 0 ? id.substring(colon + 1) : id);
    }

    private static String uniqueLabel(String raw, Set<String> used) {
        String base = sanitize(raw);
        if (base.isEmpty()) {
            base = "variant";
        }
        if (base.length() > 40) {
            base = base.substring(0, 40);
        }
        String label = base;
        int index = 2;
        while (!used.add(label)) {
            label = base + "_" + index++;
        }
        return label;
    }

    private static String sanitize(String raw) {
        String text = raw == null ? "" : raw.toLowerCase(java.util.Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (char c : text.toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.') {
                sb.append(c);
            } else if (c == ' ' || c == '/' || c == ':') {
                sb.append('_');
            }
        }
        return sb.toString().replaceAll("^_+|_+$", "");
    }

    private static final class Variant {
        private final ItemStack stack;
        private final String label;
        private final boolean searchOnly;

        private Variant(ItemStack stack, String label, boolean searchOnly) {
            this.stack = stack;
            this.label = label;
            this.searchOnly = searchOnly;
        }

        private ItemStack stack() {
            return stack;
        }

        private String label() {
            return label;
        }

        private boolean searchOnly() {
            return searchOnly;
        }
    }

    private static final class LanguagePair {
        Map<String, String> zh;
        Map<String, String> en;
    }

    /** 待解析名字的条目：注册名的翻译键 + 该条目的显示名组件。 */
    private static final class NameJob {
        final Target target;
        final String key;
        final Supplier<Component> displayName;

        NameJob(Target target, String key, Supplier<Component> displayName) {
            this.target = target;
            this.key = key;
            this.displayName = displayName;
        }
    }
}
