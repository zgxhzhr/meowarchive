package io.github.zgxhzhr.meowarchive.exporter.recipe;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条配方的完整记录。字段与 docs/recipe-export.md §4.2 一一对应。
 *
 * <p>这里是纯数据袋：枚举层负责填内容，捕获层负责补 slots/texts/背景，
 * 写出层负责序列化。三层之间不传 Minecraft 类型。
 */
public final class RecipeRecord {
    /** 本条配方命中的目标模组物品；同一物品出现在多行是正常的。 */
    public final List<String> targets = new ArrayList<>();

    /** 优先 {@code RecipeHolder.id()}；取不到时才用槽位哈希。 */
    public String recipeId = "";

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

    /** 完整配方图（含物品与箭头）的资产键。 */
    public String preview;

    public boolean hidden;

    /** {@code jei} / {@code rei} / {@code none}。 */
    public String displayedBy = "none";

    /** 同一配方被多个类别收录时，除主类别外的其余类别 id。 */
    public final List<String> alsoDisplayedBy = new ArrayList<>();

    public String provider = "";
    public String providerVersion = "";
}

