package io.github.zgxhzhr.meowarchive.exporter.platform;

import io.github.zgxhzhr.meowarchive.exporter.platform.services.IPlatformHelper;
import net.fabricmc.fabric.api.client.render.fluid.v1.FluidRenderHandler;
import net.fabricmc.fabric.api.client.render.fluid.v1.FluidRenderHandlerRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.Fluid;

import java.nio.file.Path;
import java.util.List;

public class FabricPlatformHelper implements IPlatformHelper {

    @Override
    public Path gameDir() {
        return FabricLoader.getInstance().getGameDir();
    }

    @Override
    public Path configDir() {
        return FabricLoader.getInstance().getConfigDir();
    }

    @Override
    public List<String> loadedModIds() {
        return FabricLoader.getInstance().getAllMods().stream()
                .map(mod -> mod.getMetadata().getId())
                .collect(java.util.stream.Collectors.toList());
    }

    @Override
    public String modName(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(ModContainer::getMetadata)
                .map(metadata -> metadata.getName())
                .orElse(modId);
    }

    /** 模组 jar / 目录根路径：Origin 与 getRootPaths 各版本都在，取不到就跳过。 */
    @Override
    public java.util.Map<String, java.util.List<Path>> modSourcePaths() {
        java.util.Map<String, java.util.List<Path>> out = new java.util.LinkedHashMap<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            out.put(mod.getMetadata().getId(), sourcePaths(mod));
        }
        return out;
    }

    /**
     * 模组的真实源文件路径。
     *
     * <p>{@code getRootPaths()} 对 jar 模组返回的是 jar 内部文件系统的根目录 {@code /}，
     * 每个模组拿到的绝对路径都一样，按它归并会把所有模组并成一个，所以优先取
     * {@code getOrigin().getPaths()}（真实 jar 文件），旧版加载器没有该接口时再退回。
     */
    private static java.util.List<Path> sourcePaths(ModContainer mod) {
        try {
            Object origin = mod.getClass().getMethod("getOrigin").invoke(mod);
            Object paths = origin.getClass().getMethod("getPaths").invoke(origin);
            if (paths instanceof java.util.List) {
                java.util.List<?> list = (java.util.List<?>) paths;
                java.util.List<Path> real = new java.util.ArrayList<Path>();
                for (Object item : list) {
                    if (item instanceof Path) {
                        real.add((Path) item);
                    }
                }
                if (!real.isEmpty()) {
                    return real;
                }
            }
        } catch (Throwable ignored) {
            // 旧版 Fabric Loader 没有 origin API
        }
        try {
            return mod.getRootPaths();
        } catch (Throwable t) {
            return java.util.Collections.emptyList();
        }
    }

    @Override
    public boolean isDevelopmentEnvironment() {
        return FabricLoader.getInstance().isDevelopmentEnvironment();
    }

    @Override
    public String loaderName() {
        return "fabric";
    }

    /**
     * Fabric 没有流体翻译键接口，交由 RegistryScanner 按 fluid / block / 桶物品的候选键猜测。
     */
    @Override
    public String fluidTranslationKey(Fluid fluid) {
        return "";
    }

    @Override
    public ResourceLocation fluidStillTexture(Fluid fluid) {
        return spriteName(fluid, 0);
    }

    @Override
    public ResourceLocation fluidFlowingTexture(Fluid fluid) {
        return spriteName(fluid, 1);
    }

    /** FluidRenderHandler 只暴露贴图集精灵，从精灵名还原纹理 id。 */
    private static ResourceLocation spriteName(Fluid fluid, int index) {
        try {
            FluidRenderHandler handler = FluidRenderHandlerRegistry.INSTANCE.get(fluid);
            if (handler == null) {
                return null;
            }
            TextureAtlasSprite[] sprites = handler.getFluidSprites(null, null, fluid.defaultFluidState());
            if (sprites == null || sprites.length <= index || sprites[index] == null) {
                return null;
            }
            return sprites[index].getName();
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    public int fluidTint(Fluid fluid) {
        try {
            FluidRenderHandler handler = FluidRenderHandlerRegistry.INSTANCE.get(fluid);
            if (handler == null) {
                return -1;
            }
            int color = handler.getFluidColor(null, null, fluid.defaultFluidState());
            if (color < 0) {
                return -1;
            }
            // 部分处理器（如原版水）只返回 RGB，补齐不透明 alpha
            return (color & 0xFF000000) == 0 ? color | 0xFF000000 : color;
        } catch (Throwable e) {
            return -1;
        }
    }

    /** Fabric 侧 1.14/1.15 没有统一的模组维度注册体系，不提供维度导出入口。 */
    @Override
    public boolean supportsDimensionExport() {
        return false;
    }
}
