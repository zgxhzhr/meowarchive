package io.github.zgxhzhr.meowarchive.exporter.scan;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemIdentity;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.ClientLanguage;
import java.io.InputStreamReader;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.network.chat.Style;
import net.minecraft.core.Registry;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import net.minecraft.nbt.CompoundTag;
import java.util.HashSet;
import java.util.Set;
public final class RegistryScanner {
    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();
    private static final int MAX_VARIANTS = 256;
    private static java.lang.ref.WeakReference<net.minecraft.client.multiplayer.ClientLevel> creativeLevel;
    private static Map<Item, String> creativeTabs;
    private static Map<Item, List<ItemStack>> creativeVariants;
    private static Map<Item, List<ItemStack>> searchVariants;

    private RegistryScanner() {
    }

    public static List<Target> scan(ExportRequest request) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        LanguagePair lang = loadLanguages();
        List<Target> out = new ArrayList<>();
        if (request.kinds.contains(Target.Kind.ITEM)) {
            if (mc.level == null) {
                ExporterLog.LOG.info("[变体] 当前没有世界，无法读取模组注册表，跳过 NBT 变体");
            }
            for (Item item : Registry.ITEM) {
                ResourceLocation id = Registry.ITEM.getKey(item);
                if (item == Items.AIR || !request.namespaces.contains(id.getNamespace())) {
                    continue;
                }
                List<Variant> variants = itemVariants(item, mc);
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
                    fillNames(t, lang, item.getDescriptionId(), variantStack::getHoverName);
                    if (t.nameZh.isBlank() && t.nameEn.isBlank()) {
                        // 中英文翻译都缺失时退化为本地化 key（item.foo.bar），避免 JSON 里名称为空
                        String locKey = item.getDescriptionId();
                        t.nameZh = locKey;
                        t.nameEn = locKey;
                    }
                    t.creativeTab = creativeTab(item, mc);
                    t.tags = variantStack.getTags()
                            .map(TagKey::location)
                            .map(ResourceLocation::toString)
                            .collect(Collectors.joining(",", "[", "]"));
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
                fillNames(t, lang, effect.getDescriptionId(), effect::getDisplayName);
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
                fillNames(t, lang, type.getDescriptionId(), type::getDescription);
                t.entityCategory = type.getCategory().name();
                if (t.nameZh.isBlank() && t.nameEn.isBlank() && type.getCategory() == MobCategory.MISC) {
                    // 只跳过「无名字 + MISC」的技术性实体（投射物、辅助实体）。
                    // 无名字但属于 CREATURE/AMBIENT 等类别的是真生物，模组漏写实体翻译很常见，
                    // 必须照常导出，名字回退为注册名。
                    ExporterLog.LOG.info("跳过技术性实体（无名字 + MISC）：{}", id);
                    continue;
                }
                fillFallbackName(t);
                t.width = type.getDimensions().width;
                t.height = type.getDimensions().height;
                try {
                    Entity entity = type.create(mc.level);
                    if (entity != null) {
                        if (entity instanceof net.minecraft.world.entity.LivingEntity living) {
                            t.maxHealth = living.getMaxHealth();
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
            java.util.Set<String> fluidLooks = new java.util.HashSet<>();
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
                fillFluidNames(t, lang, id);
                // 流体变体（如药水的各个 NBT 状态）：同一流体按变体再展开若干条
                java.util.List<Object[]> variants = Services.PLATFORM.fluidVariants(fluid);
                t.stillTexture = Services.PLATFORM.fluidStillTexture(fluid);
                if (t.stillTexture == null) {
                    t.stillTexture = guessStillTexture(fluid);
                }
                t.flowingTexture = Services.PLATFORM.fluidFlowingTexture(fluid);
                t.fluidColor = Services.PLATFORM.fluidTint(fluid);
                if (fluid == Fluids.WATER && (t.fluidColor & 0xFFFFFF) == 0xFFFFFF) {
                    // 原版水靠群系着色，无状态接口常返回白色或未知，用默认水色
                    t.fluidColor = 0xFF3F76E4;
                }
                if (fluidLooks.add(fluidLookKey(id, t))) {
                    out.add(t);
                }
                // 变体条目：同 id，但带变体标识与各自 tint
                for (Object[] v : variants) {
                    Target vt = Target.fluid(id, fluid);
                    vt.bucket = t.bucket;
                    vt.nameZh = t.nameZh;
                    vt.nameEn = t.nameEn;
                    vt.stillTexture = t.stillTexture;
                    vt.flowingTexture = t.flowingTexture;
                    vt.fluidColor = t.fluidColor;
                    vt.fluidVariant = v.length > 0 && v[0] != null ? v[0].toString() : "";
                    // 变体名字：基础流体名 + 药水名，避免全部显示为"药水"
                    String potionKey = potionNameKey(vt.fluidVariant);
                    if (potionKey != null) {
                        String zh = resolve(lang.zh, potionKey);
                        String en = resolve(lang.en, potionKey);
                        if (!zh.isBlank()) {
                            vt.nameZh = t.nameZh + "（" + zh + "）";
                        }
                        if (!en.isBlank()) {
                            vt.nameEn = t.nameEn + " (" + en + ")";
                        }
                    }
                    if (v.length > 1 && v[1] instanceof Integer tint && tint != -1) {
                        vt.fluidTint = tint;
                        // 变体自带颜色：图标与 color 字段都用它
                        vt.fluidColor = tint;
                    }
                    if (!fluidLooks.add(fluidLookKey(id, vt))) {
                        continue;
                    }
                    out.add(vt);
                }
            }
        }
        return out;
    }

    /** 同注册名流体按实际外观（贴图 + 着色）去重，避免同图条目重复导出。 */
    private static String fluidLookKey(Object id, Target t) {
        return id + "|" + t.stillTexture + "|" + t.flowingTexture + "|" + t.fluidColor;
    }

    /** 从变体 SNBT 里取药水 id 并转成本地化键；非药水变体返回 null。 */
    private static String potionNameKey(String variant) {
        if (variant == null || variant.isBlank()) {
            return null;
        }
        // 1.20.x 的 NBT 键是大写 Potion，统一忽略大小写
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("potion[\\\"']?\\s*[:=]\\s*[\\\"']?([a-z0-9_.-]+:[a-z0-9_./-]+)",
                        java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(variant);
        if (!m.find()) {
            return null;
        }
        String full = m.group(1);
        String path = full.contains(":") ? full.substring(full.indexOf(':') + 1) : full;
        if (path.startsWith("long_")) {
            path = path.substring(5);
        } else if (path.startsWith("strong_")) {
            path = path.substring(7);
        }
        return "item.minecraft.potion.effect." + path;
    }

    /** 流体没有统一的 descriptionId：依次试 fluid / block / 桶物品，最后用注册名转写。 */
    private static void fillFluidNames(Target t, LanguagePair lang, ResourceLocation id) {
        if (t.bucket != null && !t.bucket.isEmpty()) {
            // 桶名已经带材质等参数（如格雷科技的 %s 桶），比原始键更可靠
            fillNames(t, lang, t.bucket.getDescriptionId(), t.bucket::getHoverName);
        }
        String fromPlatform = Services.PLATFORM.fluidTranslationKey(t.fluid);
        String[] candidates = {
                fromPlatform,
                "fluid." + id.getNamespace() + "." + id.getPath(),
                "block." + id.getNamespace() + "." + id.getPath(),
                "item." + id.getNamespace() + "." + id.getPath() + "_bucket",
                "item." + id.getNamespace() + "." + id.getPath(),
        };
        for (String key : candidates) {
            if (key == null || key.isBlank()) {
                continue;
            }
            if (t.nameZh.isBlank()) {
                t.nameZh = resolve(lang.zh, key);
            }
            if (t.nameEn.isBlank()) {
                t.nameEn = resolve(lang.en, key);
            }
            if (!t.nameZh.isBlank() && !t.nameEn.isBlank()) {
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
        if (name == null || name.isBlank()) {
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
        if (!t.nameEn.isBlank()) {
            return;
        }
        if (!t.nameZh.isBlank()) {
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
            if (Minecraft.getInstance().getResourceManager().getResource(candidate).isPresent()) {
                return candidate;
            }
        }
        return null;
    }

    private static void fillNames(Target t, LanguagePair lang, String descId,
                                  Supplier<Component> displayName) {
        t.nameZh = resolveName(lang.zh, descId, displayName);
        t.nameEn = resolveName(lang.en, descId, displayName);
    }

    /**
     * 用物品/实体的显示名（Component）取值，而不是直接查语言表。
     *
     * <p>模组常用带参数的翻译（格雷科技的材料物品就是 {@code %s 桶} 这类），
     * 直接读语言表只能拿到带 {@code %s} 的模板；Component 会带上参数一起解析。
     * 两种语言靠临时注入 {@link Language} 实例实现，取完立即恢复。
     */
    private static String resolveName(Language language, String key, Supplier<Component> name) {
        if (language == null) {
            return "";
        }
        Language original = Language.getInstance();
        try {
            Language.inject(language);
            String value = clean(name.get().getString());
            if (unresolved(value, key)) {
                return resolve(language, key);
            }
            return value;
        } catch (Throwable e) {
            return "";
        } finally {
            Language.inject(original);
        }
    }

    private static String resolve(Language language, String key) {
        if (language == null || key == null || key.isBlank()) {
            return "";
        }
        Language original = Language.getInstance();
        try {
            Language.inject(language);
            String value = clean(Component.translatable(key).getString());
            if (unresolved(value, key)) {
                String alternateKey = key + ".name";
                if (language.has(alternateKey)) {
                    String alternate = clean(Component.translatable(alternateKey).getString());
                    if (!unresolved(alternate, alternateKey)) {
                        return alternate;
                    }
                }
                return "";
            }
            return value;
        } catch (Throwable ignored) {
            return "";
        } finally {
            Language.inject(original);
        }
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
        return value == null || value.isBlank() || value.equals(key)
                || value.startsWith("item.") || value.startsWith("block.")
                || value.startsWith("entity.") || value.startsWith("effect.");
    }

    /** 数据包物品没有可查的翻译键：把同一个显示名分别按 zh_cn / en_us 解析一次。 */
    public static String[] localizedDisplayName(Supplier<Component> name) {
        LanguagePair lang = loadLanguages();
        String zh = resolveName(lang.zh, "", name);
        String en = resolveName(lang.en, "", name);
        if (zh.isEmpty() || en.isEmpty()) {
            String raw = "";
            try {
                Component component = name.get();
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
    private static LanguagePair cachedLanguages;
    private static long cachedLanguagesAt;

    /**
     * 语言表只读一次并缓存：物品/方块/实体/效果/群系统统复用，避免每次扫描都重新解析两份 lang json。
     * 导出运行期间语言文件不会变化，缓存失效时间取 5 分钟。
     */
    private static synchronized LanguagePair loadLanguages() {
        long now = System.currentTimeMillis();
        if (cachedLanguages != null && now - cachedLanguagesAt < 60_000L) {
            return cachedLanguages;
        }
        LanguagePair pair = new LanguagePair();
        pair.zh = new MapLanguage(loadLanguage("zh_cn"));
        pair.en = new MapLanguage(loadLanguage("en_us"));
        cachedLanguages = pair;
        cachedLanguagesAt = now;
        return pair;
    }

    private static Map<String, String> loadLanguage(String code) {
        Map<String, String> out = new HashMap<>();
        try {
            var rm = Minecraft.getInstance().getResourceManager();
            var files = rm.listResources("lang", loc -> loc.getPath().equals("lang/" + code + ".json"));
            for (var entry : files.entrySet()) {
                try (var in = entry.getValue().open()) {
                    JsonObject json = GSON.fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), JsonObject.class);
                    if (json == null) {
                        continue;
                    }
                    for (var field : json.entrySet()) {
                        if (field.getValue().isJsonPrimitive()) {
                            out.put(field.getKey(), field.getValue().getAsString());
                        }
                    }
                } catch (Throwable ignored) {
                    // 单个语言文件损坏不影响其它命名空间
                }
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("语言表加载失败 {}: {}", code, e.toString());
        }
        return out;
    }

    private static String creativeTab(Item item, Minecraft mc) {
        ensureCreativeCache(mc);
        return creativeTabs.getOrDefault(item, "未知");
    }

    private static void ensureCreativeCache(Minecraft mc) {
        if (creativeTabs != null && creativeLevel.get() == mc.level) {
            return;
        }
        creativeLevel = new java.lang.ref.WeakReference<>(mc.level);
        creativeTabs = new HashMap<>();
        creativeVariants = new HashMap<>();
        searchVariants = new HashMap<>();
        for (CreativeModeTab tab : CreativeModeTab.TABS) {
            if (tab == null) {
                continue;
            }
            // 1.17.1~1.19.2 没有搜索页展示集合接口，只收集搜索标签页里带 NBT 的栈作为补充候选。
            // 搜索页包含所有物品，不能覆盖真实分类，收集后直接跳过分类统计。
            if (tab == CreativeModeTab.TAB_SEARCH) {
                net.minecraft.core.NonNullList<ItemStack> searchItems = net.minecraft.core.NonNullList.create();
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
            String name;
            try {
                name = tab.getDisplayName().getString();
            } catch (Throwable e) {
                name = "未知";
            }
            net.minecraft.core.NonNullList<ItemStack> items = net.minecraft.core.NonNullList.create();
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
                creativeVariants.computeIfAbsent(stack.getItem(), k -> new ArrayList<>())
                        .add(stack.copy());
            }
        }
    }

    /** 物品本体 + 该物品在创造物品栏里实际出现的NBT 变体。 */
    private static List<Variant> itemVariants(Item item, Minecraft mc) {
        ensureCreativeCache(mc);
        List<Variant> out = new ArrayList<>();
        out.add(new Variant(new ItemStack(item), "", false));
        if (!creativeVariants.containsKey(item) && !searchVariants.containsKey(item)) {
            return out;
        }
        Set<ItemIdentity> seen = new HashSet<>();
        seen.add(new ItemIdentity(out.get(0).stack()));
        Set<String> labels = new HashSet<>();
        // 先分类页（含基础栈之后的真实分类），最后才是搜索页补充项。
        for (boolean searchOnly : new boolean[]{false, true}) {
            List<ItemStack> candidates = (searchOnly ? searchVariants : creativeVariants).get(item);
            if (candidates == null) {
                continue;
            }
            for (ItemStack stack : candidates) {
                if (out.size() >= MAX_VARIANTS) {
                    return out;
                }
                if (stack == null || stack.isEmpty() || !seen.add(new ItemIdentity(stack))) {
                    continue;
                }
                // 标签只用于文件名，完整 NBT 参与判等。
                String label = uniqueLabel(labelOf(stack.hasTag() ? stack.getTag() : new CompoundTag(), out.size()), labels);
                out.add(new Variant(singleCopy(stack), label, searchOnly));
            }
        }
        return out;
    }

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

    private record Variant(ItemStack stack, String label, boolean searchOnly) {}

    private static final class LanguagePair {
        Language zh;
        Language en;
    }

    /** 用合并后的语言表包一个 Language，便于临时注入解析带参数的翻译。 */
    private static final class MapLanguage extends Language {
        private final Map<String, String> translations;

        MapLanguage(Map<String, String> translations) {
            this.translations = translations;
        }

        @Override
        public String getOrDefault(String key) {
            return translations.getOrDefault(key, key);
        }

        @Override
        public boolean has(String key) {
            return translations.containsKey(key);
        }

        @Override
        public boolean isDefaultRightToLeft() {
            return false;
        }

        @Override
        public FormattedCharSequence getVisualOrder(FormattedText text) {
            return FormattedCharSequence.forward(text.getString(), Style.EMPTY);
        }
    }

    private static ItemStack singleCopy(ItemStack stack) {
        ItemStack copy = stack.copy();
        copy.setCount(1);
        return copy;
    }
}
