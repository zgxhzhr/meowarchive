package io.github.zgxhzhr.meowarchive.exporter.platform;

import io.github.zgxhzhr.meowarchive.exporter.platform.services.IPlatformHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforgespi.language.IModInfo;

import java.nio.file.Path;
import java.util.List;

public class NeoForgePlatformHelper implements IPlatformHelper {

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
    public boolean isDevelopmentEnvironment() {
        return !FMLLoader.isProduction();
    }

    @Override
    public String loaderName() {
        return "neoforge";
    }

    /** NeoForge 把流体信息挂在 FluidType 上，比原版多一层。 */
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
     * 流体变体：药水这类"同一流体 + 不同数据组件"的流体，按注册表里的药水各展开一条。
     * 通过反射调用模组的静态工厂，编译期不依赖 Create；探测失败返回空列表。
     */
    @Override
    public java.util.List<Object[]> fluidVariants(net.minecraft.world.level.material.Fluid fluid) {
        try {
            var id = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(fluid);
            if (!"potion".equals(id.getPath())) {
                return java.util.List.of();
            }
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                    "FVARIANT|start|{}", id);
            Class<?> handler = Class.forName(
                    "com.simibubi.create.content.fluids.potion.PotionFluidHandler");
            Class<?> contentsType = net.minecraft.world.item.alchemy.PotionContents.class;
            Class<?> bottleType = Class.forName(
                    "com.simibubi.create.content.fluids.potion.PotionFluid");
            Object regular = null;
            for (Object constant : bottleType.getEnumConstants()) {
                if (String.valueOf(constant).equalsIgnoreCase("REGULAR")) {
                    regular = constant;
                    break;
                }
            }
            if (regular == null) {
                return java.util.List.of();
            }
            var method = handler.getMethod("getFluidFromPotion", contentsType, bottleType, int.class);
            java.util.List<Object[]> out = new java.util.ArrayList<>();
            for (var potion : net.minecraft.core.registries.BuiltInRegistries.POTION.asHolderIdMap()) {
                net.minecraft.world.item.alchemy.PotionContents contents =
                        new net.minecraft.world.item.alchemy.PotionContents(potion);
                Object stack = method.invoke(null, contents, regular, 1000);
                if (stack == null) {
                    continue;
                }
                String variant = "{minecraft:potion_contents:{potion:\""
                        + potion.unwrapKey().map(k -> k.location().toString()).orElse("")
                        + "\"}}";
                out.add(new Object[]{variant, contents.getColor(), stack});
            }
            return out;
        } catch (Throwable t) {
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                    "FVARIANT|失败|{}", t.toString());
            return java.util.List.of();
        }
    }
}
