package io.github.zgxhzhr.meowarchive.exporter.recipe;

/**
 * 全局的配方枚举端注册表。
 *
 * <p>平台模块在启动时把注册好的 {@link RecipeProviders} 放进来，界面与导出流程
 * 都从这里读——这样 common 层的界面不需要反向依赖平台模块。
 */
public final class RecipeProvidersAccess {
    private static RecipeProviders providers = new RecipeProviders();

    private RecipeProvidersAccess() {
    }

    public static void set(RecipeProviders value) {
        providers = value == null ? new RecipeProviders() : value;
    }

    public static RecipeProviders get() {
        return providers;
    }
}
