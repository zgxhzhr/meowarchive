package io.github.zgxhzhr.meowarchive.exporter.recipe;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条配方的完整记录。字段与 docs/recipe-export.md §4.2 一一对应。
 *
 * <p>这里是纯数据袋：枚举层负责填内容，捕获层负责补 slots/texts/背景，
 * 写出层负责序列化。三层之间不传 Minecraft 类型。
 *
 * <p>1.16.5 没有数据组件、加载条件、弹药等概念，{@code conditions}/{@code ammo}/
 * {@code keepHeldItem}/{@code raw} 等字段照样保留（写出层与预览页不用改），
 * 只是没有任何代码去填充，保持默认值。
 */
public final class RecipeRecord {
    /** 本条配方命中的目标模组物品；同一物品出现在多行是正常的。 */
    public final List<String> targets = new ArrayList<>();

    /** 优先取配方 id；取不到时才用槽位哈希。 */
    public String recipeId = "";

    /** 配方类型唯一 id（如 minecraft:crafting_shaped）；取不到数据包 type 时退化成类别 uid。 */
    public String type;

    /** 有序/无序。{@code null} 表示不适用或无法判定，写出时省略整个字段。 */
    public Boolean shapeless;

    /** 无类别时为 {@code null}，写出时省略整个字段。 */
    public MachineRef machine;

    public final List<RecipeOutput> outputs = new ArrayList<>();
    public final List<RecipeInput> inputs = new ArrayList<>();
    public final List<RecipeSlot> slots = new ArrayList<>();
    public final List<RecipeText> texts = new ArrayList<>();

    /** 干净背景（不含物品）的资产键；{@code null} 表示没有画面。 */
    public String background;

    /** 所属 GUI 的语义 id；设置后配方不再重复携带 slots 几何。 */
    public String gui;

    /** 完整配方图（含物品与箭头）的资产键。 */
    public String preview;

    /** 文字图层资产键：像素级还原游戏字体，仅供预览页叠加，不写进 JSON。 */
    public String textsLayer;

    /** 底图动图（GIF）资产键：类别本身有动画时才有。 */
    public String backgroundAnim;
    /** 动图帧数。 */
    public int backgroundFrames;

    public boolean hidden;

    /** {@code jei} / {@code rei} / {@code none}。 */
    public String displayedBy = "none";

    /** 同一配方被多个类别收录时，除主类别外的其余类别 id。 */
    public final List<String> alsoDisplayedBy = new ArrayList<>();

    /** 配方原文 JSON，字段覆盖以此为准（1.16.5 不填充）。 */
    public com.google.gson.JsonObject raw;
    /** 加工时间（ticks）；0 表示不适用。 */
    public int processingTime;
    /** 熔炉类烹饪时间（ticks）。 */
    public int cookingTime;
    /** 经验值（熔炉类）。 */
    public float experience;
    /** 配方分组。 */
    public String group = "";
    /** 配方子分类（building/misc 等）。 */
    public String category = "";
    /** 加载条件原文（1.16.5 不填充）。 */
    public final List<String> conditions = new ArrayList<>();
    /** 有序配方排布：pattern 行 + key 映射。 */
    public List<String> pattern;
    public java.util.Map<String, List<String>> keyMap;
    public boolean keepHeldItem;
    public final List<String> ammo = new ArrayList<>();
    /** 是否触发过这些扩展字段（用于省略空字段）。 */
    public boolean hasExtras;

    public String provider = "";
    public String providerVersion = "";
}
