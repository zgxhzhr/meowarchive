package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.entity.Entity;
import net.minecraft.fluid.Fluid;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraft.util.ResourceLocation;

import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.Map;

public final class Target {
    public enum Kind {
        ITEM("items"), ENTITY("entities"), EFFECT("effects"), FLUID("fluids");

        public final String key;

        Kind(String key) {
            this.key = key;
        }
    }

    public final Kind kind;
    public final ResourceLocation id;
    public final ItemStack stack;
    public final Class<? extends Entity> entityClass;
    public final Potion effect;
    public final Fluid fluid;
    public final Map<Integer, BufferedImage> icons = new LinkedHashMap<>();
    /** 物品：平面动画模型导出的 GIF 字节，按图标尺寸存放。 */
    public final Map<Integer, byte[]> animatedGifs = new LinkedHashMap<>();
    /** 流体：单面静止贴图的动画 GIF 字节（小图标用），按图标尺寸存放。 */
    public final Map<Integer, byte[]> stillAnimatedGifs = new LinkedHashMap<>();
    public String nameZh = "";
    public String nameEn = "";
    public String creativeTab = "未知";
    public String tags = "[]";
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
    public ResourceLocation stillTexture;
    /** 流体：着色（ARGB），-1 表示未知。 */
    public int fluidColor = -1;
    /** 流体：实际使用的图标来源（texture / bucket / 空）。 */
    public String fluidIconSource = "";
    /** 流体：流动贴图（仅记录，图标使用静止贴图），取不到时为 null。 */
    public ResourceLocation flowingTexture;
    /** 流体：旧的平面图标（静止贴图/桶），保留给调用方。 */
    public final Map<Integer, BufferedImage> stillIcons = new LinkedHashMap<>();
    /** 流体：平面图标的来源（texture / bucket / 空）。 */
    public String fluidStillIconSource = "";
    /** 仅由创造栏搜索页发现的候选。经过图标比对才能作为新增变体写出。 */
    public boolean searchVariant;

    private Target(Kind kind, ResourceLocation id, ItemStack stack,
                   Class<? extends Entity> entityClass, Potion effect, Fluid fluid) {
        this.kind = kind;
        this.id = id;
        this.stack = stack;
        this.entityClass = entityClass;
        this.effect = effect;
        this.fluid = fluid;
    }

    public static Target item(ResourceLocation id, ItemStack stack) {
        return new Target(Kind.ITEM, id, stack, null, null, null);
    }

    public static Target entity(ResourceLocation id, Class<? extends Entity> entityClass) {
        return new Target(Kind.ENTITY, id, null, entityClass, null, null);
    }

    public static Target effect(ResourceLocation id, Potion effect) {
        return new Target(Kind.EFFECT, id, null, null, effect, null);
    }

    public static Target fluid(ResourceLocation id, Fluid fluid) {
        return new Target(Kind.FLUID, id, null, null, null, fluid);
    }

    private static final class StoredIcon {
        final boolean animated;
        final BatchIconStore.Bytes bytes;

        StoredIcon(boolean animated, BatchIconStore.Bytes bytes) {
            this.animated = animated;
            this.bytes = bytes;
        }
    }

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
        return icons.containsKey(size) || cached != null && !cached.animated;
    }

    boolean hasAnimation(int size) {
        StoredIcon cached = stored.get(size);
        return animatedGifs.containsKey(size) || cached != null && cached.animated;
    }

    byte[] iconBytes(int size) {
        StoredIcon cached = stored.get(size);
        if (cached != null) return cached.bytes.read();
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

    /** 日志与失败统计的唯一键：低版本元数据变体附在注册名后，避免同名条目互相覆盖。 */
    public String uid() {
        return id.toString() + variantSuffix();
    }

    /**
     * 1.13 取消了元数据，同注册名的变体靠 NBT 区分（药水、附魔书等）。
     * 这里把损伤值或 NBT 哈希拼成后缀，图标文件名与统计键都不会互相覆盖。
     */
    public String variantSuffix() {
        if (stack == null) {
            return "";
        }
        int damage = stack.getDamage();
        if (damage != 0) {
            return "_" + damage;
        }
        if (stack.getTag() != null) {
            return "_" + Integer.toHexString(stack.getTag().toString().hashCode());
        }
        return "";
    }

    public String namespace() {
        return id.getNamespace();
    }
}
