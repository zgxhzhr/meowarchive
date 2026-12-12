package io.github.zgxhzhr.meowarchive.exporter.platform;

import io.github.zgxhzhr.meowarchive.exporter.platform.services.IPlatformHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.Fluid;
import net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions;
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
                .toList();
    }

    @Override
    public String modName(String modId) {
        return ModList.get().getModContainerById(modId)
                .map(container -> container.getModInfo().getDisplayName())
                .orElse(modId);
    }

    @Override
    public java.util.Map<String, java.util.List<Path>> modSourcePaths() {
        java.util.Map<String, java.util.List<Path>> out = new java.util.LinkedHashMap<>();
        for (IModInfo info : ModList.get().getMods()) {
            try {
                Path path = info.getOwningFile().getFile().getFilePath();
                if (path != null) {
                    out.put(info.getModId(), java.util.List.of(path));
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

    /** Forge 把流体信息挂在 FluidType 上，比原版多一层。 */
    @Override
    public String fluidTranslationKey(Fluid fluid) {
        try {
            return fluid.getFluidType().getDescriptionId();
        } catch (Throwable e) {
            return "";
        }
    }

    @Override
    public ResourceLocation fluidStillTexture(Fluid fluid) {
        try {
            return IClientFluidTypeExtensions.of(fluid).getStillTexture();
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    public ResourceLocation fluidFlowingTexture(Fluid fluid) {
        try {
            return IClientFluidTypeExtensions.of(fluid).getFlowingTexture();
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    public int fluidTint(Fluid fluid) {
        try {
            return IClientFluidTypeExtensions.of(fluid).getTintColor();
        } catch (Throwable e) {
            return -1;
        }
    }

    /**
     * 流体变体：药水这类"同一流体 + 不同 NBT"的流体，按注册表里的药水各展开一条。
     * 通过反射调用模组的静态工厂，编译期不依赖 Create；探测失败返回空列表。
     */
    @Override
    public java.util.List<Object[]> fluidVariants(Fluid fluid) {
        try {
            var id = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(fluid);
            if (!"potion".equals(id.getPath())) {
                return java.util.List.of();
            }
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                    "FVARIANT|start|{}", id);
            Class<?> handler = Class.forName(
                    "com.simibubi.create.content.fluids.potion.PotionFluidHandler");
            var method = handler.getMethod("getFluidFromPotionItem",
                    net.minecraft.world.item.ItemStack.class);
            java.util.List<Object[]> out = new java.util.ArrayList<>();
            for (net.minecraft.world.item.alchemy.Potion potion
                    : net.minecraft.core.registries.BuiltInRegistries.POTION) {
                var potionId = net.minecraft.core.registries.BuiltInRegistries.POTION.getKey(potion);
                if (potionId == null) {
                    continue;
                }
                var stack = net.minecraft.world.item.alchemy.PotionUtils.setPotion(
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.POTION),
                        potion);
                Object fluidStack = method.invoke(null, stack);
                if (fluidStack == null) {
                    continue;
                }
                // 1.20.x 没有数据组件，变体就是药水 NBT
                String variant = "{Potion:\"" + potionId + "\"}";
                out.add(new Object[]{variant,
                        net.minecraft.world.item.alchemy.PotionUtils.getColor(potion), fluidStack});
            }
            return out;
        } catch (Throwable t) {
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                    "FVARIANT|失败|{}", t.toString());
            return java.util.List.of();
        }
    }
}
