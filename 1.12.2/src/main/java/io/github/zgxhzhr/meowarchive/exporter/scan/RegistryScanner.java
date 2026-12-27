package io.github.zgxhzhr.meowarchive.exporter.scan;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.MeowArchive;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemIdentity;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.passive.EntityTameable;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemBucket;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraft.potion.PotionEffect;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.translation.I18n;
import net.minecraft.util.text.translation.LanguageMap;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidUtil;
import net.minecraftforge.fml.common.registry.EntityEntry;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import net.minecraft.nbt.NBTTagCompound;
import java.util.Arrays;
public final class RegistryScanner {
    private static final int MAX_VARIANTS = 256;
    private static Map<Item, String> creativeTabs;
    private static Map<Item, List<ItemStack>> creativeVariants;
    /** 创造栏搜索页展示的带 NBT 物品栈，仅作为待比对的补充候选。 */
    private static Map<Item, List<ItemStack>> searchVariants;
    private static java.lang.ref.WeakReference<net.minecraft.world.World> creativeWorld;
    private static Map<Item, String> oreDict;
    /** 创造栏名的解析依赖扫描时构建的语言表，避免依赖客户端 I18n（部分环境读不到模组语言）。 */
    private static LanguagePair scanLang;
    private static long scanLangAt;
    /** 语言格式化占位符：%s / %d / %f，以及 %1$s 这种带序号的写法。 */
    private static final Pattern PARAMETER_PATTERN = Pattern.compile("%(\\d+\\$)?[\\d.]*[sdf]");
    /** 运行中的 LanguageMap 单例与它的内部映射，用来临时替换带参数模板；反射失败时为 null。 */
    private static Object liveLanguageOwner;
    private static Map<String, String> liveLanguage;
    private static boolean liveLanguageChecked;

    private RegistryScanner() {
    }

