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
    public boolean auroraEnabled(String namespace, String biome) {
        if (!ModList.get().isLoaded(namespace)) return false;
        Path file = configDir().resolve(namespace + "-client.toml");
        if (!java.nio.file.Files.isRegularFile(file)) return false;
        try (java.io.BufferedReader reader = java.nio.file.Files.newBufferedReader(file)) {
            Object config = new com.electronwill.nightconfig.toml.TomlParser().parse(reader);
            for (String key : java.util.Arrays.asList("auroraBiomes", "aurora_biomes", "aurora.biomes")) {
                Object values = ((com.electronwill.nightconfig.core.Config) config).get(key);
                if (values instanceof List && ((List<?>) values).contains(biome)) return true;
            }
        } catch (java.io.IOException | RuntimeException ignored) {
            // 配置不兼容时保留已采样的天空。
        }
        return false;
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
        for (String modId : loadedModIds()) {
            try {
                var file = ModList.get().getModFileById(modId);
                if (file == null || file.getFile() == null) {
                    continue;
                }
                Path path = file.getFile().getFilePath();
                if (path != null) {
                    out.put(modId, java.util.List.of(path));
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
    public java.util.List<Object[]> fluidVariants(Fluid fluid) {
        try {
            ResourceLocation id = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(fluid);
            if (id == null || !"potion".equals(id.getPath())) {
                return java.util.List.of();
            }
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                    "FVARIANT|start|{}", id);
            Class<?> handler = Class.forName(
                    "com.simibubi.create.content.fluids.potion.PotionFluidHandler");
            // 用「药水物品 -> 流体」的入口，避免依赖 BottleType
            var method = handler.getMethod("getFluidFromPotionItem",
                    net.minecraft.world.item.ItemStack.class);
            java.util.List<Object[]> out = new java.util.ArrayList<>();
            for (var potionValue : net.minecraft.core.registries.BuiltInRegistries.POTION) {
                var potion = net.minecraft.core.registries.BuiltInRegistries.POTION
                        .wrapAsHolder(potionValue);
                net.minecraft.world.item.alchemy.PotionContents contents =
                        new net.minecraft.world.item.alchemy.PotionContents(potion);
                var stack = new net.minecraft.world.item.ItemStack(
                        net.minecraft.world.item.Items.POTION);
                stack.set(net.minecraft.core.component.DataComponents.POTION_CONTENTS, contents);
                Object fluidStack = method.invoke(null, stack);
                if (fluidStack == null) {
                    continue;
                }
                ResourceLocation potionId = net.minecraft.core.registries.BuiltInRegistries.POTION
                        .getKey(potionValue);
                String variant = "{minecraft:potion_contents:{potion:\""
                        + (potionId == null ? "" : potionId)
                        + "\"}}";
                out.add(new Object[]{variant, contents.getColor(), fluidStack});
            }
            return out;
        } catch (Throwable t) {
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                    "FVARIANT|失败|{}", t.toString());
            return java.util.List.of();
        }
    }
}
