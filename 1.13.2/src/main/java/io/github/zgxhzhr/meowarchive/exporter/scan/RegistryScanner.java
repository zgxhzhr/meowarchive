package io.github.zgxhzhr.meowarchive.exporter.scan;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemIdentity;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.render.FluidIconRenderer;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.I18n;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.passive.EntityTameable;
import net.minecraft.fluid.EmptyFluid;
import net.minecraft.fluid.Fluid;
import net.minecraft.fluid.IFluidState;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemGroup;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraft.resources.IResource;
import net.minecraft.resources.IResourceManager;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.registry.IRegistry;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraftforge.fluids.IFluidBlock;
import net.minecraftforge.registries.ForgeRegistries;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.nbt.NBTTagCompound;
import java.util.HashSet;
public final class RegistryScanner {
    private static final int MAX_VARIANTS = 256;
    private static Map<Item, String> creativeTabs;
    private static Map<Item, List<ItemStack>> creativeVariants;
    /** 创造栏搜索页展示的带 NBT 物品栈，仅作为待比对的补充候选。 */
    private static Map<Item, List<ItemStack>> searchVariants;
    private static java.lang.ref.WeakReference<net.minecraft.world.World> creativeWorld;
    /** 创造栏名的解析依赖扫描时构建的语言表，避免依赖客户端 I18n（部分环境读不到模组语言）。 */
    private static LanguagePair scanLang;
    private static LanguagePair cachedLanguages;
    private static long cachedLanguagesAt;

    private RegistryScanner() {
    }