    public static List<Target> scan(ExportRequest request) throws Exception {
        Minecraft mc = Minecraft.getMinecraft();
        LanguagePair lang = loadLanguagesCached();
        scanLang = lang;
        List<Target> out = new ArrayList<>();
        if (request.kinds.contains(Target.Kind.ITEM)) {
            for (Item item : ForgeRegistries.ITEMS) {
                ResourceLocation id = item.getRegistryName();
                if (item == Items.AIR || id == null || !request.namespaces.contains(id.getResourceDomain())) {
                    continue;
                }
                // 1.12 的元数据子类型（羊毛颜色等）按创造栏逐条展开；
                // 每条再扩展物品类里以静态字段声明的 NBT 预设变体（1.12 没有组件系统）
                creativeTab(item);
                List<Variant> variants = itemVariants(item);
                if (variants.size() > 1) {
                    ExporterLog.LOG.info("创造栏变体 {}: {} 个", id, variants.size());
                }
                for (Variant variant : variants) {
                        ItemStack variantStack = variant.stack();
                        ResourceLocation variantId = variant.label().isEmpty() ? id
                                : new ResourceLocation(id.getResourceDomain(),
                                        id.getResourcePath() + "_" + variant.label());
                        Target t = Target.item(variantId, variantStack);
                        t.searchVariant = variant.searchOnly();
                        fillNames(t, lang, item.getUnlocalizedName(), variantStack::getDisplayName);
                        if (t.nameZh.isEmpty() && t.nameEn.isEmpty()) {
                            // 中英文翻译都缺失时退化为本地化 key（item.foo.bar），避免 JSON 里名称为空
                            String locKey = item.getUnlocalizedName();
                            t.nameZh = locKey;
                            t.nameEn = locKey;
                        }
                        if (!variant.label().isEmpty()) {
                            t.nameZh = (t.nameZh + " (" + variant.label() + ")").trim();
                            t.nameEn = (t.nameEn + " (" + variant.label() + ")").trim();
                        }
                        t.creativeTab = creativeTab(item);
                        t.tags = oreDictNames(item);
                        out.add(t);
                }
            }
        }
        if (request.kinds.contains(Target.Kind.EFFECT)) {
            for (Potion effect : ForgeRegistries.POTIONS) {
                ResourceLocation id = effect.getRegistryName();
                if (id == null || !request.namespaces.contains(id.getResourceDomain())) {
                    continue;
                }
                Target t = Target.effect(id, effect);
                fillNames(t, lang, effect.getName(),
                        () -> new PotionEffect(effect).getEffectName());
                t.effectCategory = effect.isBeneficial() ? "BENEFICIAL"
                        : (effect.isBadEffect() ? "HARMFUL" : "NEUTRAL");
                t.color = effect.getLiquidColor();
                t.instant = effect.isInstant();
                out.add(t);
            }
        }
        if (request.kinds.contains(Target.Kind.ENTITY)) {
            if (mc.world == null) {
                throw new IllegalStateException("导出实体需要先进入世界");
            }
            for (EntityEntry entry : ForgeRegistries.ENTITIES) {
                ResourceLocation id = entry.getRegistryName();
                if (id == null || !request.namespaces.contains(id.getResourceDomain())) {
                    continue;
                }
                Target t = Target.entity(id, entry.getEntityClass());
                Entity entity = null;
                try {
                    entity = entry.newInstance(mc.world);
                } catch (Throwable e) {
                    ExporterLog.LOG.debug("实体创建失败 {}: {}", id, e.toString());
                }
                if (entity != null) {
                    Entity named = entity;
                    String key = entityNameKey(named);
                    if (key != null) {
                        fillNames(t, lang, key,
                                () -> named.getDisplayName().getUnformattedText());
                    }
                    try {
                        if (entity instanceof EntityLivingBase) {
                            t.maxHealth = ((EntityLivingBase) entity).getMaxHealth();
                        }
                        t.fireImmune = entity.isImmuneToFire();
                        t.tameable = entity instanceof EntityTameable;
                        try {
                            t.renderer = mc.getRenderManager().getEntityRenderObject(entity)
                                    .getClass().getName();
                        } catch (Throwable ignored) {
                        }
                    } catch (Throwable e) {
                        ExporterLog.LOG.debug("实体属性读取失败 {}: {}", id, e.toString());
                    }
                    t.width = entity.width;
                    t.height = entity.height;
                }
                if (t.nameZh.isEmpty() && t.nameEn.isEmpty()) {
                    // 技术性实体（中英文名都缺失），不参与导出
                    continue;
                }
                out.add(t);
            }
        }
        if (request.kinds.contains(Target.Kind.FLUID)) {
            for (Map.Entry<String, Fluid> entry : FluidRegistry.getRegisteredFluids().entrySet()) {
                Fluid fluid = entry.getValue();
                if (fluid == null) {
                    continue;
                }
                ResourceLocation id = fluidId(fluid, entry.getKey());
                if (id == null || !request.namespaces.contains(id.getResourceDomain())) {
                    continue;
                }
                Target t = Target.fluid(id, fluid);
                ItemStack bucket = bucketOf(fluid);
                if (bucket != null && !bucket.isEmpty()) {
                    t.bucket = bucket;
                }
                fillFluidNames(t, lang, id);
                t.stillTexture = normalizeTexture(fluid.getStill());
                t.flowingTexture = normalizeTexture(fluid.getFlowing());
                if (t.stillTexture == null) {
                    t.stillTexture = guessStillTexture(id);
                }
                t.fluidColor = fluid.getColor();
                if (fluid == FluidRegistry.WATER
                        && (t.fluidColor < 0 || (t.fluidColor & 0xFFFFFF) == 0xFFFFFF)) {
                    // 原版水靠群系着色，无状态接口常返回白色或未知，用默认水色
                    t.fluidColor = 0xFF3F76E4;
                }
                out.add(t);
            }
        }
        return out;
    }

