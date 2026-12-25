package io.github.zgxhzhr.meowarchive.exporter.recipe;

import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.I18n;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.RecipeManager;
import net.minecraft.item.crafting.ShapedRecipe;
import net.minecraft.item.crafting.ShapelessRecipe;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * 1.14.4 的配方导出提供方：直接读客户端的 {@link RecipeManager}。
 *
 * <p>只做这一代 API 能支撑的部分——枚举配方、类型、产出、输入。
 * 槽位几何、GUI 底图与文字层要靠助手模组（fork 过的 JEI）绘制布局，
 * 本类只填数据字段，画面字段留给新的提供方实现。
 */
public final class ForgeRecipeExportProvider implements RecipeExportProvider {

    private String namespace = "minecraft";
    private int skipped;

    @Override
    public String id() {
        return "vanilla-recipes";
    }

    @Override
    public String version() {
        return "1";
    }

    @Override
    public boolean isAvailable() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.level != null
                && minecraft.level.getRecipeManager() != null;
    }

    @Override
    public void setNamespace(String value) {
        this.namespace = value == null ? "minecraft" : value;
        this.skipped = 0;
    }

    @Override
    public List<?> enumerate(int limit) {
        Collection<IRecipe<?>> all = Minecraft.getInstance().level.getRecipeManager().getRecipes();
        List<IRecipe<?>> entries = new ArrayList<>(all);
        // 排序只为输出稳定；名字相同的配方靠内容签名区分
        entries.sort(Comparator.comparing(ForgeRecipeExportProvider::typeId)
                .thenComparing(entry -> itemId(entry.getResultItem())));
        if (limit > 0 && entries.size() > limit) {
            return new ArrayList<>(entries.subList(0, limit));
        }
        return entries;
    }

    @Override
    public boolean renderOne(Object entry, RecipeCollector collector) {
        if (!(entry instanceof IRecipe)) {
            return false;
        }
        IRecipe<?> recipe = (IRecipe<?>) entry;
        ItemStack result = recipe.getResultItem();
        String resultId = itemId(result);
        if (resultId.isEmpty() || !namespaceOf(resultId).equals(namespace)) {
            skipped++;
            return false;
        }
        String type = typeId(recipe);

        RecipeRecord record = new RecipeRecord();
        record.type = type;
        record.provider = id();
        record.providerVersion = version();
        if (recipe instanceof ShapelessRecipe) {
            record.shapeless = Boolean.TRUE;
        } else if (recipe instanceof ShapedRecipe) {
            record.shapeless = Boolean.FALSE;
        }

        MachineRef machine = new MachineRef();
        machine.categoryId = type;
        machine.name = type;
        machine.englishName = "";
        machine.namespace = namespaceOf(type);
        machine.modName = "";
        machine.source = MachineRef.sourceOf(namespaceOf(type));
        record.machine = machine;

        RecipeOutput output = new RecipeOutput();
        output.registerName = resultId;
        output.name = displayName(result.getItem());
        output.englishName = "";
        output.count = result.getCount();
        record.outputs.add(output);
        record.targets.add(resultId);

        record.inputs.addAll(inputsOf(recipe));

        // 本条配方没有稳定 id 可取：用「类型 + 内容签名」凑一个，保证归一化时不丢记录
        record.recipeId = type + "#" + RecipeSignature.shortHash(RecipeSignature.of(record));

        collector.accept(record);
        return true;
    }

    @Override
    public int skipped() {
        return skipped;
    }

    /**
     * 逐个槽位展开输入：单候选写具体物品，多候选写 any，空槽不写。
     *
     * <p>不设 {@code slot}：本版本拿不到槽位几何，写 -1 表示未定位（JSON 里省略该字段）。
     */
    private static List<RecipeInput> inputsOf(IRecipe<?> recipe) {
        List<RecipeInput> out = new ArrayList<>();
        NonNullList<Ingredient> ingredients;
        try {
            ingredients = recipe.getIngredients();
        } catch (Throwable t) {
            // 少数自定义配方没实现 getIngredients，直接按"无输入"处理，不中断整次导出
            return out;
        }
        if (ingredients == null) {
            return out;
        }
        for (int i = 0; i < ingredients.size(); i++) {
            Ingredient ingredient = ingredients.get(i);
            if (ingredient == null || ingredient.isEmpty()) {
                continue;
            }
            ItemStack[] stacks = ingredient.getItems();
            List<String> candidates = new ArrayList<>();
            String name = "";
            for (ItemStack stack : stacks) {
                String id = itemId(stack);
                if (id.isEmpty() || candidates.contains(id)) {
                    continue;
                }
                candidates.add(id);
                if (name.isEmpty()) {
                    name = displayName(stack.getItem());
                }
            }
            if (candidates.isEmpty()) {
                continue;
            }
            RecipeInput input = new RecipeInput();
            input.slot = -1;
            input.count = 1;
            if (candidates.size() == 1) {
                input.kind = RecipeInput.KIND_ITEM;
                input.registerName = candidates.get(0);
                input.name = name;
                input.englishName = "";
            } else {
                input.kind = RecipeInput.KIND_ANY;
                input.candidates.addAll(candidates);
            }
            out.add(input);
        }
        return out;
    }

    /** 配方类型 id：按序列化器反查注册名（1.14.4 的 IRecipe 没有稳定的 type 注册表键）。 */
    private static String typeId(IRecipe<?> recipe) {
        ResourceLocation key = ForgeRegistries.RECIPE_SERIALIZERS.getKey(recipe.getSerializer());
        return key == null ? "unknown" : key.toString();
    }

    private static String itemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "";
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return key == null ? "" : key.toString();
    }

    private static String displayName(Item item) {
        try {
            return I18n.get(item.getDescriptionId());
        } catch (Throwable t) {
            return "";
        }
    }

    private static String namespaceOf(String id) {
        int at = id.indexOf(':');
        return at <= 0 ? id : id.substring(0, at);
    }
}
