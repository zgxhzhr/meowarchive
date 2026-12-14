package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fluids.Fluid;

import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.Locale;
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
    /** 原始注册键（保留大小写）。低版本 ResourceLocation 会把 domain 转小写，
     *  直接用 id.toString() 写 registerName 会让 TConstruct 这类大写 modid 的
     *  物品 id 与游戏注册表不一致，导致 /give 找不到。默认回退到 id.toString()。 */
    public String idKey;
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
    /** 流体：同流体的桶物品，取不到时为 null。 */
    public ItemStack bucket;
    /** 流体：静止贴图，取不到时为 null。 */
    public ResourceLocation stillTexture;
    /** 流体：着色（ARGB），-1 表示未知。 */
    public int fluidColor = -1;
    /** 流体：实际使用的图标来源（flowing / texture / bucket / 空）。 */
    public String fluidIconSource = "";
    /** 流体：流动贴图（主图标纹理），取不到时为 null。 */
    public ResourceLocation flowingTexture;
    /** 流体：旧的平面图标（静止贴图/桶），保留给调用方。 */
    public final Map<Integer, BufferedImage> stillIcons = new LinkedHashMap<>();
    /** 流体：平面图标的来源（texture / bucket / 空）。 */
    public String fluidStillIconSource = "";

    private Target(Kind kind, ResourceLocation id, ItemStack stack,
                   Class<? extends Entity> entityClass, Potion effect, Fluid fluid) {
        this.kind = kind;
        this.id = id;
        this.idKey = id == null ? "" : id.toString();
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

    public String path() {
        return id.getResourcePath();
    }

    /** 原始注册名（保留大小写）；idKey 缺失时回退 id.toString()。
     *  ArchiveWriter 与 PreviewWriter 统一走这里，避免一处改了另一处漏改。 */
    public String registerName() {
        if (idKey != null && !idKey.isEmpty()) {
            return idKey;
        }
        return id == null ? "" : id.toString();
    }

    /** 日志与失败统计的唯一键：低版本元数据变体附在注册名后，避免同名条目互相覆盖。 */
    public String uid() {
        String base = registerName();
        return stack != null && stack.getItemDamage() != 0
                ? base + "#" + stack.getItemDamage()
                : base;
    }

    /** 规范化为小写 domain：1.7.10/1.8.9 流体/实体 id 可能保留大写 modid
     * （如 TConstruct），而物品被 ResourceLocation 转成小写（tconstruct）。
     * 不统一大小写会导致同 mod 的不同 kind 被分到不同命名空间：
     * 在 Windows（不区分大小写）上 preview.html 互相覆盖、Linux 上拆成两个目录。 */
    public String namespace() {
        String domain = id == null ? "" : id.getResourceDomain();
        return domain == null ? "" : domain.toLowerCase(Locale.ROOT);
    }
}
