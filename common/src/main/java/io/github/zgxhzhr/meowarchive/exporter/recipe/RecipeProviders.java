package io.github.zgxhzhr.meowarchive.exporter.recipe;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 已注册的配方枚举端，以及"此刻该用哪个"。
 *
 * <p>这就是「不装 JEI/REI 就隐藏配方导出入口」的判断依据：{@link #available()} 为
 * false 时，界面不出现配方导出选项，自动化侧按 preflight 失败处理（退出码 4）。
 * 本类不引用任何助手模组类型，注册由平台模块在启动时完成。
 */
public final class RecipeProviders {
    private final List<RecipeProvider> all = new ArrayList<>();
    /** 都可用时的优先顺序，{@code jei} 在前。 */
    private final List<String> priority = List.of("jei", "rei");

    public void register(RecipeProvider provider) {
        if (provider != null) {
            all.add(provider);
        }
    }

    public void clear() {
        all.clear();
    }

    public List<RecipeProvider> all() {
        return List.copyOf(all);
    }

    /** 当前环境里真正能用的那些。 */
    public List<RecipeProvider> usable() {
        List<RecipeProvider> usable = new ArrayList<>();
        for (RecipeProvider provider : all) {
            if (provider.isAvailable()) {
                usable.add(provider);
            }
        }
        return usable;
    }

    /** 没装任何助手模组时为 false —— 界面据此隐藏入口。 */
    public boolean available() {
        return !usable().isEmpty();
    }

    /** 按优先级取一个；都不可用返回空。 */
    public Optional<RecipeProvider> active() {
        List<RecipeProvider> usable = usable();
        for (String id : priority) {
            for (RecipeProvider provider : usable) {
                if (id.equals(provider.id())) {
                    return Optional.of(provider);
                }
            }
        }
        return usable.stream().findFirst();
    }
}
