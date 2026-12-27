package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;

import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

public final class Target {
    public enum ItemSource { REGISTRY, DATAPACK, BOTH }

    public enum Kind {
        ITEM("items"), ENTITY("entities"), EFFECT("effects"), FLUID("fluids");

        public final String key;

        Kind(String key) {
            this.key = key;
        }
    }

    public final Kind kind;
    public final Identifier id;
    public final ItemStack stack;
    public final EntityType<?> entityType;
    public final MobEffect effect;
    public final Fluid fluid;
    public final Map<Integer, BufferedImage> icons = new LinkedHashMap<>();
    /** 物品 / 流体：平面动画模型导出的 GIF 字节，按图标尺寸存放。 */
    public final Map<Integer, byte[]> animatedGifs = new LinkedHashMap<>();
    /** 流体：单面静止贴图的动画 GIF 字节（小图标用），按图标尺寸存放。 */
    public final Map<Integer, byte[]> stillAnimatedGifs = new LinkedHashMap<>();
    /** 只有纯数据包条目使用本轮临时编号，合并条目仍沿用注册表 ID。 */
    public ItemSource itemSource = ItemSource.REGISTRY;
    /** 仅由创造栏搜索页发现的候选。经过图标比对才能作为新增变体写出。 */
    public boolean searchVariant;
    public String nameZh = "";
    public String nameEn = "";
    public String creativeTab = "未知";
    public final String tags;
    public String entityCategory = "";
    public double width;
    public double height;
    public double maxHealth;
    public boolean fireImmune;
    public boolean tameable;
    public String renderer = "";
    public boolean noVisual;
    public boolean suspect;
    public String suspectReason = "";
    public int color;
    public boolean instant;
    public String effectCategory = "";
    public int expectedColorCount;
    /** 流体：同流体的桶物品，取不到时为空栈。 */
    public ItemStack bucket = ItemStack.EMPTY;
    /** 流体：静止贴图，取不到时为 null。 */
    public Identifier stillTexture;
    /** 流体：着色（ARGB），-1 表示未知。 */
    public int fluidColor = -1;
    /** 流体变体标识（数据组件 SNBT），只对流体的变体条目有值。 */
    public String fluidVariant = "";

    /** 该变体的 tint 色；-1 表示沿用流体默认色。 */
    public int fluidTint = -1;

    /** 流体：实际使用的图标来源（texture / bucket / 空）。 */
    public String fluidIconSource = "";
    /** 流体：流动贴图（仅记录，图标使用静止贴图），取不到时为 null。 */
    public Identifier flowingTexture;
    /** 流体：旧的平面图标（静止贴图/桶），保留给调用方。 */
    public final Map<Integer, BufferedImage> stillIcons = new LinkedHashMap<>();
    /** 流体：平面图标的来源（texture / bucket / 空）。 */
    public String fluidStillIconSource = "";

    private Target(Kind kind, Identifier id, ItemStack stack, EntityType<?> entityType, MobEffect effect,
                   Fluid fluid) {
        this.kind = kind;
        this.id = id;
        this.stack = stack;
        // 数据包条目的 id 可能是 dp1 等临时编号，标签统一从真实物品栈读取。
        this.tags = kind == Kind.ITEM ? itemTags(stack) : "[]";
        this.entityType = entityType;
        this.effect = effect;
        this.fluid = fluid;
    }

    /** 从真实物品栈的物品持有者读取已绑定标签，按完整 ID 排序后拼成 [a,b]。 */
    private static String itemTags(ItemStack stack) {
        try {
            // 空栈或持有者未绑定时 isEmpty()/tags() 都可能抛异常，统一在兜底内处理。
            if (stack.isEmpty()) {
                return "[]";
            }
            Holder<Item> holder = stack.typeHolder();
            // 26.x 的 Holder.Reference 在标签未绑定时 tags() 会抛异常，先判断持有者是否已绑定。
            if (!holder.isBound()) {
                return "[]";
            }
            return holder.tags()
                    .map(TagKey::location)
                    .map(Identifier::toString)
                    .sorted()
                    .collect(Collectors.joining(",", "[", "]"));
        } catch (RuntimeException | LinkageError e) {
            String detail;
            try {
                // 坏栈的 toString() 也可能访问未绑定值，这里再兜一层。
                detail = stack.toString();
            } catch (RuntimeException | LinkageError ignored) {
                detail = "无法读取物品信息";
            }
            ExporterLog.LOG.warn("读取物品标签失败，回落为空列表: {}", detail, e);
            return "[]";
        }
    }

    public static Target item(Identifier id, ItemStack stack) {
        return new Target(Kind.ITEM, id, stack, null, null, null);
    }

    public static Target entity(Identifier id, EntityType<?> type) {
        return new Target(Kind.ENTITY, id, null, type, null, null);
    }

    public static Target effect(Identifier id, MobEffect effect) {
        return new Target(Kind.EFFECT, id, null, null, effect, null);
    }

    public static Target fluid(Identifier id, Fluid fluid) {
        return new Target(Kind.FLUID, id, null, null, null, fluid);
    }

    /** ARGB 的最高位属于透明度，只有 -1 表示未提供变体色。 */
    public int effectiveFluidColor() {
        return fluidTint == -1 ? fluidColor : fluidTint;
    }

    private record StoredIcon(boolean animated, BatchIconStore.Bytes bytes) {}
    private final Map<Integer, StoredIcon> stored = new LinkedHashMap<>();
    private int largeColors;

    void rememberPng(int size, BufferedImage image, BatchIconStore.Bytes png) {
        if (size == 128 && (kind == Kind.ENTITY || kind == Kind.EFFECT)) {
            largeColors = ImageUtil.colorCount(image);
        }
        stored.put(size, new StoredIcon(false, png));
    }

    void rememberAnimation(int size, BatchIconStore.Bytes bytes) {
        stored.put(size, new StoredIcon(true, bytes));
    }

    boolean hasPng(int size) {
        StoredIcon cached = stored.get(size);
        return icons.containsKey(size) || cached != null && !cached.animated();
    }

    boolean hasAnimation(int size) {
        StoredIcon cached = stored.get(size);
        return animatedGifs.containsKey(size) || cached != null && cached.animated();
    }

    byte[] iconBytes(int size) {
        StoredIcon cached = stored.get(size);
        if (cached != null) return cached.bytes().read();
        byte[] animated = animatedGifs.get(size);
        if (animated != null) return animated;
        BufferedImage image = icons.get(size);
        return image == null ? null : ImageUtil.png(image);
    }

    int largeColorCount() {
        return icons.containsKey(128) ? ImageUtil.colorCount(icons.get(128)) : largeColors;
    }

    void forgetStoredIcons() {
        stored.clear();
        largeColors = 0;
    }

    public boolean hasIcon() {
        return !stored.isEmpty() || !icons.isEmpty() || !animatedGifs.isEmpty();
    }

    public String path() {
        return id.getPath();
    }

    public String namespace() {
        return id.getNamespace();
    }
}
