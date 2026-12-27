package io.github.zgxhzhr.meowarchive.exporter.scan;

import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModContainer;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.passive.EntityTameable;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemBucket;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.StringTranslate;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.oredict.OreDictionary;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import net.minecraft.nbt.NBTTagCompound;
import java.util.HashSet;
public final class RegistryScanner {
    private static final int MAX_VARIANTS = 256;
    /** 只改状态/展示、不影响物品身份或外观的 NBT，生成变体时忽略并从变体栈里剔除。 */
    private static Map<Item, String> creativeTabs;
    private static Map<Item, List<ItemStack>> creativeVariants;
    /** 创造栏搜索页展示的带 NBT 物品栈，仅作为待比对的补充候选。 */
    private static Map<Item, List<ItemStack>> searchVariants;
    private static java.lang.ref.WeakReference<net.minecraft.world.World> creativeWorld;
    private static Map<Item, String> oreDict;
    /** 创造栏名的解析依赖扫描时构建的语言表，避免依赖客户端 I18n（部分环境读不到模组语言）。 */
    private static LanguagePair scanLang;
    private static long scanLangAt;
    /** StringTranslate 语言表的反射入口，正式环境的类经过 SRG 重命名，探测失败后不再重试。 */
    private static Field translateInstanceField;
    private static Field translateListField;
    private static boolean languageReflectionFailed;
    private static final java.util.regex.Pattern PLACEHOLDER =
            java.util.regex.Pattern.compile("%(\\d+\\$)?[\\d\\.]*(s|d|f)");

    private RegistryScanner() {
    }

    public static List<Target> scan(ExportRequest request) throws Exception {
        Minecraft mc = Minecraft.getMinecraft();
        LanguagePair lang = loadLanguagesCached();
        scanLang = lang;
        List<Target> out = new ArrayList<>();
        if (request.kinds.contains(Target.Kind.ITEM)) {
            scanItems(request, lang, out);
        }
        if (request.kinds.contains(Target.Kind.EFFECT)) {
            scanEffects(request, lang, out);
        }
        if (request.kinds.contains(Target.Kind.ENTITY)) {
            if (mc.theWorld == null) {
                throw new IllegalStateException("导出实体需要先进入世界");
            }
            scanEntities(request, lang, mc, out);
        }
        if (request.kinds.contains(Target.Kind.FLUID)) {
            scanFluids(request, lang, out);
        }
        return out;
    }