    /** 流体注册名通常是 "modid:name"，原版是 "water"/"lava"，统一补成 ResourceLocation。 */
    private static ResourceLocation fluidId(Fluid fluid, String fallbackName) {
        String name = null;
        try {
            name = FluidRegistry.getDefaultFluidName(fluid);
        } catch (Throwable ignored) {
        }
        if (name == null || name.isEmpty()) {
            name = fallbackName;
        }
        if ((name == null || name.isEmpty()) && fluid != null) {
            name = fluid.getName();
        }
        if (name == null || name.isEmpty()) {
            return null;
        }
        try {
            return name.contains(":") ? new ResourceLocation(name) : new ResourceLocation("minecraft", name);
        } catch (Throwable e) {
            return null;
        }
    }

    /** 桶优先走 FluidUtil，取不到时遍历物品注册表里的 ItemBucket。 */
    private static ItemStack bucketOf(Fluid fluid) {
        try {
            ItemStack stack = FluidUtil.getFilledBucket(new FluidStack(fluid, 1000));
            if (stack != null && !stack.isEmpty()) {
                return stack;
            }
        } catch (Throwable ignored) {
        }
        try {
            for (Item item : ForgeRegistries.ITEMS) {
                if (!(item instanceof ItemBucket)) {
                    continue;
                }
                ItemStack stack = new ItemStack(item);
                FluidStack contained = FluidUtil.getFluidContained(stack);
                if (contained != null && contained.getFluid() == fluid) {
                    return stack;
                }
            }
        } catch (Throwable ignored) {
        }
        return ItemStack.EMPTY;
    }

    /** 流体贴图名多为 "blocks/water_still"，补全为可直接读取的资源路径。 */
    private static ResourceLocation normalizeTexture(ResourceLocation texture) {
        if (texture == null) {
            return null;
        }
        String path = texture.getResourcePath();
        if (!path.startsWith("textures/")) {
            path = "textures/" + path;
        }
        if (!path.endsWith(".png")) {
            path = path + ".png";
        }
        return new ResourceLocation(texture.getResourceDomain(), path);
    }

    /** 无静止贴图时按原版命名习惯猜。 */
    private static ResourceLocation guessStillTexture(ResourceLocation id) {
        for (String dir : new String[]{"block", "fluid"}) {
            try {
                ResourceLocation candidate = new ResourceLocation(
                        id.getResourceDomain(), "textures/" + dir + "/" + id.getResourcePath() + "_still.png");
                if (Minecraft.getMinecraft().getResourceManager().getResource(candidate) != null) {
                    return candidate;
                }
            } catch (Throwable ignored) {
                // 该候选不存在即继续尝试下一个
            }
        }
        return null;
    }

