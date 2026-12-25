package io.github.zgxhzhr.meowarchive.exporter.platform;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.services.IPlatformHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.Fluid;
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
        try {
            for (net.minecraftforge.forgespi.language.IModFileInfo file : ModList.get().getModFiles()) {
                Path path = file.getFile().getFilePath();
                if (path == null) {
                    continue;
                }
                for (IModInfo mod : file.getMods()) {
                    out.put(mod.getModId(), java.util.List.of(path));
                }
            }
        } catch (Throwable e) {
            ExporterLog.LOG.warn("读取模组源文件失败: {}", e.toString());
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

    /** Forge 1.18 的流体信息挂在 FluidAttributes 上。 */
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
            return attributes == null ? -1 : attributes.getColor();
        } catch (Throwable e) {
            return -1;
        }
    }

    /**
     * 流体变体：1.18 没有数据组件，能枚举的只有模组自己提供的"药水流体"。
     * 这里按反射探测 Create 的药水流体工厂，逐个药水类型展开一条；探测不到就返回空列表，
     * 不伪造变体。变体标识用该版本的药水注册名（没有组件 SNBT 可用）。
     */
    @Override
    public java.util.List<Object[]> fluidVariants(Fluid fluid) {
        try {
            ResourceLocation id = net.minecraft.core.Registry.FLUID.getKey(fluid);
            if (id == null || !"potion".equals(id.getPath())) {
                return java.util.List.of();
            }
            ExporterLog.LOG.info("FVARIANT|start|{}", id);
            Class<?> handler = Class.forName(
                    "com.simibubi.create.content.fluids.potion.PotionFluidHandler");
            java.lang.reflect.Method factory = null;
            for (String name : new String[]{"getPotionFluid", "getFluidFromPotionItem"}) {
                try {
                    factory = handler.getMethod(name, net.minecraft.world.item.ItemStack.class);
                    break;
                } catch (NoSuchMethodException ignored) {
                    // 试下一个候选方法名
                }
            }
            if (factory == null) {
                ExporterLog.LOG.info("FVARIANT|无可用工厂|{}", id);
                return java.util.List.of();
            }
            java.util.List<Object[]> out = new java.util.ArrayList<>();
            for (net.minecraft.world.item.alchemy.Potion potion
                    : net.minecraftforge.registries.ForgeRegistries.POTIONS) {
                net.minecraft.world.item.ItemStack stack = net.minecraft.world.item.alchemy.PotionUtils
                        .setPotion(new net.minecraft.world.item.ItemStack(
                                net.minecraft.world.item.Items.POTION), potion);
                Object fluidStack = factory.invoke(null, stack);
                if (fluidStack == null) {
                    continue;
                }
                ResourceLocation potionId = net.minecraftforge.registries.ForgeRegistries.POTIONS
                        .getKey(potion);
                out.add(new Object[]{String.valueOf(potionId),
                        net.minecraft.world.item.alchemy.PotionUtils.getColor(stack), fluidStack});
            }
            ExporterLog.LOG.info("FVARIANT|done|{}|{}", id, out.size());
            return out;
        } catch (Throwable t) {
            ExporterLog.LOG.warn("FVARIANT|失败|{}", t.toString());
            return java.util.List.of();
        }
    }
}
