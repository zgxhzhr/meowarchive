package io.github.zgxhzhr.meowarchive.exporter.recipe.rei;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeInput;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeOutput;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeRecord;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeFilter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeProvider;
import me.shedaniel.rei.impl.client.export.RecipeBatchExporter;
import me.shedaniel.rei.impl.client.gui.RecipeDisplayExporter;
import net.neoforged.fml.ModList;

/**
 * REI 侧的配方枚举端。
 *
 * <p>与 JEI 实现不同，这里不需要自己重放绘制：REI 的 fork 里已经有
 * {@link RecipeBatchExporter}，它会遍历 {@code DisplayRegistry}、离屏渲染每条配方，
 * 并把「干净底图 + 槽位矩形」回调出来。本类负责把它们翻译成 common 层的
 * {@code RecipeRecord}。
 *
 * <p>本文件只依赖 fork 暴露的公开入口（`impl.client.export.*`），不碰 REI 内部状态，
 * 这样 fork 升级时改动面最小。
 */
public final class ReiRecipeProvider implements RecipeProvider {

    public static final String MOD_ID = "roughlyenoughitems";

    /** 由编排层注入：把渲染出的图存进资产表，返回资产键。 */
    private java.util.function.BiFunction<com.mojang.blaze3d.platform.NativeImage, String, String> imageSink;

    /** 单次导出上限，-1 表示不限制（验证阶段用）。 */
    private int limit = -1;

    /** 只保留"产出物属于该命名空间"的配方；空串表示不过滤。 */
    private String namespace = "";

    public void setNamespace(String namespace) {
        this.namespace = namespace == null ? "" : namespace;
    }

    public void setLimit(int limit) {
        this.limit = limit;
    }

    public void setImageSink(java.util.function.BiFunction<com.mojang.blaze3d.platform.NativeImage, String, String> sink) {
        this.imageSink = sink;
    }

    @Override
    public String id() {
        return "rei";
    }

    @Override
    public String version() {
        return ModList.get().getModContainerById(MOD_ID)
                .map(container -> container.getModInfo().getVersion().toString())
                .orElse("");
    }

    @Override
    public boolean isAvailable() {
        if (!ModList.get().isLoaded(MOD_ID)) {
            return false;
        }
        try {
            // 触碰一下 fork 才有的类：装的是原版 REI 时这里会抛 NoClassDefFoundError，
            // 从而安全地判定为不可用，而不是让整个导出崩掉。
            Class.forName("me.shedaniel.rei.impl.client.export.RecipeBatchExporter");
            return true;
        } catch (Throwable t) {
            ExporterLog.LOG.warn("REI 未提供导出接口（需要 MeowArchive 的 REI fork）: {}", t.toString());
            return false;
        }
    }

    @Override
    public void collect(RecipeFilter filter, RecipeCollector collector) {
        // TODO(下一轮): Display → RecipeRecord 的字段映射
        //  - 输入/输出取 display.getInputEntries()/getOutputEntries()，保留分组语义
        //  - 槽位与图片来自 RecipeBatchExporter 的回调
        int[] seq = {0};
        RecipeBatchExporter.exportAll(null, true, limit, exported -> {
            try {
                RecipeRecord record = new RecipeRecord();
                record.provider = id();
                record.providerVersion = version();
                record.displayedBy = "rei";
                record.recipeId = exported.display().getDisplayLocation()
                        .map(net.minecraft.resources.ResourceLocation::toString)
                        .orElse(exported.categoryId().toString() + "#" + seq[0]);
                if (imageSink != null) {
                    String key = imageSink.apply(exported.rendered().image(), record.recipeId);
                    if (key != null && !key.isBlank()) {
                        record.background = key;
                    }
                }
                mapEntries(exported.display().getInputEntries(), record.inputs, null);
                mapEntries(exported.display().getOutputEntries(), null, record.outputs);

                // 槽位矩形来自渲染期采集，与图片同源；REI 按"输入在前、输出在后"绘制，
                // 所以前 inputs.size() 个归 INPUT，其余归 OUTPUT。
                var slots = exported.rendered().slots();
                int inputCount = record.inputs.size();
                for (int i = 0; i < slots.size(); i++) {
                    var slot = slots.get(i);
                    String role = i < inputCount
                            ? io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeSlot.ROLE_INPUT
                            : io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeSlot.ROLE_OUTPUT;
                    record.slots.add(new io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeSlot(
                            role, i, slot.x(), slot.y(), slot.width(), slot.height()));
                }
                if (!keep(record)) {
                    return;
                }
                collector.accept(record);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("REI 单条配方映射失败: {}", t.toString());
            } finally {
                exported.rendered().image().close();
            }
            seq[0]++;
        });
    }

    /** 产出物命中目标命名空间才保留；没有产出物时退回看 recipeId。 */
    private boolean keep(RecipeRecord record) {
        if (namespace.isBlank()) {
            return true;
        }
        String prefix = namespace + ":";
        for (RecipeOutput output : record.outputs) {
            if (output.registerName != null && output.registerName.startsWith(prefix)) {
                return true;
            }
        }
        for (RecipeInput input : record.inputs) {
            if (input.registerName != null && input.registerName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * REI 的 {@code EntryIngredient} 是"一个槽位的所有候选"，正好对应我们的
     * {@code RecipeInput.kind = any}（多候选）或单个物品。
     */
    private void mapEntries(java.util.List<me.shedaniel.rei.api.common.entry.EntryIngredient> source,
                            java.util.List<RecipeInput> inputs,
                            java.util.List<RecipeOutput> outputs) {
        for (me.shedaniel.rei.api.common.entry.EntryIngredient group : source) {
            java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
            for (me.shedaniel.rei.api.common.entry.EntryStack<?> stack : group) {
                if (stack.getValue() instanceof net.minecraft.world.item.ItemStack item && !item.isEmpty()) {
                    ids.add(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item.getItem()).toString());
                }
            }
            if (ids.isEmpty()) {
                continue;
            }
            String first = ids.iterator().next();
            if (outputs != null) {
                RecipeOutput output = new RecipeOutput();
                output.registerName = first;
                output.name = first;
                output.count = 1;
                outputs.add(output);
            } else if (inputs != null) {
                RecipeInput input = new RecipeInput();
                input.registerName = first;
                input.name = first;
                input.count = 1;
                if (ids.size() > 1) {
                    input.kind = RecipeInput.KIND_ANY;
                    input.candidates.addAll(ids);
                }
                inputs.add(input);
            }
        }
    }
}