    /** 流体没有统一的 descriptionId：依次试 fluid / block / 桶物品，最后用注册名转写。 */
    private static void fillFluidNames(Target t, LanguagePair lang, ResourceLocation id) {
        if (t.bucket != null && !t.bucket.isEmpty()) {
            // 桶名已经带材质等参数（如格雷科技的 %s 桶），比原始键更可靠
            ItemStack bucket = t.bucket;
            fillNames(t, lang, bucket.getUnlocalizedName(),
                    () -> bucket.getDisplayName());
        }
        String fromFluid = t.fluid == null ? null : t.fluid.getUnlocalizedName();
        String[] candidates = {
                fromFluid,
                "fluid." + id.getResourceDomain() + "." + id.getResourcePath(),
                "block." + id.getResourceDomain() + "." + id.getResourcePath(),
                "item." + id.getResourceDomain() + "." + id.getResourcePath() + "_bucket",
                "item." + id.getResourceDomain() + "." + id.getResourcePath(),
        };
        for (String key : candidates) {
            if (key == null || key.isEmpty()) {
                continue;
            }
            if (t.nameZh.isEmpty()) {
                t.nameZh = resolve(lang.zh, key);
            }
            if (t.nameEn.isEmpty()) {
                t.nameEn = resolve(lang.en, key);
            }
            if (!t.nameZh.isEmpty() && !t.nameEn.isEmpty()) {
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
        if (name == null || name.isEmpty()) {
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
        if (!t.nameEn.isEmpty()) {
            return;
        }
        if (!t.nameZh.isEmpty()) {
            t.nameEn = t.nameZh;
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String part : t.id.getResourcePath().split("_")) {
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

    /**
     * 1.12.2 的实体名走 EntityList 的字符串映射，语言键是 entity.&lt;映射名&gt;.name。
     */
    private static String entityNameKey(Entity entity) {
        try {
            String name = EntityList.getEntityString(entity);
            if (name != null && !name.isEmpty()) {
                return "entity." + name;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void fillNames(Target t, LanguagePair lang, String key,
                                  Supplier<String> display) {
        t.nameZh = resolveName(lang.zh, lang.en, key, display);
        t.nameEn = resolveName(lang.en, lang.zh, key, display);
    }

    /**
     * 取物品/实体/效果的本地化名称。
     *
     * <p>模组常用带参数的翻译（格雷的「%s 桶」这类），直接查 .lang 只能拿到模板。
     * 此时把运行中语言表里的这个键临时换成目标语言，再调一次显示名：
     * 模组的格式化调用会把参数带出来，取完立即还原。目标语言仍解析不出来时，
     * 用另一种语言的成品名兜底，保证不会把可见的 {@code %s} 写进 JSON。
     */
    private static String resolveName(Map<String, String> language, Map<String, String> other,
                                      String key, Supplier<String> display) {
        if (language == null || key == null) {
            return "";
        }
        String value = resolve(language, key);
        if (invalid(value, key)) {
            value = formattedName(language, key, display);
        }
        if (invalid(value, key)) {
            value = resolve(other, key);
        }
        if (invalid(value, key)) {
            value = formattedName(other, key, display);
        }
        return invalid(value, key) ? "" : value;
    }

    /** 用目标语言的模板替换当前语言表里的条目，再取显示名，让模组把参数一并格式化。 */
    private static String formattedName(Map<String, String> language, String key,
                                        Supplier<String> display) {
        if (display == null || language == null) {
            return "";
        }
        Map<String, String> live = liveLanguage();
        if (live == null) {
            // 反射不可用：显示名带着当前语言解析好的参数，另一种语言只能回退到它
            try {
                return clean(display.get());
            } catch (Throwable e) {
                return "";
            }
        }
        String template = resolve(language, key);
        if (template.isEmpty()) {
            return "";
        }
        synchronized (liveLanguageOwner) {
            String saved = live.put(key, template);
            String savedName = live.put(key + ".name", template);
            try {
                return clean(display.get());
            } catch (Throwable e) {
                return "";
            } finally {
                restore(live, key, saved);
                restore(live, key + ".name", savedName);
            }
        }
    }

    private static void restore(Map<String, String> live, String key, String value) {
        if (value == null) {
            live.remove(key);
        } else {
            live.put(key, value);
        }
    }

    /** LanguageMap 的单例与内部映射都是私有的，只能反射取；取不到就退化为显示名。 */
    @SuppressWarnings("unchecked")
    private static Map<String, String> liveLanguage() {
        if (!liveLanguageChecked) {
            liveLanguageChecked = true;
            try {
                Field instanceField = LanguageMap.class.getDeclaredField("instance");
                instanceField.setAccessible(true);
                liveLanguageOwner = instanceField.get(null);
                Field listField = LanguageMap.class.getDeclaredField("languageList");
                listField.setAccessible(true);
                liveLanguage = (Map<String, String>) listField.get(liveLanguageOwner);
            } catch (Throwable e) {
                ExporterLog.LOG.warn("读取运行中语言表失败，带参数翻译退回显示名: {}", e.toString());
            }
        }
        return liveLanguage;
    }

    private static String resolve(Map<String, String> language, String key) {
        if (language == null || key == null) {
            return "";
        }
        String value = language.get(key);
        if (value == null || value.equals(key)) {
            String alternate = language.get(key + ".name");
            if (alternate != null && !alternate.equals(key + ".name")) {
                return clean(alternate);
            }
            return "";
        }
        return clean(value);
    }

    /** 名称里的 §r 这类格式码写进 JSON 会变成乱码字符。 */
    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("§.", "").trim();
    }

    /** 翻译缺失时会原样返回键名；仍带 %s 说明参数没解析出来，同样视为无效。 */
    private static boolean invalid(String value, String key) {
        return value == null || value.isEmpty() || value.equals(key)
                || hasParameter(value)
                || value.startsWith("item.") || value.startsWith("block.")
                || value.startsWith("entity.") || value.startsWith("effect.")
                || value.startsWith("Format error");
    }

    private static boolean hasParameter(String value) {
        return value != null && PARAMETER_PATTERN.matcher(value).find();
    }

    private static LanguagePair loadLanguages() {
        LanguagePair pair = new LanguagePair();
        pair.zh = loadLanguage("zh_cn");
        pair.en = loadLanguage("en_us");
        return pair;
    }

    /** 语言文件 60 秒内复用：目标选择器反复打开时不用每次都扫一遍所有模组的 lang。 */
    private static LanguagePair loadLanguagesCached() {
        long now = System.currentTimeMillis();
        if (scanLang != null && now - scanLangAt < 60_000L) {
            return scanLang;
        }
        LanguagePair pair = loadLanguages();
        scanLang = pair;
        scanLangAt = now;
        return pair;
    }

    /**
     * 1.12.2 的语言文件是 .lang。先按资源域从资源管理器读，再从模组源文件直读一遍：
     * 某些情况下资源管理器会把自己的资源域判为不存在（模型/贴图正常，但 lang 读不到），
     * 直读模组 jar 可以绕开这个差异，且对目录形式的开发环境同样有效。
     * 不依赖 I18n，因为客户端当前只有一种语言。
     */
    private static Map<String, String> loadLanguage(String code) {
        Map<String, String> out = new HashMap<>();
        Minecraft mc = Minecraft.getMinecraft();
        IResourceManager rm = mc.getResourceManager();
        for (String domain : rm.getResourceDomains()) {
            try {
                IResource resource = rm.getResource(new ResourceLocation(domain, "lang/" + code + ".lang"));
                if (resource == null) {
                    continue;
                }
                try (InputStream in = resource.getInputStream()) {
                    readLanguage(in, out);
                }
            } catch (Throwable ignored) {
                // 该命名空间没有这个语言文件，或资源管理器读不到，不影响其它命名空间
            }
        }
        for (net.minecraftforge.fml.common.ModContainer container
                : net.minecraftforge.fml.common.Loader.instance().getIndexedModList().values()) {
            try {
                readModLanguage(container.getSource(), code, out);
            } catch (Throwable e) {
                ExporterLog.LOG.debug("读取模组语言失败 {}: {}", container.getModId(), e.toString());
            }
        }
        ExporterLog.LOG.info("语言 {}：{} 条", code, out.size());
        return out;
    }

    private static void readModLanguage(java.io.File source, String code, Map<String, String> out)
            throws Exception {
        if (source == null || !source.exists()) {
            return;
        }
        String suffix = "/lang/" + code + ".lang";
        if (source.isDirectory()) {
            java.io.File assets = new java.io.File(source, "assets");
            java.io.File[] domains = assets.listFiles();
            if (domains == null) {
                return;
            }
            for (java.io.File domain : domains) {
                java.io.File lang = new java.io.File(domain, "lang/" + code + ".lang");
                if (lang.isFile()) {
                    try (InputStream in = new java.io.FileInputStream(lang)) {
                        readLanguage(in, out);
                    }
                }
            }
            return;
        }
        java.util.zip.ZipFile zip = new java.util.zip.ZipFile(source);
        try {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                java.util.zip.ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith("assets/") && name.endsWith(suffix)) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        readLanguage(in, out);
                    }
                }
            }
        } finally {
            zip.close();
        }
    }

    private static void readLanguage(InputStream in, Map<String, String> out) throws Exception {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq > 0) {
                    out.put(line.substring(0, eq), line.substring(eq + 1));
                }
            }
        }
    }