    /** 界面上可选的命名空间集合：只要物品/效果/实体里出现过就算。 */
    @SuppressWarnings("unchecked")
    public static java.util.Set<String> contentNamespaces() {
        java.util.Set<String> out = new java.util.HashSet<>();
        try {
            net.minecraftforge.fml.common.registry.FMLControlledNamespacedRegistry<Item> registry =
                    net.minecraftforge.fml.common.registry.GameData.getItemRegistry();
            for (Object keyObj : registry.getKeys()) {
                out.add(toResourceLocation(String.valueOf(keyObj)).getResourceDomain());
            }
        } catch (Throwable ignored) {
        }
        try {
            for (Potion potion : Potion.potionTypes) {
                if (potion != null) {
                    out.add("minecraft");
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Map<String, Class<? extends Entity>> mapping = EntityList.stringToClassMapping;
            for (Map.Entry<String, Class<? extends Entity>> entry : mapping.entrySet()) {
                out.add(entityId(entry.getKey(), entry.getValue()).getResourceDomain());
            }
        } catch (Throwable ignored) {
        }
        try {
            for (Fluid fluid : FluidRegistry.getRegisteredFluids().values()) {
                if (fluid == null) {
                    continue;
                }
                String name = fluid.getName();
                if (name == null || name.isEmpty()) {
                    continue;
                }
                out.add(fluidId(name, fluid).getResourceDomain());
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 1.7.10 的实体注册名是 "XPOrb" 这类驼峰名；1.12+ 的注册名是下划线。
     * 原版实体统一映射到现代注册名，保证跨版本归档时同一实体能对齐。
     */
    private static final Map<String, String> VANILLA_ENTITY_IDS = new HashMap<>();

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

    private static void scanItems(ExportRequest request, LanguagePair lang, List<Target> out) {
        int startIndex = out.size();
        Map<Target, String> suffixes = new java.util.IdentityHashMap<>();
        try {
            net.minecraftforge.fml.common.registry.FMLControlledNamespacedRegistry<Item> registry =
                    net.minecraftforge.fml.common.registry.GameData.getItemRegistry();
            for (Object keyObj : registry.getKeys()) {
                String key = String.valueOf(keyObj);
                Object value = registry.getObject(new ResourceLocation(key));
                if (!(value instanceof Item)) {
                    continue;
                }
                Item item = (Item) value;
                ResourceLocation id = toResourceLocation(key);
                if (!request.namespaces.contains(id.getResourceDomain())) {
                    continue;
                }
                creativeTab(item);
                List<Variant> variants = itemVariants(item);
                if (variants.size() > 1) {
                    ExporterLog.LOG.info("创造栏变体 {}: {} 个", id, variants.size());
                }
                for (Variant variant : variants) {
                        ItemStack variantStack = variant.stack();
                        String label = variant.label();
                        ResourceLocation variantId = label.isEmpty() ? id
                                : new ResourceLocation(id.getResourceDomain(),
                                        id.getResourcePath() + "_" + label);
                        Target t = Target.item(variantId, variantStack);
                        t.searchVariant = variant.searchOnly();
                        // 保留注册表原始大小写键，避免 ResourceLocation 把 domain 转小写后
                        // 写出的 registerName 与游戏注册表（大小写敏感）不一致
                        t.idKey = label.isEmpty() ? key : key + "_" + label;
                        fillNames(t, lang, variantStack.getUnlocalizedName() + ".name");
                        if (!label.isEmpty()) {
                            suffixes.put(t, label);
                        }
                        t.creativeTab = creativeTab(item);
                        t.tags = oreDictNames(item);
                        out.add(t);
                }
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("扫描物品注册表失败: {}", e.toString());
        }
        fillItemNames(out, lang);
        for (int i = startIndex; i < out.size(); i++) {
            Target t = out.get(i);
            if (t.stack != null && t.nameZh.isEmpty() && t.nameEn.isEmpty()) {
                // 中英文翻译都缺失时退化为本地化 key（item.foo.bar），避免 JSON 里名称为空
                String locKey = t.stack.getUnlocalizedName();
                t.nameZh = locKey;
                t.nameEn = locKey;
            }
            String label = suffixes.get(t);
            if (label != null && !label.isEmpty()) {
                t.nameZh = (t.nameZh + " (" + label + ")").trim();
                t.nameEn = (t.nameEn + " (" + label + ")").trim();
            }
        }
    }

    /**
     * 1.7.10 没有效果注册名，只有 Potion.getName()（驼峰，如 moveSpeed）。
     * 这里映射到 1.12+ 的官方注册名，保证同一效果在不同版本的 registerName 一致。
     */
    private static final Map<String, String> VANILLA_EFFECT_IDS = new HashMap<>();

    static {
        VANILLA_EFFECT_IDS.put("moveSpeed", "speed");
        VANILLA_EFFECT_IDS.put("moveSlowdown", "slowness");
        VANILLA_EFFECT_IDS.put("digSpeed", "haste");
        VANILLA_EFFECT_IDS.put("digSlowdown", "mining_fatigue");
        VANILLA_EFFECT_IDS.put("damageBoost", "strength");
        VANILLA_EFFECT_IDS.put("heal", "instant_health");
        VANILLA_EFFECT_IDS.put("harm", "instant_damage");
        VANILLA_EFFECT_IDS.put("jump", "jump_boost");
        VANILLA_EFFECT_IDS.put("confusion", "nausea");
        VANILLA_EFFECT_IDS.put("regeneration", "regeneration");
        VANILLA_EFFECT_IDS.put("resistance", "resistance");
        VANILLA_EFFECT_IDS.put("fireResistance", "fire_resistance");
        VANILLA_EFFECT_IDS.put("waterBreathing", "water_breathing");
        VANILLA_EFFECT_IDS.put("invisibility", "invisibility");
        VANILLA_EFFECT_IDS.put("blindness", "blindness");
        VANILLA_EFFECT_IDS.put("nightVision", "night_vision");
        VANILLA_EFFECT_IDS.put("hunger", "hunger");
        VANILLA_EFFECT_IDS.put("weakness", "weakness");
        VANILLA_EFFECT_IDS.put("poison", "poison");
        VANILLA_EFFECT_IDS.put("wither", "wither");
        VANILLA_EFFECT_IDS.put("healthBoost", "health_boost");
        VANILLA_EFFECT_IDS.put("absorption", "absorption");
        VANILLA_EFFECT_IDS.put("saturation", "saturation");
    }

    private static void scanEffects(ExportRequest request, LanguagePair lang, List<Target> out) {
        try {
            for (Potion potion : Potion.potionTypes) {
                if (potion == null) {
                    continue;
                }
                String name = potion.getName();
                if (name == null || name.isEmpty()) {
                    continue;
                }
                String path = name.startsWith("potion.") ? name.substring("potion.".length()) : name;
                String mapped = VANILLA_EFFECT_IDS.get(path);
                ResourceLocation id = new ResourceLocation("minecraft", mapped == null ? path : mapped);
                if (!request.namespaces.contains(id.getResourceDomain())) {
                    continue;
                }
                Target t = Target.effect(id, potion);
                fillNames(t, lang, "potion." + path);
                t.effectCategory = potion.isBadEffect() ? "HARMFUL"
                        : "BENEFICIAL";
                t.color = potion.getLiquidColor();
                t.instant = potion.isInstant();
                out.add(t);
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("扫描药水效果失败: {}", e.toString());
        }
    }

    /** 流体：1.8.9 的注册表没有 source/flowing 拆分，遍历全部注册项并按 id 去重。 */
    private static void scanFluids(ExportRequest request, LanguagePair lang, List<Target> out) {
        Map<Fluid, ItemStack> buckets = fluidBuckets();
        Set<String> seen = new java.util.HashSet<>();
        try {
            for (Fluid fluid : FluidRegistry.getRegisteredFluids().values()) {
                if (fluid == null) {
                    continue;
                }
                String name = fluid.getName();
                if (name == null || name.isEmpty()) {
                    continue;
                }
                ResourceLocation id = fluidId(name, fluid);
                if (!request.namespaces.contains(id.getResourceDomain())) {
                    continue;
                }
                if (!seen.add(id.toString())) {
                    continue;
                }
                Target t = Target.fluid(id, fluid);
                ItemStack bucket = buckets.get(fluid);
                if (bucket != null) {
                    t.bucket = bucket.copy();
                }
                t.stillTexture = fluid.getStill();
                t.flowingTexture = fluid.getFlowing();
                if (t.flowingTexture == null) {
                    t.flowingTexture = t.stillTexture;
                }
                try {
                    t.fluidColor = fluid.getColor();
                } catch (Throwable e) {
                    t.fluidColor = -1;
                }
                if (fluid == FluidRegistry.WATER) {
                    // 原版水靠群系着色，无状态接口常返回白色或未知，统一用默认水色
                    t.fluidColor = 0xFF3F76E4;
                }
                fillFluidNames(t, lang, fluid, id);
                out.add(t);
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("扫描流体注册表失败: {}", e.toString());
        }
    }

    /** 桶物品：优先走 Forge 的流体容器注册表，取不到就留空。 */
    private static Map<Fluid, ItemStack> fluidBuckets() {
        Map<Fluid, ItemStack> out = new HashMap<>();
        try {
            FluidContainerRegistry.FluidContainerData[] data =
                    FluidContainerRegistry.getRegisteredFluidContainerData();
            if (data != null) {
                for (FluidContainerRegistry.FluidContainerData entry : data) {
                    if (entry == null || entry.fluid == null || entry.filledContainer == null) {
                        continue;
                    }
                    Fluid fluid = entry.fluid.getFluid();
                    if (fluid != null && !out.containsKey(fluid)) {
                        out.put(fluid, entry.filledContainer);
                    }
                }
            }
        } catch (Throwable e) {
            ExporterLog.LOG.debug("读取流体容器失败: {}", e.toString());
        }
        return out;
    }

    /** 流体注册名 → ResourceLocation：优先沿用流体方块（带命名空间）的注册名。 */
    private static ResourceLocation fluidId(String name, Fluid fluid) {
        try {
            if (name.indexOf(':') > 0) {
                return new ResourceLocation(name);
            }
        } catch (Throwable ignored) {
        }
        try {
            Block block = fluid.getBlock();
            if (block != null) {
                ResourceLocation blockId = Block.blockRegistry.getNameForObject(block);
                if (blockId != null) {
                    return blockId;
                }
            }
        } catch (Throwable ignored) {
        }
        int dot = name.indexOf('.');
        if (dot > 0) {
            return new ResourceLocation(name.substring(0, dot), name.substring(dot + 1));
        }
        return new ResourceLocation("minecraft", name);
    }

    /**
     * 流体没有统一的 descriptionId：依次试 fluid / block / 桶物品，桶名再改写成流体名。
     * 与 1.19.2 的语义保持一致。
     */
    private static void fillFluidNames(Target t, LanguagePair lang, Fluid fluid, ResourceLocation id) {
        String platformKey = null;
        try {
            platformKey = fluid.getUnlocalizedName(new FluidStack(fluid, 1000));
        } catch (Throwable ignored) {
        }
        String namespace = id.getResourceDomain();
        String path = id.getResourcePath();
        String[] candidates = {
                platformKey,
                "fluid." + namespace + "." + path,
                "block." + namespace + "." + path,
                "item." + namespace + "." + path + "_bucket",
                "item." + namespace + "." + path,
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
        // 只带当前语言 lang 的模组：用平台本地化名补当前语言一侧
        try {
            String localized = clean(fluid.getLocalizedName(new FluidStack(fluid, 1000)));
            if (!localized.isEmpty() && !hasPlaceholder(localized) && !localized.equals(platformKey)) {
                String current = currentLanguageCode();
                if (current.startsWith("zh") && t.nameZh.isEmpty()) {
                    t.nameZh = localized;
                } else if (current.startsWith("en") && t.nameEn.isEmpty()) {
                    t.nameEn = localized;
                }
            }
        } catch (Throwable ignored) {
        }
        if (t.bucket != null) {
            String bucketKey = t.bucket.getUnlocalizedName() + ".name";
            if (t.nameZh.isEmpty()) {
                t.nameZh = resolve(lang.zh, bucketKey);
            }
            if (t.nameEn.isEmpty()) {
                t.nameEn = resolve(lang.en, bucketKey);
            }
            // 带参数的桶名只能从显示名拿到（如格雷科技的「%s 桶」），按当前语言补一侧
            String display = clean(displayName(t.bucket));
            if (!display.isEmpty() && !hasPlaceholder(display) && !display.equals(bucketKey)) {
                String current = currentLanguageCode();
                if (current.startsWith("zh") && t.nameZh.isEmpty()) {
                    t.nameZh = display;
                } else if (current.startsWith("en") && t.nameEn.isEmpty()) {
                    t.nameEn = display;
                }
            }
        }
        t.nameZh = toFluidName(t.nameZh, true);
        t.nameEn = toFluidName(t.nameEn, false);
        fillFallbackName(t);
    }

    /** 把沿用的桶名改写成流体名：去掉结尾的「桶 / Bucket」，换成「流体 / Fluid」。 */
    private static String toFluidName(String name, boolean zh) {
        if (name == null || name.isEmpty()) {
            return name == null ? "" : name;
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

    @SuppressWarnings("unchecked")
    private static void scanEntities(ExportRequest request, LanguagePair lang, Minecraft mc, List<Target> out) {
        try {
            Map<String, Class<? extends Entity>> mapping = EntityList.stringToClassMapping;
            for (Map.Entry<String, Class<? extends Entity>> entry : mapping.entrySet()) {
                String name = entry.getKey();
                if (name == null || name.isEmpty()) {
                    continue;
                }
                ResourceLocation id = entityId(name, entry.getValue());
                if (!request.namespaces.contains(id.getResourceDomain())) {
                    continue;
                }
                Class<?> raw = entry.getValue();
                if (!Entity.class.isAssignableFrom(raw)) {
                    continue;
                }
                Class<? extends Entity> entityClass = (Class<? extends Entity>) raw;
                Target t = Target.entity(id, entityClass);
                Entity entity = null;
                try {
                    // 直接走标准 World 构造器：EntityList.createEntityByName 遇到没有该构造器的
                    // 技术性实体时会向控制台打印 InstantiationException，这里提前判掉。
                    entity = entityClass.getConstructor(net.minecraft.world.World.class)
                            .newInstance(mc.theWorld);
                } catch (NoSuchMethodException e) {
                    ExporterLog.LOG.debug("实体没有 World 构造器，跳过实例化: {}", id);
                } catch (Throwable e) {
                    ExporterLog.LOG.debug("实体创建失败 {}: {}", id, e.toString());
                }
                if (entity != null) {
                    fillNames(t, lang, "entity." + name + ".name");
                    try {
                        if (entity instanceof EntityLivingBase) {
                            t.maxHealth = ((EntityLivingBase) entity).getMaxHealth();
                        }
                        t.fireImmune = entity.isImmuneToFire();
                        t.tameable = entity instanceof EntityTameable;
                        try {
                            Object renderer = net.minecraft.client.Minecraft.getMinecraft()
                                    .getRenderManager().getEntityRenderObject(entity);
                            if (renderer != null) {
                                t.renderer = renderer.getClass().getName();
                            }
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
        } catch (Throwable e) {
            ExporterLog.LOG.warn("扫描实体注册表失败: {}", e.toString());
        }
    }

    /**
     * 1.7.10 的实体注册名没有命名空间：原版是 "Zombie" 这类大写简单名，
     * 模组常用 "modid.EntityName"。原版实体归入 minecraft，其余尽力还原模组 id。
     */
    public static ResourceLocation entityId(String name, Class<?> entityClass) {
        if (name.indexOf(':') > 0) {
            return new ResourceLocation(name);
        }
        if (entityClass != null && entityClass.getName().startsWith("net.minecraft.")) {
            // EntityList 的键首字母大写（"FallingSand"），映射表用小驼峰，两种都查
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

    private static void fillNames(Target t, LanguagePair lang, String key) {
        t.nameZh = resolve(lang.zh, key);
        t.nameEn = resolve(lang.en, key);
    }

    /**
     * 物品名常带参数（格雷科技的「%s 桶」这类），语言表里只有模板，直接查表会导出可见的 %s。
     * 当前语言直接取显示名；另一种语言临时替换 StringTranslate 的语言表后整批取显示名，
     * 参数由物品自身的 getItemStackDisplayName 展开，取完立即还原。替换失败时两种语言
     * 都退回语言表，含未解析占位符的那一种再用另一种语言的名字兜底。
     */
    private static void fillItemNames(List<Target> targets, LanguagePair lang) {
        String current = currentLanguageCode();
        boolean zhCurrent = current.startsWith("zh");
        boolean enCurrent = current.startsWith("en");
        // 当前语言直接用客户端已加载的显示名
        if (zhCurrent || enCurrent) {
            for (Target t : targets) {
                if (t.stack == null) {
                    continue;
                }
                String name = clean(displayName(t.stack));
                if (zhCurrent) {
                    t.nameZh = name;
                } else {
                    t.nameEn = name;
                }
            }
        }
        // 另一种语言切一次语言表后整批取显示名，避免逐条物品复制整张语言表
        if (!zhCurrent) {
            fillDisplayNames(targets, lang.zh, true);
        }
        if (!enCurrent) {
            fillDisplayNames(targets, lang.en, false);
        }
        for (Target t : targets) {
            if (t.stack == null) {
                continue;
            }
            String key = t.stack.getUnlocalizedName() + ".name";
            t.nameZh = finishName(t.nameZh, lang.zh, key);
            t.nameEn = finishName(t.nameEn, lang.en, key);
            // 某一种语言仍无法还原参数时，回退到另一种语言已展开的名字
            if (t.nameZh.isEmpty()) {
                t.nameZh = t.nameEn;
            }
            if (t.nameEn.isEmpty()) {
                t.nameEn = t.nameZh;
            }
        }
    }

    /** 临时换掉 StringTranslate 的语言表，整批取指定语言的显示名，取完还原。 */
    private static void fillDisplayNames(List<Target> targets, Map<String, String> language,
                                         boolean toZh) {
        Map<String, String> original = swapLanguage(language);
        if (original == null) {
            return;
        }
        try {
            for (Target t : targets) {
                if (t.stack == null) {
                    continue;
                }
                String name = clean(displayName(t.stack));
                if (toZh) {
                    t.nameZh = name;
                } else {
                    t.nameEn = name;
                }
            }
        } finally {
            restoreLanguage(original);
        }
    }

    private static String finishName(String display, Map<String, String> language, String key) {
        String value = clean(display);
        if (value.isEmpty() || hasPlaceholder(value) || value.equals(key)) {
            value = resolve(language, key);
        }
        // 参数无法还原时宁可不写，也不导出可见的占位符
        return hasPlaceholder(value) ? "" : value;
    }

    /** String.format 的占位符：%s、%d、%1$s 这类，剩下说明参数没有解析出来。 */
    private static boolean hasPlaceholder(String value) {
        return value != null && PLACEHOLDER.matcher(value).find();
    }

    /** 取显示名；物品自身的名称解析被优化或缺少翻译时返回其原始键，由调用方识别。 */
    private static String displayName(ItemStack stack) {
        try {
            return stack.getDisplayName();
        } catch (Throwable e) {
            return "";
        }
    }

    /**
     * 语言表是 StringTranslate 私有的 final Map，直接换引用即可原地切换；
     * 正式环境的类经过 SRG 重命名，两套字段名都试一遍。
     */
    private static Map<String, String> swapLanguage(Map<String, String> language) {
        if (language == null || languageReflectionFailed) {
            return null;
        }
        try {
            if (translateInstanceField == null) {
                translateInstanceField = findField(StringTranslate.class,
                        "instance", "field_74817_a");
                translateListField = findField(StringTranslate.class,
                        "languageList", "field_74816_c");
            }
            Object instance = translateInstanceField.get(null);
            @SuppressWarnings("unchecked")
            Map<String, String> original = (Map<String, String>) translateListField.get(instance);
            translateListField.set(instance, language);
            return original;
        } catch (Throwable e) {
            languageReflectionFailed = true;
            ExporterLog.LOG.warn("切换语言表失败，物品名按当前语言回退: {}", e.toString());
            return null;
        }
    }

    private static void restoreLanguage(Map<String, String> original) {
        try {
            Object instance = translateInstanceField.get(null);
            translateListField.set(instance, original);
        } catch (Throwable e) {
            ExporterLog.LOG.warn("还原语言表失败: {}", e.toString());
        }
    }

    private static Field findField(Class<?> type, String... names) throws NoSuchFieldException {
        for (String name : names) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(type.getName() + ": " + java.util.Arrays.toString(names));
    }

    private static String currentLanguageCode() {
        try {
            String code = Minecraft.getMinecraft().getLanguageManager().getCurrentLanguage()
                    .getLanguageCode();
            return code == null ? "" : code.toLowerCase(java.util.Locale.ROOT);
        } catch (Throwable e) {
            return "";
        }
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

    /** 名称里常带 §r 这类格式码，写进 JSON 会变成乱码字符。 */
    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("§.", "").trim();
    }

    private static LanguagePair loadLanguages() {
        LanguagePair pair = new LanguagePair();
        pair.zh = loadLanguage("zh_CN");
        pair.en = loadLanguage("en_US");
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
     * 1.7.10 的语言文件是 assets/&lt;domain&gt;/lang/&lt;code&gt;.lang（代码大写）。
     * 先按资源域从资源管理器读，再从模组源文件直读一遍：某些情况下资源管理器会把自己的
     * 资源域判为不存在（模型/贴图正常，但 lang 读不到），直读模组 jar 可以绕开这个差异。
     * 不依赖 StatCollector，因为客户端当前只有一种语言。
     */
    private static Map<String, String> loadLanguage(String code) {
        Map<String, String> out = new HashMap<>();
        Minecraft mc = Minecraft.getMinecraft();
        try {
            IResourceManager rm = mc.getResourceManager();
            if (rm instanceof IReloadableResourceManager) {
                Set<String> domains = ((IReloadableResourceManager) rm).getResourceDomains();
                for (String domain : domains) {
                    try {
                        IResource resource = rm.getResource(
                                new ResourceLocation(domain, "lang/" + code + ".lang"));
                        if (resource != null) {
                            try (InputStream in = resource.getInputStream()) {
                                readLanguage(in, out);
                            }
                        }
                    } catch (Throwable ignored) {
                        // 该命名空间没有这个语言文件，不影响其它命名空间
                    }
                }
            }
        } catch (Throwable e) {
            ExporterLog.LOG.debug("资源管理器语言读取失败: {}", e.toString());
        }
        try {
            for (ModContainer container : Loader.instance().getModList()) {
                try {
                    readModLanguage(container.getSource(), code, out);
                } catch (Throwable e) {
                    ExporterLog.LOG.debug("读取模组语言失败 {}: {}", container.getModId(), e.toString());
                }
            }
        } catch (Throwable ignored) {
        }
        readVanillaLanguage(code, out);
        ExporterLog.LOG.info("语言 {}：{} 条", code, out.size());
        return out;
    }

    /** 原版语言在客户端 jar 里，Minecraft 类所在的代码源即是该 jar。 */
    private static void readVanillaLanguage(String code, Map<String, String> out) {
        try {
            File source = new File(Minecraft.class.getProtectionDomain().getCodeSource()
                    .getLocation().toURI());
            scanSource(source, code, out);
        } catch (Throwable e) {
            ExporterLog.LOG.debug("读取原版语言失败: {}", e.toString());
        }
    }

    private static void readModLanguage(File source, String code, Map<String, String> out)
            throws Exception {
        scanSource(source, code, out);
    }

    private static void scanSource(File source, String code, Map<String, String> out) throws Exception {
        if (source == null || !source.exists()) {
            return;
        }
        String suffix = "/lang/" + code + ".lang";
        if (source.isDirectory()) {
            File assets = new File(source, "assets");
            File[] domains = assets.listFiles();
            if (domains == null) {
                return;
            }
            for (File domain : domains) {
                File lang = new File(domain, "lang/" + code + ".lang");
                if (lang.isFile()) {
                    try (InputStream in = new FileInputStream(lang)) {
                        readLanguage(in, out);
                    }
                }
            }
            return;
        }
        ZipFile zip = new ZipFile(source);
        try {
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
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
        copy.sort(Comparator.comparingInt(ItemStack::getItemDamage));
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static void ensureCreativeCache() {
        Minecraft mc = Minecraft.getMinecraft();
        net.minecraft.world.World world = mc == null ? null : mc.theWorld;
        if (creativeTabs != null && creativeWorld != null && creativeWorld.get() == world) {
            return;
        }
        creativeWorld = new java.lang.ref.WeakReference<>(world);
        creativeTabs = new HashMap<>();
        creativeVariants = new HashMap<>();
        searchVariants = new HashMap<>();
        for (CreativeTabs tab : CreativeTabs.creativeTabArray) {
            if (tab == null) {
                continue;
            }
            // 搜索页包含所有物品，会把真实分类覆盖掉；物品栏页会直接抛异常
            String label = tab.getTabLabel();
            if ("search".equals(label) || "inventory".equals(label)) {
                continue;
            }
            String name;
            try {
                // 1.7.10 的 getTabLabel() 只有 "modid.xxx"，真正的翻译键是 itemGroup.<label>
                String key = "itemGroup." + label;
                name = scanLang == null ? "" : resolve(scanLang.zh, key);
                if (name.isEmpty()) {
                    name = resolve(scanLang.en, key);
                }
                if (name.isEmpty()) {
                    name = "未知";
                }
            } catch (Throwable e) {
                name = "未知";
            }
            List<ItemStack> items = new ArrayList<>();
            try {
                tab.displayAllReleventItems(items);
            } catch (Throwable e) {
                ExporterLog.LOG.warn("读取标签页 {} 失败: {}", name, e.toString());
                continue;
            }
            for (ItemStack stack : items) {
                if (stack == null || stack.getItem() == null) {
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
        collectSearchVariants();
    }

    /**
     * 收集搜索页展示的带 NBT 物品栈。1.8.9 的搜索页由 {@code GuiContainerCreative} 自行组装，
     * 不会通过 {@code tabAllSearch.displayAllReleventItems} 返回全部物品，因此这里复刻它的做法：
     * 遍历物品注册表对所有有创造栏的物品调用 {@code getSubItems(item, null, list)}，
     * 再补上全部附魔书（updateFilteredItems）。只保留带 NBT 的栈作为补充候选，失败只告警。
     */
    @SuppressWarnings("unchecked")
    private static void collectSearchVariants() {
        List<ItemStack> items = new ArrayList<>();
        try {
            Iterator iterator = Item.itemRegistry.iterator();
            while (iterator.hasNext()) {
                Object value = iterator.next();
                if (!(value instanceof Item)) {
                    continue;
                }
                Item item = (Item) value;
                if (item.getCreativeTab() == null) {
                    continue;
                }
                try {
                    item.getSubItems(item, (CreativeTabs) null, items);
                } catch (Throwable e) {
                    ExporterLog.LOG.warn("读取搜索页物品失败 {}: {}", item, e.toString());
                }
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("读取搜索页物品失败: {}", e.toString());
        }
        try {
            for (Enchantment enchantment : Enchantment.enchantmentsBookList) {
                if (enchantment != null && enchantment.type != null) {
                    Items.enchanted_book.getAll(enchantment, items);
                }
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("读取搜索页附魔书失败: {}", e.toString());
        }
        for (ItemStack stack : items) {
            if (stack == null || stack.getItem() == null) {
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

    /** 1.7.10 用矿物词典代替标签，把条目所属的全部矿物词典名拼成列表。 */
    private static String oreDictNames(Item item) {
        if (oreDict == null) {
            oreDict = new HashMap<>();
            try {
                for (String name : OreDictionary.getOreNames()) {
                    if (name == null) {
                        continue;
                    }
                    for (ItemStack stack : OreDictionary.getOres(name)) {
                        if (stack == null || stack.getItem() == null) {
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

    /** 物品本体 + 该物品在创造物品栏里实际出现的元数据/NBT 变体 + 搜索页补充候选。 */
    private static List<Variant> itemVariants(Item item) {
        List<Variant> out = new ArrayList<>();
        out.add(new Variant(new ItemStack(item), "", false));
        List<ItemStack> creative = creativeVariants == null ? null : creativeVariants.get(item);
        List<ItemStack> search = searchVariants == null ? null : searchVariants.get(item);
        if ((creative == null || creative.isEmpty()) && (search == null || search.isEmpty())) {
            return out;
        }
        Map<Integer, Set<NBTTagCompound>> seen = new HashMap<>();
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
                if (creativeStack == null || creativeStack.getItem() == null) {
                    continue;
                }
                if (out.size() >= MAX_VARIANTS) {
                    full = true;
                    break;
                }
                // 可损坏物品的损伤值是耐久，不是变体身份；其余物品的损伤值就是老版本的元数据。
                int meta = creativeStack.getMaxDamage() > 0 ? 0 : creativeStack.getItemDamage();
                NBTTagCompound tag = creativeStack.getTagCompound();
                if (tag != null && tag.hasNoTags()) tag = null;
                if (meta == 0 && tag == null) continue;
                // 保留展示名、附魔、模组自定义字段，按 NBT 内容判等，忽略堆叠数量。
                if (!seen.computeIfAbsent(meta, ignored -> new HashSet<>()).add(tag)) continue;
                ItemStack stack = new ItemStack(item, 1, meta);
                if (tag != null) stack.setTagCompound((NBTTagCompound) tag.copy());
                String label = uniqueLabel(labelOf(tag, meta, out.size()), labels);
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
