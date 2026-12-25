package io.github.zgxhzhr.meowarchive.exporter.platform;

import io.github.zgxhzhr.meowarchive.exporter.platform.services.IPlatformHelper;
import io.github.zgxhzhr.meowarchive.exporter.world.TerrainDimension;
import io.github.zgxhzhr.meowarchive.exporter.world.VoidDimension;
import net.minecraft.fluid.Fluid;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.minecraft.world.server.ServerWorld;
import net.minecraftforge.fml.ModList;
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

    /** 模组 jar 路径：ModList 按 modId 取文件信息，取不到就跳过。 */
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
    public String loaderName() {
        return "forge";
    }

    /** 1.14.4 的流体信息挂在 FluidAttributes 上。 */
    @Override
    public String fluidTranslationKey(Fluid fluid) {
        try {
            return fluid.getAttributes().getTranslationKey();
        } catch (Throwable e) {
            return "";
        }
    }

    @Override
    public ResourceLocation fluidStillTexture(Fluid fluid) {
        try {
            return fluid.getAttributes().getStillTexture();
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    public ResourceLocation fluidFlowingTexture(Fluid fluid) {
        try {
            return fluid.getAttributes().getFlowingTexture();
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    public int fluidTint(Fluid fluid) {
        try {
            return fluid.getAttributes().getColor();
        } catch (Throwable e) {
            return -1;
        }
    }

    /** Forge 侧用 ModDimension 自建虚空拍照维度。 */
    @Override
    public ServerWorld voidLevel(MinecraftServer server) {
        World world = VoidDimension.level(server);
        return world instanceof ServerWorld ? (ServerWorld) world : null;
    }

    @Override
    public boolean isVoidLevel(World level) {
        return VoidDimension.isVoidLevel(level);
    }

    /** 群系地形采样维度：固定默认主世界生成器。 */
    @Override
    public ServerWorld terrainLevel(MinecraftServer server) {
        return TerrainDimension.level(server);
    }
}
