package io.github.zgxhzhr.meowarchive.exporter.platform;

import io.github.zgxhzhr.meowarchive.exporter.platform.services.IPlatformHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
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
        try (var reader = java.nio.file.Files.newBufferedReader(file)) {
            var config = new com.electronwill.nightconfig.toml.TomlParser().parse(reader);
            for (String key : List.of("auroraBiomes", "aurora_biomes", "aurora.biomes")) {
                Object values = config.get(key);
                if (values instanceof List<?> list) return list.contains(biome);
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
        return !FMLEnvironment.isProduction();
    }

    @Override
    public String loaderName() {
        return "neoforge";
    }

    /**
     * 26.2 起流体的静止/流动贴图与着色从 IClientFluidTypeExtensions 移到了客户端的
     * FluidStateModelSet（原版与 NeoForge 的 RegisterFluidModelsEvent 都往这里注册）。
     */
    @Override
    public String fluidTranslationKey(Fluid fluid) {
        try {
            return fluid.getFluidType().getDescriptionId();
        } catch (Throwable e) {
            return "";
        }
    }

    @Override
    public Identifier fluidStillTexture(Fluid fluid) {
        return materialTexture(fluid, true);
    }

    @Override
    public Identifier fluidFlowingTexture(Fluid fluid) {
        return materialTexture(fluid, false);
    }

    @Override
    public int fluidTint(Fluid fluid) {
        try {
            FluidState state = fluid.defaultFluidState();
            BlockTintSource tint = model(state).tintSource();
            if (tint == null) {
                return -1;
            }
            return tint.color(state.createLegacyBlock());
        } catch (Throwable e) {
            return -1;
        }
    }

    private static Identifier materialTexture(Fluid fluid, boolean still) {
        try {
            FluidModel model = model(fluid.defaultFluidState());
            Material.Baked material = still ? model.stillMaterial() : model.flowingMaterial();
            if (material == null || material.sprite() == null || material.sprite().contents() == null) {
                return null;
            }
            Identifier name = material.sprite().contents().name();
            // 未注册模型时会退回 missingno，交给上层的路径猜测
            if (name == null || name.equals(MissingTextureAtlasSprite.getLocation())) {
                return null;
            }
            return name;
        } catch (Throwable e) {
            return null;
        }
    }

    private static FluidModel model(FluidState state) {
        return Minecraft.getInstance().getModelManager().getFluidStateModelSet().get(state);
    }

    /**
     * 流体变体：药水这类「同一流体 + 不同数据组件」的流体，按注册表里的药水各展开一条。
     * 通过反射调用模组的静态工厂，编译期不依赖 Create；探测失败返回空列表。
     */
    @Override
    public java.util.List<Object[]> fluidVariants(Fluid fluid) {
        try {
            net.minecraft.resources.Identifier id = net.minecraft.core.registries.BuiltInRegistries.FLUID
                    .getKey(fluid);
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
            for (var potion : net.minecraft.core.registries.BuiltInRegistries.POTION.asHolderIdMap()) {
                net.minecraft.world.item.alchemy.PotionContents contents =
                        new net.minecraft.world.item.alchemy.PotionContents(potion);
                var stack = new net.minecraft.world.item.ItemStack(
                        net.minecraft.world.item.Items.POTION);
                stack.set(net.minecraft.core.component.DataComponents.POTION_CONTENTS, contents);
                Object fluidStack = method.invoke(null, stack);
                if (fluidStack == null) {
                    continue;
                }
                String variant = "{minecraft:potion_contents:{potion:\""
                        + potion.unwrapKey().map(k -> k.identifier().toString()).orElse("")
                        + "\"}}";
                out.add(new Object[]{variant, contents.getColor(), fluidStack});
            }
            return out;
        } catch (Throwable t) {
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                    "FVARIANT|失败|{}", t.toString());
            return java.util.List.of();
        }
    }}
