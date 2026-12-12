package io.github.zgxhzhr.meowarchive.exporter.platform;

import io.github.zgxhzhr.meowarchive.exporter.platform.services.IPlatformHelper;
import net.minecraft.fluid.Fluid;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fluids.FluidAttributes;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.forgespi.language.IModInfo;

import java.nio.file.Path;
import java.util.List;

public class ForgePlatformHelper implements IPlatformHelper {

    @Override
    public Path gameDir() {
        return FMLPaths.GAMEDIR.get();
    }

    @Override
    public Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    @Override
    public List<String> loadedModIds() {
        return ModList.get().getMods().stream()
                .map(IModInfo::getModId)
                .collect(java.util.stream.Collectors.toList());
    }

    @Override
    public String modName(String modId) {
        return ModList.get().getModContainerById(modId)
                .map(container -> container.getModInfo().getDisplayName())
                .orElse(modId);
    }

    /** 模组 jar 路径：1.16.5 的 ModList 按 modId 取文件信息，取不到就跳过。 */
    @Override
    public java.util.Map<String, java.util.List<Path>> modSourcePaths() {
        java.util.Map<String, java.util.List<Path>> out = new java.util.LinkedHashMap<>();
        for (IModInfo info : ModList.get().getMods()) {
            try {
                Path path = ModList.get().getModFileById(info.getModId()).getFile().getFilePath();
                if (path != null) {
                    out.put(info.getModId(), java.util.Collections.singletonList(path));
                }
            } catch (Throwable ignored) {
                // 个别模组拿不到源文件路径，跳过
            }
        }
        return out;
    }

    @Override
    public boolean isDevelopmentEnvironment() {
        return !FMLLoader.isProduction();
    }

    @Override
    public String loaderName() {
        return "forge";
    }

    /** 1.16.5 Forge 把流体信息挂在 FluidAttributes 上。 */
    @Override
    public String fluidTranslationKey(Fluid fluid) {
        try {
            FluidAttributes attributes = fluid.getAttributes();
            return attributes == null ? "" : attributes.getTranslationKey();
        } catch (Throwable e) {
            return "";
        }
    }

    @Override
    public ResourceLocation fluidStillTexture(Fluid fluid) {
        try {
            FluidAttributes attributes = fluid.getAttributes();
            return attributes == null ? null : attributes.getStillTexture();
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    public ResourceLocation fluidFlowingTexture(Fluid fluid) {
        try {
            FluidAttributes attributes = fluid.getAttributes();
            return attributes == null ? null : attributes.getFlowingTexture();
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    public int fluidTint(Fluid fluid) {
        try {
            FluidAttributes attributes = fluid.getAttributes();
            if (attributes == null) {
                return -1;
            }
            int color = attributes.getColor();
            if (color < 0) {
                return -1;
            }
            // 部分实现只返回 RGB，补齐不透明 alpha
            return (color & 0xFF000000) == 0 ? color | 0xFF000000 : color;
        } catch (Throwable e) {
            return -1;
        }
    }
}
