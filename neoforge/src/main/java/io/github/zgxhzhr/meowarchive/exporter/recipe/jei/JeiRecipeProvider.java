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
                    RecipeRecord record = build(category, recipe, layout);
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
                               IRecipeLayoutDrawable<?> layout) {
        RecipeRecord record = new RecipeRecord();
        record.provider = id();
        record.providerVersion = version();
        record.displayedBy = "jei";


        RecipeExportRenderer.Rendered clean = RecipeExportRenderer.render(layout, true);
        if (imageSink != null) {
            String key = imageSink.apply(clean.image());
            if (key != null && !key.isBlank()) {
                record.background = key;
            }
        }
        int i = 0;
        for (RecipeExportSupport.SlotBounds slot : clean.slots()) {
            record.slots.add(new RecipeSlot(
                    i == 0 ? RecipeSlot.ROLE_OUTPUT : RecipeSlot.ROLE_INPUT,
                    i, slot.x(), slot.y(), slot.width(), slot.height()));
            i++;
        }
        // 输入/输出暂时取布局里的物品堆叠；更细的分组留待后续按类别补
        layout.getRecipeSlotsView().getSlotViews().forEach(view -> {
            Optional<ItemStack> stack = view.getDisplayedItemStack();
            if (stack.isEmpty() || stack.get().isEmpty()) {
                return;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.get().getItem()).toString();
            boolean output = view.getRole() == mezz.jei.api.recipe.RecipeIngredientRole.OUTPUT;
            if (output) {
                RecipeOutput out = new RecipeOutput();
                out.registerName = id;
                out.name = stack.get().getHoverName().getString();
                out.count = stack.get().getCount();
                record.outputs.add(out);
            } else {
                RecipeInput input = new RecipeInput();
                input.registerName = id;
                input.name = stack.get().getHoverName().getString();
                input.count = stack.get().getCount();
                record.inputs.add(input);
            }
        });
        // 稳定 id：基于内容签名而不是对象 hashCode（后者跨运行会变）
        StringBuilder sig = new StringBuilder();
        record.inputs.forEach(in -> sig.append("i:").append(in.registerName).append(';'));
        record.outputs.forEach(out -> sig.append("o:").append(out.registerName).append(';'));
        record.recipeId = category.getRecipeType().getUid() + "#"
                + io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes
                        .sha256Hex(sig.toString()).substring(0, 8);
        if (!keep(record)) {
            return null;
        }
        return record;
    }

    private boolean matches(String id) {
        return namespace.isBlank() || (id != null && id.startsWith(namespace + ":"));
    }

    /**
     * 规则：产出物必须命中目标命名空间才导出；没有产出物的配方一律不导出
     * （它们无法满足"产出物含有目标模组物品"这条判据）。
     */
    private boolean keep(RecipeRecord record) {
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
}



