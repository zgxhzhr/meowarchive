package io.github.zgxhzhr.meowarchive.exporter.platform.services;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.material.Fluid;

import java.nio.file.Path;
import java.util.List;

/**
 * 各加载器的差异点。common 只依赖这个接口，具体实现由各平台模块通过 ServiceLoader 提供。
 */
public interface IPlatformHelper {

    /** 游戏根目录（客户端为 .minecraft 或开发环境的 run 目录）。 */
    Path gameDir();

    /** 配置目录。 */
    Path configDir();

    /** 可选的客户端极光群系白名单。未声明时不推测。 */
    default boolean auroraEnabled(String namespace, String biome) { return false; }

    /** 已加载的模组 id 列表。 */
    List<String> loadedModIds();

    /** 模组显示名；取不到时返回 id。 */
    String modName(String modId);

    /**
     * 已加载模组的源文件（modId → jar 或目录根路径），用于按
     * assets/&lt;ns&gt;、data/&lt;ns&gt; 反查命名空间归属；实现方拿不到时返回空表。
     */
    default java.util.Map<String, java.util.List<Path>> modSourcePaths() {
        return java.util.Map.of();
    }

    /** 是否开发环境。 */
    default boolean isDevelopmentEnvironment() {
        return false;
    }

    /** 当前加载器名称：fabric / forge / neoforge；未知返回 unknown。 */
    default String loaderName() {
        return "unknown";
    }

    /** 流体的本地化键（NeoForge 为 fluid_type.&lt;ns&gt;.&lt;path&gt;）；取不到返回空串。 */
    default String fluidTranslationKey(Fluid fluid) {
        return "";
    }

    /** 流体静止贴图；取不到返回 null。 */
    default Identifier fluidStillTexture(Fluid fluid) {
        return textureOf(fluidModel(fluid), true);
    }

    /** 流体流动贴图（主图标用）；取不到返回 null。 */
    default Identifier fluidFlowingTexture(Fluid fluid) {
        return textureOf(fluidModel(fluid), false);
    }

    /**
     * 流体的变体描述（如药水的各种 potion_contents）。
     * 每个元素为 {@code Object[]{String variantSnbt, Integer tint, Object fluidStack}}。
     * 默认无变体；平台实现按需返回。
     */
    default java.util.List<Object[]> fluidVariants(Fluid fluid) {
        return java.util.List.of();
    }

    /** 流体着色（ARGB）；未知返回 -1。 */
    default int fluidTint(Fluid fluid) {
        try {
            FluidModel model = fluidModel(fluid);
            if (model == null || model.tintSource() == null) {
                return -1;
            }
            return model.tintSource().color(fluid.defaultFluidState().createLegacyBlock());
        } catch (Throwable e) {
            return -1;
        }
    }

    /** 26.x 起流体贴图改挂到原版流体模型上，直接从 FluidStateModelSet 取。 */
    private static FluidModel fluidModel(Fluid fluid) {
        try {
            return Minecraft.getInstance().getModelManager().getFluidStateModelSet()
                    .get(fluid.defaultFluidState());
        } catch (Throwable e) {
            return null;
        }
    }

    private static Identifier textureOf(FluidModel model, boolean still) {
        try {
            if (model == null) {
                return null;
            }
            Material.Baked material = still ? model.stillMaterial() : model.flowingMaterial();
            if (material == null) {
                return null;
            }
            TextureAtlasSprite sprite = material.sprite();
            if (sprite == null || sprite.contents() == null) {
                return null;
            }
            return sprite.contents().name();
        } catch (Throwable e) {
            return null;
        }
    }
}