    private static String creativeTab(Item item) {
        ensureCreativeCache();
        String tab = creativeTabs.get(item);
        return tab == null ? "未知" : tab;
    }

    /** 该物品在创造栏里出现的全部元数据变体；不在创造栏中的物品退回默认栈。 */
    private static List<ItemStack> variants(Item item) {
        ensureCreativeCache();
        List<ItemStack> variants = creativeVariants.get(item);
        if (variants == null || variants.isEmpty()) {
            return Collections.singletonList(new ItemStack(item));
        }
        List<ItemStack> copy = new ArrayList<>(variants);
        copy.sort(Comparator.comparingInt(ItemStack::getMetadata));
        return copy;
    }

    private static void ensureCreativeCache() {
        Minecraft mc = Minecraft.getMinecraft();
        net.minecraft.world.World world = mc == null ? null : mc.world;
        if (creativeTabs != null && creativeWorld != null && creativeWorld.get() == world) {
            return;
        }
        creativeWorld = new java.lang.ref.WeakReference<>(world);
        creativeTabs = new HashMap<>();
        creativeVariants = new HashMap<>();
        searchVariants = new HashMap<>();
        for (CreativeTabs tab : CreativeTabs.CREATIVE_TAB_ARRAY) {
            // 搜索页包含所有物品，会把真实分类覆盖掉；hotbar 页在客户端直接抛异常
            if (tab == null || tab == CreativeTabs.SEARCH || tab == CreativeTabs.HOTBAR) {
                continue;
            }
            String name;
            try {
                // 1.12.2 的 getTabLabel() 只有 "modid.xxx"，真正的翻译键是 itemGroup.<label>
                String key = "itemGroup." + tab.getTabLabel();
                name = scanLang == null ? "" : resolve(scanLang.zh, key);
                if (name.isEmpty()) {
                    name = I18n.translateToLocal(key);
                }
                if (name.isEmpty()) {
                    name = "未知";
                }
            } catch (Throwable e) {
                name = "未知";
            }
            NonNullList<ItemStack> items = NonNullList.create();
            try {
                tab.displayAllRelevantItems(items);
            } catch (Throwable e) {
                ExporterLog.LOG.warn("读取标签页 {} 失败: {}", name, e.toString());
                continue;
            }
            for (ItemStack stack : items) {
                if (stack == null || stack.isEmpty()) {
                    continue;
                }
                Item item = stack.getItem();
                if (!creativeTabs.containsKey(item)) {
                    creativeTabs.put(item, name);
                }
                List<ItemStack> variants = creativeVariants.get(item);
                if (variants == null) {
                    variants = new ArrayList<>();
                    creativeVariants.put(item, variants);
                }
                variants.add(stack.copy());
            }
        }
        // 搜索页单独收集，不写入真实分类；只收集带 NBT 的条目作为补充候选
        collectSearchVariants(CreativeTabs.SEARCH);
    }

