package io.github.zgxhzhr.meowarchive.exporter.recipe.jei;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeFilter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeInput;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeOutput;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeProvider;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeRecord;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeSlot;

import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.common.Internal;
import mezz.jei.library.export.RecipeExportRenderer;
import mezz.jei.library.export.RecipeExportSupport;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Optional;

/**
 * JEI 侧的配方枚举端。
 *
 * <p>画面与槽位都来自 JEI fork 的 {@link RecipeExportRenderer}：它在离屏目标上
 * 调 JEI 自己的 {@code drawRecipe}，抑制物品时只留底板，因此导出的图与游戏内一致，
 * 槽位矩形也与图像同源（渲染期采集）。
 */
public final class JeiRecipeProvider implements RecipeProvider {

    public static final String MOD_ID = "jei";

    /** 图片回调：由编排层注入，负责把图存进资产表并返回键。 */
    private java.util.function.Function<BufferedImage, String> imageSink;
    private String namespace = "";
    private int limit = -1;
    /** 因不匹配目标命名空间而跳过的条数（不是失败）。 */
    private static boolean CAT_LOG_DONE;

    public int skipped;
    /** 真正渲染失败的条数。 */
    public int failed;

    /**
     * 变体配方用的标签：纹饰套用到任意护甲、附魔作用到任意工具。
     * 它们产出的是同一件物品的变体，导出会变成大量重复卡片，直接跳过。
     */
    private static final java.util.Set<String> VARIANT_TAGS = java.util.Set.of(
            "minecraft:trimmable_armor",
            "minecraft:trim_materials",
            "minecraft:enchantable/armor",
            "minecraft:enchantable/weapon",
            "minecraft:enchantable/tool");

    public void setImageSink(java.util.function.Function<BufferedImage, String> sink) {
        this.imageSink = sink;
    }

    public void setNamespace(String namespace) {
        this.namespace = namespace == null ? "" : namespace;
    }

    public void setLimit(int limit) {
        this.limit = limit;
    }

    @Override
    public String id() {
        return "jei";
    }

    @Override
    public String version() {
        return ModList.get().getModContainerById(MOD_ID)
                .map(c -> c.getModInfo().getVersion().toString())
                .orElse("");
    }