    public static List<Target> scan(ExportRequest request) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        LanguagePair lang = loadLanguagesCached();
        scanLang = lang;
        List<Target> out = new ArrayList<>();
        if (request.kinds.contains(Target.Kind.ITEM)) {
            for (Item item : ForgeRegistries.ITEMS) {
                ResourceLocation id = item.getRegistryName();
                if (item == Items.AIR || id == null || !request.namespaces.contains(id.getNamespace())) {
                    continue;
                }
                // 1.13 的变体（药水、附魔书等）靠 NBT 区分，按创造栏逐条展开；
                // 每条再扩展物品类里以静态字段声明的 NBT 预设变体
                creativeTab(item);
                List<Variant> variants = itemVariants(item);
                if (variants.size() > 1) {
                    ExporterLog.LOG.info("创造栏变体 {}: {} 个", id, variants.size());
                }
                for (Variant variant : variants) {
                        ItemStack variantStack = variant.stack();
                        ResourceLocation variantId = variant.label().isEmpty() ? id
                                : new ResourceLocation(id.getNamespace(),
                                        id.getPath() + "_" + variant.label());
                        Target t = Target.item(variantId, variantStack);
                        t.searchVariant = variant.searchOnly();
                        fillNames(t, lang, variantStack.getTranslationKey(), variantStack::getDisplayName);
                        if (t.nameZh.isEmpty() && t.nameEn.isEmpty()) {
                            // 中英文翻译都缺失时退化为本地化 key（item.namespace.path），避免 JSON 里名称为空
                            String locKey = localizationKey(variantId, variantStack);
                            t.nameZh = locKey;
                            t.nameEn = locKey;
                        }
                        if (!variant.label().isEmpty()) {
                            t.nameZh = (t.nameZh + " (" + variant.label() + ")").trim();
                            t.nameEn = (t.nameEn + " (" + variant.label() + ")").trim();
                        }
                        t.creativeTab = creativeTab(item);
                        out.add(t);
                }
            }
        }
        if (request.kinds.contains(Target.Kind.EFFECT)) {
            for (Potion effect : ForgeRegistries.POTIONS) {
                ResourceLocation id = effect.getRegistryName();
                if (id == null || !request.namespaces.contains(id.getNamespace())) {
                    continue;
                }
                Target t = Target.effect(id, effect);
                fillNames(t, lang, effect.getName(), effect::getDisplayName);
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
            for (EntityType<?> type : ForgeRegistries.ENTITIES) {
                ResourceLocation id = type.getRegistryName();
                if (id == null || !request.namespaces.contains(id.getNamespace())) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Class<? extends Entity> entityClass = (Class<? extends Entity>) type.getEntityClass();
                Target t = Target.entity(id, entityClass);
                Entity entity = null;
                try {
                    entity = type.create(mc.world);
                } catch (Throwable e) {
                    ExporterLog.LOG.debug("实体创建失败 {}: {}", id, e.toString());
                }
                if (entity != null) {
                    fillNames(t, lang, type.getTranslationKey(), type::func_212546_e);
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
            scanFluids(request, lang, out);
        }
        return out;
    }

    /**
     * 1.13.2 没有 ForgeRegistries.FLUIDS，实际登记在 {@link IRegistry#field_212619_h}；
     * 同时补扫实现了旧版 {@link IFluidBlock} 的方块，模组常在方块上声明贴图与颜色。
     */
    private static void scanFluids(ExportRequest request, LanguagePair lang, List<Target> out) {
        Set<String> seen = new LinkedHashSet<>();
        IRegistry<Fluid> registry = IRegistry.field_212619_h;
        for (Object element : (Iterable<?>) registry) {
            Fluid fluid = (Fluid) element;
            ResourceLocation id = registry.getKey(fluid);
            if (id == null || fluid instanceof EmptyFluid || !request.namespaces.contains(id.getNamespace())) {
                continue;
            }
            // 流体注册表里 source 与 flowing 各一条，只导出 source
            if (!fluid.isSource(fluid.getDefaultState())) {
                continue;
            }
            addFluid(out, seen, id, fluid, null, lang);
        }
        for (Block block : ForgeRegistries.BLOCKS) {
            if (!(block instanceof IFluidBlock)) {
                continue;
            }
            ResourceLocation blockId = block.getRegistryName();
            if (blockId == null || !request.namespaces.contains(blockId.getNamespace())) {
                continue;
            }
            net.minecraftforge.fluids.Fluid legacy = ((IFluidBlock) block).getFluid();
            if (legacy == null) {
                continue;
            }
            ResourceLocation id = fluidId(blockId, legacy);
            if (id == null || seen.contains(id.toString())) {
                continue;
            }
            IFluidState state = block.getFluidState(block.getDefaultState());
            Fluid fluid = state == null ? null : state.getFluid();
            if (fluid == null) {
                fluid = IRegistry.field_212619_h.get(new ResourceLocation("minecraft", "empty"));
            }
            if (fluid == null) {
                continue;
            }
            addFluid(out, seen, id, fluid, legacy, lang);
        }
    }

    private static void addFluid(List<Target> out, Set<String> seen, ResourceLocation id,
                                 Fluid fluid, net.minecraftforge.fluids.Fluid legacy, LanguagePair lang) {
        Target t = Target.fluid(id, fluid);
        Item bucket = fluid.getFilledBucket();
        if (bucket != null && bucket != Items.AIR) {
            t.bucket = new ItemStack(bucket);
        }
        if (legacy != null) {
            ResourceLocation still = legacy.getStill();
            ResourceLocation flowing = legacy.getFlowing();
            if (usable(still)) {
                t.stillTexture = still;
            }
            if (usable(flowing)) {
                t.flowingTexture = flowing;
            }
            t.fluidColor = legacy.getColor();
        }
        if (isVanilla(id, "water")) {
            if (t.stillTexture == null) {
                t.stillTexture = new ResourceLocation("minecraft", "block/water_still");
            }
            if (t.flowingTexture == null) {
                t.flowingTexture = new ResourceLocation("minecraft", "block/water_flow");
            }
            if (t.fluidColor < 0 || (t.fluidColor & 0xFFFFFF) == 0xFFFFFF) {
                // 原版水靠群系着色，无状态接口常返回白色或未知，用默认水色
                t.fluidColor = 0xFF3F76E4;
            }
        } else if (isVanilla(id, "lava")) {
            if (t.stillTexture == null) {
                t.stillTexture = new ResourceLocation("minecraft", "block/lava_still");
            }
            if (t.flowingTexture == null) {
                t.flowingTexture = new ResourceLocation("minecraft", "block/lava_flow");
            }
            if ((t.fluidColor & 0xFFFFFF) == 0xFFFFFF) {
                // 岩浆贴图自带颜色，未知着色时不做乘法
                t.fluidColor = -1;
            }
        }
        if (t.stillTexture == null) {
            t.stillTexture = guessStillTexture(id);
        }
        if (t.flowingTexture == null) {
            t.flowingTexture = guessFlowingTexture(id, t.stillTexture);
        }
        fillFluidNames(t, lang, id, legacy);
        seen.add(id.toString());
        out.add(t);
    }

    private static boolean usable(ResourceLocation texture) {
        return texture != null && texture.getPath() != null && !texture.getPath().isEmpty();
    }

    /** 旧版流体名可能自带命名空间；否则沿用流体方块的注册名。 */
    private static ResourceLocation fluidId(ResourceLocation blockId,
                                            net.minecraftforge.fluids.Fluid legacy) {
        String name = legacy.getName();
        if (name != null && name.indexOf(':') > 0) {
            try {
                return new ResourceLocation(name);
            } catch (Throwable ignored) {
                // 名字不合法时退回方块注册名
            }
        }
        return blockId;
    }

    private static boolean isVanilla(ResourceLocation id, String path) {
        return "minecraft".equals(id.getNamespace()) && path.equals(id.getPath());
    }

    /** 流体没有统一的 descriptionId：依次试 fluid / block / 桶物品，最后用注册名转写。 */
    private static void fillFluidNames(Target t, LanguagePair lang, ResourceLocation id,
                                       net.minecraftforge.fluids.Fluid legacy) {
        if (t.bucket != null && !t.bucket.isEmpty()) {
            // 桶名已经带材质等参数（如格雷科技的 %s 桶），比原始键更可靠
            fillNames(t, lang, t.bucket.getTranslationKey(), t.bucket::getDisplayName);
        }
        String fromLegacy = legacy == null ? null : legacy.getUnlocalizedName();
        String[] candidates = {
                fromLegacy,
                "fluid." + id.getNamespace() + "." + id.getPath(),
                "block." + id.getNamespace() + "." + id.getPath(),
                "item." + id.getNamespace() + "." + id.getPath() + "_bucket",
                "item." + id.getNamespace() + "." + id.getPath(),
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
    private static ResourceLocation guessStillTexture(ResourceLocation id) {
        for (String dir : new String[]{"block", "fluid"}) {
            ResourceLocation candidate = new ResourceLocation(
                    id.getNamespace(), "textures/" + dir + "/" + id.getPath() + "_still.png");
            if (exists(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /** 有静止贴图时按 _still → _flow 的命名习惯猜流动贴图。 */
    private static ResourceLocation guessFlowingTexture(ResourceLocation id, ResourceLocation still) {
        if (still != null) {
            String path = still.getPath();
            if (path.endsWith("_still.png")) {
                ResourceLocation candidate = new ResourceLocation(
                        still.getNamespace(), path.substring(0, path.length() - "_still.png".length()) + "_flow.png");
                if (exists(candidate)) {
                    return candidate;
                }
            }
        }
        for (String dir : new String[]{"block", "fluid"}) {
            ResourceLocation candidate = new ResourceLocation(
                    id.getNamespace(), "textures/" + dir + "/" + id.getPath() + "_flow.png");
            if (exists(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean exists(ResourceLocation location) {
        return FluidIconRenderer.resource(Minecraft.getInstance().getResourceManager(), location) != null;
    }

    /**
     * 物品的本地化 key：1.13 的缺省形态是 {@code item.<namespace>.<path>}，
     * 模组重写过 translation key 时沿用那个值；两者都取不到时按注册名拼。
     */
    private static String localizationKey(ResourceLocation id, ItemStack stack) {
        try {
            String key = stack.getTranslationKey();
            if (key != null && !key.isEmpty()) {
                return key;
            }
        } catch (Throwable ignored) {
            // 个别模组的实现会抛异常，退回注册名转写
        }
        return "item." + id.getNamespace() + "." + id.getPath();
    }

    private static void fillNames(Target t, LanguagePair lang, String key,
                                  Supplier<ITextComponent> display) {
        t.nameZh = resolveName(lang.zh, lang.en, key, display);
        t.nameEn = resolveName(lang.en, lang.zh, key, display);
    }

    /**
     * 用显示名组件取值，按目标语言重新解析翻译参数。
     *
     * <p>模组常用带参数的翻译（「%s 桶」这类），直接读语言表只能拿到带占位符的模板；
     * 组件里带着实参，可以按各自语言格式化。当前语言仍解析不出来时用另一语言的显示名兜底，
     * 保证不会把可见的 {@code %s} 写进 JSON。
     */
    private static String resolveName(Map<String, String> language, Map<String, String> other,
                                      String key, Supplier<ITextComponent> display) {
        if (language == null) {
            return "";
        }
        String value = renderDisplay(display, language);
        if (!unresolved(value, key)) {
            return value;
        }
        value = resolve(language, key);
        if (!unresolved(value, key)) {
            return value;
        }
        String alternate = renderDisplay(display, other);
        if (unresolved(alternate, key)) {
            alternate = resolve(other, key);
        }
        return unresolved(alternate, key) ? "" : alternate;
    }

    private static String renderDisplay(Supplier<ITextComponent> display, Map<String, String> language) {
        if (display == null || language == null) {
            return "";
        }
        try {
            return clean(renderComponent(display.get(), language));
        } catch (Throwable e) {
            return "";
        }
    }

    /** 递归展开组件：翻译组件按目标语言取模板并用实参格式化，其余组件保持原文。 */
    private static String renderComponent(ITextComponent component, Map<String, String> language) {
        if (component == null) {
            return "";
        }
        String self;
        if (component instanceof TextComponentTranslation) {
            TextComponentTranslation translation = (TextComponentTranslation) component;
            self = format(language, translation.getKey(), translation.getFormatArgs());
        } else {
            self = component.getUnformattedComponentText();
        }
        StringBuilder out = new StringBuilder(self == null ? "" : self);
        for (ITextComponent sibling : component.getSiblings()) {
            out.append(renderComponent(sibling, language));
        }
        return out.toString();
    }

    private static String format(Map<String, String> language, String key, Object[] args) {
        if (language == null || key == null) {
            return "";
        }
        String template = language.get(key);
        if (template == null) {
            template = language.get(key + ".name");
        }
        if (template == null) {
            return "";
        }
        if (args == null) {
            args = new Object[0];
        }
        Object[] resolved = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            resolved[i] = args[i] instanceof ITextComponent
                    ? renderComponent((ITextComponent) args[i], language) : args[i];
        }
        try {
            return String.format(template, resolved);
        } catch (RuntimeException e) {
            // 模板需要的参数比组件提供的多，交给上层按无效处理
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

    /** 模组名里常带 §r 这类格式码，写进 JSON 会变成乱码字符。 */
    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("§.", "").trim();
    }

    /** 翻译缺失时会原样返回键名；仍带 % 说明参数没解析出来，同样视为无效。 */
    private static boolean unresolved(String value, String key) {
        return value == null || value.isEmpty() || value.equals(key)
                || value.indexOf('%') >= 0
                || value.startsWith("item.") || value.startsWith("block.")
                || value.startsWith("entity.") || value.startsWith("effect.")
                || value.startsWith("Format error");
    }

    /** 数据包物品没有可查的翻译键：把同一个显示名分别按 zh_cn / en_us 渲染一次。 */
    public static String[] localizedDisplayName(Supplier<ITextComponent> name) {
        LanguagePair lang = loadLanguages();
        String zh = renderDisplay(name, lang.zh);
        String en = renderDisplay(name, lang.en);
        if (zh.isEmpty() || en.isEmpty()) {
            String raw = "";
            try {
                ITextComponent component = name.get();
                raw = component == null ? "" : clean(component.getString());
            } catch (Throwable ignored) {
                // 个别模组的实现会抛异常，退回空串
            }
            if (zh.isEmpty()) {
                zh = raw;
            }
            if (en.isEmpty()) {
                en = raw;
            }
        }
        return new String[]{zh, en};
    }
    /** 语言文件 60 秒内复用：目标选择器反复打开时不用每次都扫一遍所有模组的 lang。 */
    private static LanguagePair loadLanguagesCached() {
        long now = System.currentTimeMillis();
        if (cachedLanguages != null && now - cachedLanguagesAt < 60_000L) {
            return cachedLanguages;
        }
        LanguagePair pair = loadLanguages();
        cachedLanguages = pair;
        cachedLanguagesAt = now;
        return pair;
    }

    private static LanguagePair loadLanguages() {
        LanguagePair pair = new LanguagePair();
        pair.zh = loadLanguage("zh_cn");
        pair.en = loadLanguage("en_us");
        return pair;
    }

    /**
     * 1.13 的语言文件是 JSON，直接按资源域从资源管理器读取。
     * 不依赖 I18n，因为客户端当前只有一种语言。
     */
    private static Map<String, String> loadLanguage(String code) {
        Map<String, String> out = new HashMap<>();
        Minecraft mc = Minecraft.getInstance();
        IResourceManager rm = mc.getResourceManager();
        for (String domain : rm.getResourceNamespaces()) {
            try (IResource resource =
                         rm.getResource(new ResourceLocation(domain, "lang/" + code + ".json"))) {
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
        ExporterLog.LOG.info("语言 {}：{} 条", code, out.size());
        return out;
    }

    private static void readLanguage(InputStream in, Map<String, String> out) throws Exception {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            JsonElement root = new JsonParser().parse(reader);
            if (!root.isJsonObject()) {
                return;
            }
            JsonObject json = root.getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
                if (entry.getValue().isJsonPrimitive()) {
                    out.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
        }
    }

    private static String creativeTab(Item item) {
        ensureCreativeCache();
        String tab = creativeTabs.get(item);
        return tab == null ? "未知" : tab;
    }

    /** 该物品在创造栏里出现的全部变体；不在创造栏中的物品退回默认栈。 */
    private static List<ItemStack> variants(Item item) {
        ensureCreativeCache();
        List<ItemStack> variants = creativeVariants.get(item);
        if (variants == null || variants.isEmpty()) {
            return Collections.singletonList(new ItemStack(item));
        }
        List<ItemStack> copy = new ArrayList<>(variants);
        copy.sort(Comparator.comparingInt(ItemStack::getDamage)
                .thenComparing(RegistryScanner::variantKey));
        return copy;
    }

    private static void ensureCreativeCache() {
        Minecraft client = Minecraft.getInstance();
        net.minecraft.world.World world = client == null ? null : client.world;
        if (creativeTabs != null && creativeWorld != null && creativeWorld.get() == world) {
            return;
        }
        creativeWorld = new java.lang.ref.WeakReference<>(world);
        creativeTabs = new HashMap<>();
        creativeVariants = new HashMap<>();
        searchVariants = new HashMap<>();
        for (ItemGroup tab : ItemGroup.GROUPS) {
            // 搜索页包含所有物品，会把真实分类覆盖掉；hotbar 页在客户端直接抛异常
            if (tab == null || tab == ItemGroup.SEARCH || tab == ItemGroup.HOTBAR) {
                continue;
            }
            String key = tab.getTranslationKey();
            String name = scanLang == null ? "" : resolve(scanLang.zh, key);
            if (name == null || name.isEmpty()) {
                try {
                    name = I18n.format(key);
                } catch (Throwable ignored) {
                    name = "";
                }
            }
            if (name == null || name.isEmpty() || name.equals(key)) {
                name = "未知";
            }
            NonNullList<ItemStack> items = NonNullList.create();
            try {
                tab.fill(items);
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
                boolean seen = false;
                for (ItemStack existing : variants) {
                    if (variantKey(existing).equals(variantKey(stack))) {
                        seen = true;
                        break;
                    }
                }
                if (!seen) {
                    variants.add(stack.copy());
                }
            }
        }
        // 搜索页单独收集，不写入真实分类；只收集带 NBT 的条目作为补充候选
        collectSearchVariants(ItemGroup.SEARCH);
    }

    /** 收集搜索页展示的带 NBT 物品栈；不覆盖真实分类，填充失败只告警。 */
    private static void collectSearchVariants(ItemGroup tab) {
        NonNullList<ItemStack> items = NonNullList.create();
        try {
            tab.fill(items);
        } catch (Throwable e) {
            ExporterLog.LOG.warn("读取搜索页物品失败: {}", e.toString());
        }
        for (ItemStack stack : items) {
            if (stack == null || stack.isEmpty() || !stack.hasTag()) {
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

    /** 变体区分键：1.13 没有元数据，用损伤值 + NBT 字符串。 */
    private static String variantKey(ItemStack stack) {
        return stack.getDamage() + "|" + (stack.getTag() == null ? "" : stack.getTag().toString());
    }

    /** 物品本体 + 该物品在创造物品栏里实际出现的 NBT 变体 + 搜索页补充候选。 */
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
                stack.setCount(1);
                if (!seen.add(new ItemIdentity(stack))) {
                    continue;
                }
                String label = uniqueLabel(labelOf(stack.getTag(), out.size()), labels);
                out.add(new Variant(stack, label, searchOnly));
            }
        }
        return out;
    }

    private static String labelOf(NBTTagCompound tag, int ordinal) {
        if (tag == null) {
            return "v" + ordinal;
        }
        if (tag.hasKey("Potion")) {
            return pathOf(tag.getString("Potion"));
        }
        if (tag.hasKey("CustomModelData")) {
            return "cmd" + tag.getInt("CustomModelData");
        }
        if (tag.hasKey("BlockEntityTag")) {
            NBTTagCompound blockEntity = tag.getCompound("BlockEntityTag");
            if (blockEntity.hasKey("id")) {
                return pathOf(blockEntity.getString("id"));
            }
        }
        if (tag.hasKey("EntityTag")) {
            NBTTagCompound entity = tag.getCompound("EntityTag");
            if (entity.hasKey("id")) {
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

    /** 结构统计按翻译键取中英文名；缺失的语种返回空串。 */
    public static String[] localizedKey(String key) {
        LanguagePair lang = loadLanguagesCached();
        return new String[]{resolve(lang.zh, key), resolve(lang.en, key)};
    }
}
