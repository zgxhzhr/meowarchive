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
                .toList();
    }

    @Override
    public String modName(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(ModContainer::getMetadata)
                .map(metadata -> metadata.getName())
                .orElse(modId);
    }

    @Override
    public java.util.Map<String, java.util.List<Path>> modSourcePaths() {
        java.util.Map<String, java.util.List<Path>> out = new java.util.LinkedHashMap<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            out.put(mod.getMetadata().getId(), mod.getRootPaths());
        }
        return out;
    }

    @Override
    public boolean isDevelopmentEnvironment() {
        return FabricLoader.getInstance().isDevelopmentEnvironment();
    }

    @Override
    public String loaderName() {
        return "fabric";
    }

    @Override
    public String fluidTranslationKey(Fluid fluid) {
        try {
            // 1.17.1 的 Fabric 流体渲染接口不暴露翻译键，交给公共扫描逻辑去猜
            return "";
        } catch (Throwable t) {
            return "";
        }
    }

    @Override
    public ResourceLocation fluidStillTexture(Fluid fluid) {
        try {
            TextureAtlasSprite[] sprites = sprites(fluid);
            return sprites == null || sprites.length == 0 || sprites[0] == null
                    ? null : sprites[0].getName();
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public ResourceLocation fluidFlowingTexture(Fluid fluid) {
        try {
            TextureAtlasSprite[] sprites = sprites(fluid);
            return sprites == null || sprites.length < 2 || sprites[1] == null
                    ? null : sprites[1].getName();
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public int fluidTint(Fluid fluid) {
        try {
            FluidRenderHandler handler = FluidRenderHandlerRegistry.INSTANCE.get(fluid);
            return handler == null ? -1 : handler.getFluidColor(null, null, fluid.defaultFluidState());
        } catch (Throwable t) {
            return -1;
        }
    }

    private static TextureAtlasSprite[] sprites(Fluid fluid) {
        FluidRenderHandler handler = FluidRenderHandlerRegistry.INSTANCE.get(fluid);
        return handler == null ? null : handler.getFluidSprites(null, null, fluid.defaultFluidState());
    }
}