    @Override
    public boolean isAvailable() {
        if (!ModList.get().isLoaded(MOD_ID)) {
            return false;
        }
        try {
            Class.forName("mezz.jei.library.export.RecipeExportRenderer");
            Internal.getJeiRuntime();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void collect(RecipeFilter filter, RecipeCollector collector) {
        IJeiRuntime runtime;
        try {
            runtime = Internal.getJeiRuntime();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("JEI runtime 未就绪: {}", t.toString());
            return;
        }
        IRecipeManager manager = runtime.getRecipeManager();
        int exported = 0;
        for (IRecipeCategory<?> category : manager.createRecipeCategoryLookup()
                .includeHidden().get().toList()) {
            if (limit > 0 && exported >= limit) {
                break;
            }
            List<?> recipes = manager.createRecipeLookup((RecipeType) category.getRecipeType())
                    .includeHidden().get().toList();
            for (Object recipe : recipes) {
                if (limit > 0 && exported >= limit) {
                    break;
                }
                try {
                    Optional<?> opt = manager.createRecipeLayoutDrawable(
                            (IRecipeCategory) category, recipe,
                            runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
                    if (opt.isEmpty()) {
                        continue;
                    }
                    IRecipeLayoutDrawable<?> layout = (IRecipeLayoutDrawable<?>) opt.get();
                    RecipeRecord record = build(category, recipe, layout, collector);
                    if (record == null) {
                        continue;
                    }
                    collector.accept(record);
                    exported++;
                } catch (Throwable t) {
                    ExporterLog.LOG.warn("JEI 配方映射失败: {}", t.toString());
                }
            }
        }
        ExporterLog.LOG.info("JEI 导出: {} 条", exported);
    }

    private RecipeRecord build(IRecipeCategory<?> category, Object recipe,
                               IRecipeLayoutDrawable<?> layout, RecipeCollector collector) {
        RecipeRecord record = new RecipeRecord();
        record.provider = id();
        record.providerVersion = version();
        record.displayedBy = "jei";


        // 1) 先在干净状态下收集槽位与物品、渲染图标：
        // 先按命名空间过一遍槽位，未命中的配方直接返回，避免白渲染（全量时能省掉 2/3 以上）
        // 仅排除锻造纹饰类配方（纹饰可套到任意护甲，会产生大量同物变体）。
        // 只认这两个标签，普通 tag 配方不受影响。
        for (var view : layout.getRecipeSlotsView().getSlotViews()) {
            String t = view.getTagKey().map(k -> k.location().toString()).orElse(null);
            if ("minecraft:trimmable_armor".equals(t) || "minecraft:trim_materials".equals(t)) {
                skipped++;
                return null;
            }
        }

        if (!namespace.isBlank()) {
            boolean hit = false;
            String prefix = namespace + ":";
            for (var view : layout.getRecipeSlotsView().getSlotViews()) {
                if (view.getRole() != mezz.jei.api.recipe.RecipeIngredientRole.OUTPUT) {
                    continue;
                }
                var st = view.getDisplayedItemStack();
                if (st.isPresent() && !st.get().isEmpty()) {
                    String cid = BuiltInRegistries.ITEM.getKey(st.get().getItem()).toString();
                    if (cid.startsWith(prefix)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (!hit) {
                skipped++;
                return null;
            }
        }
        //    JEI 的离屏渲染会改写投影/光照/framebuffer，之后再画物品会得到全透明图
        java.util.List<Boolean> roleOut = new java.util.ArrayList<>();
        java.util.List<String> icons = new java.util.ArrayList<>();
        java.util.List<String> itemIds = new java.util.ArrayList<>();
        java.util.List<String> itemNames = new java.util.ArrayList<>();
        java.util.List<Integer> itemCounts = new java.util.ArrayList<>();
        // 图标按槽位像素尺寸渲染（16 × GUI 缩放），与槽位 1:1，避免缩放引入偏移
        int iconSize = Math.max(16, (int) Math.round(16 * net.minecraft.client.Minecraft
                .getInstance().getWindow().getGuiScale()));
        layout.getRecipeSlotsView().getSlotViews().forEach(view -> {
            roleOut.add(view.getRole() == mezz.jei.api.recipe.RecipeIngredientRole.OUTPUT);
            Optional<ItemStack> st = view.getDisplayedItemStack().filter(s -> !s.isEmpty());
            // 物品图层已经包含物品，逐槽位图标不再渲染（省掉每条配方 N 次 framebuffer 开关）
            icons.add("");
            itemIds.add(st.map(s -> BuiltInRegistries.ITEM.getKey(s.getItem()).toString()).orElse(null));
            itemNames.add(st.map(s -> s.getHoverName().getString()).orElse(null));
            itemCounts.add(st.map(ItemStack::getCount).orElse(1));
        });

        // 2) 再做布局离屏渲染，拿干净底图与槽位矩形
        RecipeExportRenderer.Rendered clean = RecipeExportRenderer.render(layout, true);
        RecipeExportRenderer.Rendered full = RecipeExportRenderer.render(layout, false);
        if (imageSink != null) {
            String key = imageSink.apply(clean.image());
            if (key != null && !key.isBlank()) {
                record.background = key;
            }
            // 物品图层 = 完整图 - 干净底图：对齐由构造保证，不依赖槽位坐标
            String layerKey = imageSink.apply(diffLayer(full.image(), clean.image()));
            if (layerKey != null && !layerKey.isBlank()) {
                record.preview = layerKey;
            }
        }
        int i = 0;
        for (RecipeExportSupport.SlotBounds slot : clean.slots()) {
            boolean out = i < roleOut.size() && roleOut.get(i);
            record.slots.add(new RecipeSlot(
                    out ? RecipeSlot.ROLE_OUTPUT : RecipeSlot.ROLE_INPUT,
                    i, slot.x(), slot.y(), slot.width(), slot.height(),
                    i < itemIds.size() ? itemIds.get(i) : null,
                    i < itemNames.size() ? itemNames.get(i) : null,
                    i < itemCounts.size() ? itemCounts.get(i) : 1,
                    i < icons.size() ? icons.get(i) : null));
            i++;
        }

        // 3) 组装输入/输出，图标用第 1 步算好的键
        int[] vi = {0};
        layout.getRecipeSlotsView().getSlotViews().forEach(view -> {
            int index = vi[0]++;
            Optional<ItemStack> stack = view.getDisplayedItemStack();
            if (stack.isEmpty() || stack.get().isEmpty()) {
                return;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.get().getItem()).toString();
            // 一个格子可以由多种物品组成（矿物词典）：候选写进 JSON，图里不画角标
            java.util.List<String> candidates = new java.util.ArrayList<>();
            for (var typed : view.getAllIngredientsList()) {
                if (typed == null) {
                    continue;
                }
                Object val = typed.getIngredient();
                if (val instanceof ItemStack is && !is.isEmpty()) {
                    String cid = BuiltInRegistries.ITEM.getKey(is.getItem()).toString();
                    if (!candidates.contains(cid)) {
                        candidates.add(cid);
                    }
                }
            }
            String tag = view.getTagKey().map(k -> k.location().toString()).orElse(null);
            if (roleOut.get(index)) {
                RecipeOutput out = new RecipeOutput();
                out.registerName = id;
                out.name = displayName(stack.get());
                out.name = displayName(stack.get());
                out.englishName = englishName(stack.get());
                out.count = stack.get().getCount();
                record.outputs.add(out);
            } else {
                RecipeInput input = new RecipeInput();
                input.slot = index;
                input.registerName = id;
                input.name = displayName(stack.get());
                input.englishName = englishName(stack.get());
                input.count = stack.get().getCount();
                if (tag != null) {
                    input.kind = RecipeInput.KIND_TAG;
                    input.tag = tag;
                    // tag 型输入不需要名字/英文名
                    input.name = "";
                    input.englishName = "";
                } else if (candidates.size() > 1) {
                    input.kind = RecipeInput.KIND_ANY;
                }
                if (candidates.size() > 1) {
                    input.candidates.addAll(candidates);
                }
                record.inputs.add(input);
            }
        });
        // 稳定 id：基于内容签名而不是对象 hashCode（后者跨运行会变）
        StringBuilder sig = new StringBuilder();
        record.inputs.forEach(in -> sig.append("i:").append(in.registerName).append(";"));
        record.outputs.forEach(out -> sig.append("o:").append(out.registerName).append(";"));
        record.recipeId = category.getRecipeType().getUid() + "#"
                + io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                        .sha256Hex(sig.toString()).substring(0, 8);
        // 配方原文：用该配方自己的 Codec 编码，数据包字段以此为准（含 chance/weight 等）
        record.raw = rawOf(recipe);
        // 合成机器来源：类别 uid 的命名空间即所属模组，写进 machine 字段
        try {
            var uid = category.getRecipeType().getUid();
            var machine = new io.github.zgxhzhr.meowarchive.exporter.recipe.MachineRef();
            machine.categoryId = uid.toString();
            machine.namespace = uid.getNamespace();
            machine.source = io.github.zgxhzhr.meowarchive.exporter.recipe.MachineRef
                    .sourceOf(machine.namespace);
            machine.modName = net.neoforged.fml.ModList.get()
                    .getModContainerById(machine.namespace)
                    .map(c -> c.getModInfo().getDisplayName()).orElse(machine.namespace);
            if (category.getTitle() != null) {
                machine.name = category.getTitle().getString();
            }
            record.machine = machine;
            // 催化物：这个配方能在哪些机器/方块上做（JEI 的 catalyst 列表）
            try {
                var catalysts = Internal.getJeiRuntime().getRecipeManager()
                        .createRecipeCatalystLookup(category.getRecipeType())
                        .getItemStack()
                        .map(s -> BuiltInRegistries.ITEM.getKey(s.getItem()).toString())
                        .distinct()
                        .toList();
                machine.catalysts.addAll(catalysts);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
        fillFromRaw(record);
        if (!keep(record)) {
            return null;
        }
        return record;
    }

    /** 逐像素相减：完整图里与底图不同的像素保留，其余透明。 */
    private static java.awt.image.BufferedImage diffLayer(java.awt.image.BufferedImage full,
                                                          java.awt.image.BufferedImage clean) {
        int w = Math.min(full.getWidth(), clean.getWidth());
        int h = Math.min(full.getHeight(), clean.getHeight());
        java.awt.image.BufferedImage out =
                new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int a = full.getRGB(x, y);
                int b = clean.getRGB(x, y);
                out.setRGB(x, y, a == b ? 0 : a);
            }
        }
        return out;
    }

    /** 渲染物品图标并登记成资产，返回键；失败返回空串。 */
    private String storeIcon(RecipeCollector collector, ItemStack stack, int size) {
        try {
            // JEI 的离屏渲染会把光照切成 GUI 平面光；不恢复 3D 物品光照，
            // ItemIconRenderer 画出来是全透明，最终 any=false → 返回 null
            com.mojang.blaze3d.platform.Lighting.setupFor3DItems();
            java.awt.image.BufferedImage image =
                    io.github.zgxhzhr.meowarchive.exporter.render.ItemIconRenderer.render(stack, size);
            if (image == null) {
                ExporterLog.LOG.warn("JEI 图标渲染返回 null: {}", stack.getItem().toString());
                return "";
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            byte[] png = out.toByteArray();
            String key = "icon:" + io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                    .sha256Hex(png).substring(0, 16);
            collector.assets().add(new io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset(
                    key, io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset.TYPE_ICON,
                    image.getWidth(), image.getHeight(),
                    java.util.Base64.getEncoder().encodeToString(png)));
            return key;
        } catch (Throwable t) {
            ExporterLog.LOG.warn("JEI 图标渲染失败: {}", t.toString());
            return "";
        }
    }

    private boolean matches(String id) {
        return namespace.isBlank() || (id != null && id.startsWith(namespace + ":"));
    }

    /**
     * 规则：产出物必须命中目标命名空间才导出；没有产出物的配方一律不导出
     * （它们无法满足"产出物含有目标模组物品"这条判据）。
     */
    private boolean keep(RecipeRecord record) {
        // 只排除 JEI 运行时合成的铁砧组合（附魔/修复），它们是组合而非配方；
        // 其余拿不到 raw 的类别照常导出，否则整类机器配方会被静默丢掉
        String catId = record.recipeId.split("#")[0];
        // 只保留原版合成逻辑与目标模组自己的合成逻辑（自己的机器/祭坛/魔法等），
        // 其它模组的机器不导出（例如用 Create 机器产出 AE2 物品的配方）
        String catNs = catId.contains(":") ? catId.substring(0, catId.indexOf(':')) : catId;
        if (!catNs.equals("minecraft") && !catNs.equals(namespace)) {
            skipped++;
            return false;
        }
        if ("minecraft:anvil".equals(catId)) {
            skipped++;
            return false;
        }
        if (record.outputs.isEmpty()) {
            return false;
        }
        if (namespace.isBlank()) {
            return true;
        }
        for (RecipeOutput output : record.outputs) {
            if (matches(output.registerName)) {
                return true;
            }
        }
        return false;
    }
    /** 一条待处理配方（无渲染，可提前枚举）。 */
    public record Entry(IRecipeCategory<?> category, Object recipe) {
    }

    /** 仅枚举，不做任何渲染；用于分帧导出。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public java.util.List<Entry> enumerate(int limit) {
        java.util.List<Entry> out = new java.util.ArrayList<>();
        IJeiRuntime rt;
        try {
            rt = Internal.getJeiRuntime();
        } catch (Throwable t) {
            return out;
        }
        IRecipeManager manager = rt.getRecipeManager();
        if (!CAT_LOG_DONE) {
            CAT_LOG_DONE = true;
            ExporterLog.LOG.info("JEI 类别清单: {}",
                    rt.getRecipeManager().createRecipeCategoryLookup().includeHidden().get()
                            .map(c -> c.getRecipeType().getUid().toString())
                            .sorted().toList());
        }
        for (IRecipeCategory<?> category : manager.createRecipeCategoryLookup()
                .includeHidden().get().toList()) {
            if (limit > 0 && out.size() >= limit) {
                break;
            }
            java.util.List<?> recipes = manager.createRecipeLookup((RecipeType) category.getRecipeType())
                    .includeHidden().get().toList();
            for (Object recipe : recipes) {
                if (limit > 0 && out.size() >= limit) {
                    break;
                }
                out.add(new Entry(category, recipe));
            }
        }
        return out;
    }

    /** 渲染并映射单条配方；失败返回 null。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public RecipeRecord renderOne(Entry entry, RecipeCollector collector) {
        try {
            IJeiRuntime rt = Internal.getJeiRuntime();
            java.util.Optional<?> opt = rt.getRecipeManager().createRecipeLayoutDrawable(
                    (IRecipeCategory) entry.category(), entry.recipe(),
                    rt.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
            if (opt.isEmpty()) {
                return null;
            }
            IRecipeLayoutDrawable<?> layout = (IRecipeLayoutDrawable<?>) opt.get();
            return build(entry.category(), entry.recipe(), layout, collector);
        } catch (Throwable t) {
            return null;
        }
    }

    private static final java.util.Map<String, String> EN_CACHE = new java.util.HashMap<>();
    private static final java.util.Set<String> EN_LOADED = new java.util.HashSet<>();

    /** 从物品所属命名空间的 en_us.json 取英文名；读不到就退回注册名的 path。 */
    private static String englishName(ItemStack stack) {
        String n = langName(stack, "en_us");
        return n == null ? "" : n;
    }

    /** 中文名缺失时退回英文名；两者都没有则留空。 */
    private static String displayName(ItemStack stack) {
        String zh = langName(stack, "zh_cn");
        if (zh != null && !zh.isBlank()) {
            return zh;
        }
        String en = langName(stack, "en_us");
        return en == null ? "" : en;
    }

    /** 从指定语言的 lang 文件取名字；没有返回 null。 */
    private static String langName(ItemStack stack, String lang) {
        try {
            var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            String ns = id.getNamespace();
            String cacheKey = ns + "/" + lang;
            if (EN_LOADED.add(cacheKey)) {
                var rm = net.minecraft.client.Minecraft.getInstance().getResourceManager();
                var res = rm.getResource(net.minecraft.resources.ResourceLocation
                        .fromNamespaceAndPath(ns, "lang/" + lang + ".json"));
                if (res.isPresent()) {
                    try (var in = res.get().open()) {
                        var json = com.google.gson.JsonParser.parseReader(
                                new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
                        for (var e : json.getAsJsonObject().entrySet()) {
                            EN_CACHE.put(cacheKey + "|" + e.getKey(), e.getValue().getAsString());
                        }
                    }
                }
            }
            return EN_CACHE.get(cacheKey + "|" + stack.getItem().getDescriptionId());
        } catch (Throwable t) {
            return null;
        }
    }

    /** 用配方自身的 Codec 编码出原文 JSON；不支持的配方返回 null。 */
    /** 优先读数据包原文；读不到再用 Codec 编码；都不行返回 null。 */
    /** 配方实例 → 数据包 id 的身份映射（JEI 运行时持有全部 RecipeHolder）。 */
    private static java.util.Map<Object, net.minecraft.resources.ResourceLocation> ID_MAP;

    private static java.util.Map<Object, net.minecraft.resources.ResourceLocation> idMap() {
        if (ID_MAP == null) {
            ID_MAP = new java.util.IdentityHashMap<>();
            try {
                var holders = mezz.jei.common.Internal.getClientSyncedRecipes();
                if (holders != null) {
                    for (var h : holders) {
                        ID_MAP.put(h.value(), h.id());
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return ID_MAP;
    }

    private static com.google.gson.JsonObject rawOf(Object recipe) {
        try {
            if (recipe instanceof net.minecraft.world.item.crafting.RecipeHolder<?> holder) {
                var raw = rawFromPack(holder.id());
                if (raw != null) {
                    return raw;
                }
                Object value = holder.value();
                if (value instanceof net.minecraft.world.item.crafting.Recipe<?> r) {
                    return encode(r);
                }
                return null;
            }
            if (recipe instanceof net.minecraft.world.item.crafting.Recipe<?> r) {
                return encode(r);
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("配方原文获取失败: {}", t.toString());
        }
        return null;
    }

    private static com.google.gson.JsonObject encode(net.minecraft.world.item.crafting.Recipe<?> r) {
        var encoded = net.minecraft.world.item.crafting.Recipe.CODEC
                .encodeStart(com.mojang.serialization.JsonOps.INSTANCE, r);
        return encoded.result().map(v -> v.getAsJsonObject()).orElse(null);
    }

    /** 按配方 id 在资源包里找 data/<ns>/recipe/<path>.json —— 这是数据包原文，含全部字段。 */

    private static com.google.gson.JsonObject rawFromPack(net.minecraft.resources.ResourceLocation id) {
        // 不同模组把配方放在 recipe/ 或 recipes/ 下，两种都要试
        for (String dir : new String[]{"recipe", "recipes"}) {
            var raw = rawFromPackDir(id, dir);
            if (raw != null) {
                return raw;
            }
        }
        return null;
    }

    private static com.google.gson.JsonObject rawFromPackDir(net.minecraft.resources.ResourceLocation id,
                                                             String dir) {
        var loc = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(
                id.getNamespace(), dir + "/" + id.getPath() + ".json");
        // 数据包在服务端资源里；客户端资源管理器看不到模组数据，必须先问单机服务端
        var mc = net.minecraft.client.Minecraft.getInstance();
        java.util.List<net.minecraft.server.packs.resources.ResourceManager> sources =
                new java.util.ArrayList<>();
        try {
            var server = mc.getSingleplayerServer();
            if (server != null) {
                sources.add(server.getResourceManager());
            }
        } catch (Throwable ignored) {
        }
        sources.add(mc.getResourceManager());
        for (var rm : sources) {
            try {
                var res = rm.getResource(loc);
                if (res.isEmpty()) {
                    continue;
                }
                try (var in = res.get().open()) {
                    return com.google.gson.JsonParser.parseReader(
                            new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8))
                            .getAsJsonObject();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 从原文 JSON 填充类型化字段；raw 为空时不做任何事。 */
    private static void fillFromRaw(RecipeRecord record) {
        var raw = record.raw;
        if (raw == null) {
            return;
        }
        try {
            if (raw.has("processing_time")) {
                record.processingTime = raw.get("processing_time").getAsInt();
            }
            if (raw.has("cookingtime")) {
                record.cookingTime = raw.get("cookingtime").getAsInt();
            }
            if (raw.has("experience")) {
                record.experience = raw.get("experience").getAsFloat();
            }
            if (raw.has("group")) {
                record.group = raw.get("group").getAsString();
            }
            if (raw.has("category")) {
                record.category = raw.get("category").getAsString();
            }
            if (raw.has("keep_held_item")) {
                record.keepHeldItem = raw.get("keep_held_item").getAsBoolean();
            }
            if (raw.has("pattern")) {
                record.pattern = new java.util.ArrayList<>();
                raw.getAsJsonArray("pattern").forEach(e -> record.pattern.add(e.getAsString()));
            }
            if (raw.has("key")) {
                record.keyMap = new java.util.LinkedHashMap<>();
                for (var e : raw.getAsJsonObject("key").entrySet()) {
                    var list = new java.util.ArrayList<String>();
                    var v = e.getValue();
                    if (v.isJsonArray()) {
                        v.getAsJsonArray().forEach(x -> list.add(x.toString()));
                    } else {
                        list.add(v.toString());
                    }
                    record.keyMap.put(e.getKey(), list);
                }
            }
            if (raw.has("neoforge:conditions")) {
                raw.getAsJsonArray("neoforge:conditions")
                        .forEach(e -> record.conditions.add(e.toString()));
            }
            if (raw.has("ammo")) {
                var a = raw.get("ammo");
                if (a.isJsonArray()) {
                    a.getAsJsonArray().forEach(e -> record.ammo.add(e.toString()));
                } else {
                    record.ammo.add(a.toString());
                }
            }
            // 产出概率/权重：raw 的 results[] 与 outputs 按顺序对齐
            // root 级 weight（部分模组放在顶层）
            if (raw.has("weight") && !record.outputs.isEmpty()) {
                record.outputs.get(0).weight = raw.get("weight").getAsDouble();
            }
            if (raw.has("results") && raw.get("results").isJsonArray()) {
                var arr = raw.getAsJsonArray("results");
                for (int i = 0; i < arr.size() && i < record.outputs.size(); i++) {
                    var e = arr.get(i);
                    if (!e.isJsonObject()) {
                        continue;
                    }
                    var o = e.getAsJsonObject();
                    if (o.has("chance")) {
                        record.outputs.get(i).chance = o.get("chance").getAsDouble();
                    }
                    if (o.has("weight")) {
                        record.outputs.get(i).weight = o.get("weight").getAsDouble();
                    }
                }
            } else if (raw.has("result") && !record.outputs.isEmpty()) {
                var r0 = raw.get("result");
                if (r0.isJsonObject()) {
                    var o = r0.getAsJsonObject();
                    if (o.has("chance")) {
                        record.outputs.get(0).chance = o.get("chance").getAsDouble();
                    }
                }
            }

            record.hasExtras = record.processingTime > 0 || record.cookingTime > 0
                    || record.experience > 0 || !record.group.isBlank() || !record.category.isBlank()
                    || !record.conditions.isEmpty() || (record.pattern != null && !record.pattern.isEmpty())
                    || (record.keyMap != null && !record.keyMap.isEmpty())
                    || record.keepHeldItem || !record.ammo.isEmpty();
        } catch (Throwable ignored) {
        }
    }
}




