    /** 收集搜索页展示的带 NBT 物品栈；不覆盖真实分类，读取失败只告警。 */
    private static void collectSearchVariants(CreativeTabs tab) {
        NonNullList<ItemStack> items = NonNullList.create();
        try {
            tab.displayAllRelevantItems(items);
        } catch (Throwable e) {
            ExporterLog.LOG.warn("读取搜索页物品失败: {}", e.toString());
        }
        for (ItemStack stack : items) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            NBTTagCompound tag = stack.getTagCompound();
            if (tag == null || tag.hasNoTags()) {
                continue;
            }
            Item item = stack.getItem();
            List<ItemStack> variants = searchVariants.get(item);
            if (variants == null) {
                variants = new ArrayList<>();
                searchVariants.put(item, variants);
            }
            variants.add(stack.copy());
        }
    }

    /** 1.12.2 用矿物词典代替标签，把条目所属的全部矿物词典名拼成列表。 */
    private static String oreDictNames(Item item) {
        if (oreDict == null) {
            oreDict = new HashMap<>();
            try {
                for (String name : OreDictionary.getOreNames()) {
                    if (name == null) {
                        continue;
                    }
                    for (ItemStack stack : OreDictionary.getOres(name, false)) {
                        if (stack == null || stack.isEmpty()) {
                            continue;
                        }
                        String existing = oreDict.get(stack.getItem());
                        if (existing == null) {
                            oreDict.put(stack.getItem(), name);
                        } else if (!existing.contains(name)) {
                            oreDict.put(stack.getItem(), existing + "," + name);
                        }
                    }
                }
            } catch (Throwable e) {
                ExporterLog.LOG.warn("读取矿物词典失败: {}", e.toString());
            }
        }
        String names = oreDict.get(item);
        if (names == null) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        String[] parts = names.split(",");
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(parts[i]);
        }
        return sb.append(']').toString();
    }

    /** 界面上可选的命名空间集合：只要物品/效果/实体里出现过就算。 */
    public static Set<String> contentNamespaces() {
        Set<String> out = new HashSet<>();
        try {
            for (ResourceLocation id : ForgeRegistries.ITEMS.getKeys()) {
                out.add(id.getResourceDomain());
            }
            for (ResourceLocation id : ForgeRegistries.POTIONS.getKeys()) {
                out.add(id.getResourceDomain());
            }
            for (ResourceLocation id : ForgeRegistries.ENTITIES.getKeys()) {
                out.add(id.getResourceDomain());
            }
            try {
                for (Map.Entry<String, Fluid> entry : FluidRegistry.getRegisteredFluids().entrySet()) {
                    ResourceLocation id = fluidId(entry.getValue(), entry.getKey());
                    if (id != null) {
                        out.add(id.getResourceDomain());
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("读取内容命名空间失败: {}", e.toString());
        }
        return out;
    }

    /** 物品本体 + 该物品在创造物品栏里实际出现的元数据/NBT 变体 + 搜索页补充候选。 */
    private static List<Variant> itemVariants(Item item) {
        List<Variant> out = new ArrayList<>();
        out.add(new Variant(new ItemStack(item), "", false));
        List<ItemStack> creative = creativeVariants == null ? null : creativeVariants.get(item);
        List<ItemStack> search = searchVariants == null ? null : searchVariants.get(item);
        if ((creative == null || creative.isEmpty()) && (search == null || search.isEmpty())) {
            return out;
        }
        Set<ItemIdentity> seen = new HashSet<>();
        seen.add(new ItemIdentity(out.get(0).stack()));
        Set<String> labels = new HashSet<>();
        boolean full = false;
        // 先基础栈与分类页条目，最后才处理搜索页候选；搜索项不能覆盖真实分类。
        for (int pass = 0; pass < 2 && !full; pass++) {
            boolean searchOnly = pass == 1;
            List<ItemStack> candidates = searchOnly ? search : creative;
            if (candidates == null) {
                continue;
            }
            for (ItemStack creativeStack : candidates) {
                if (creativeStack == null || creativeStack.isEmpty()) {
                    continue;
                }
                if (out.size() >= MAX_VARIANTS) {
                    full = true;
                    break;
                }
                ItemStack stack = creativeStack.copy();
                // 可损坏物品的损伤值是耐久，不是变体身份；其余物品的损伤值就是老版本的元数据。
                if (stack.getMaxDamage() > 0) {
                    stack.setItemDamage(0);
                }
                if (!seen.add(new ItemIdentity(stack))) {
                    continue;
                }
                String label = uniqueLabel(labelOf(stack.getTagCompound(), stack.getMetadata(), out.size()), labels);
                out.add(new Variant(stack, label, searchOnly));
            }
        }
        return out;
    }

    private static String labelOf(NBTTagCompound tag, int meta, int ordinal) {
        if (tag != null) {
            if (tag.hasKey("Potion")) {
                return pathOf(tag.getString("Potion"));
            }
            if (tag.hasKey("CustomModelData")) {
                return "cmd" + tag.getInteger("CustomModelData");
            }
            if (tag.hasKey("BlockEntityTag")) {
                NBTTagCompound blockEntity = tag.getCompoundTag("BlockEntityTag");
                if (blockEntity.hasKey("id")) {
                    return pathOf(blockEntity.getString("id"));
                }
            }
            if (tag.hasKey("EntityTag")) {
                NBTTagCompound entity = tag.getCompoundTag("EntityTag");
                if (entity.hasKey("id")) {
                    return pathOf(entity.getString("id"));
                }
            }
        }
        if (meta != 0) {
            return "meta" + meta;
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
}
