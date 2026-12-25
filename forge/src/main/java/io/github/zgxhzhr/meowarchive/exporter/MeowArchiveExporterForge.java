package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.world.TerrainDimension;
import io.github.zgxhzhr.meowarchive.exporter.world.VoidDimension;
import net.minecraft.util.NonNullList;
import net.minecraft.item.ItemGroup;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.ModDimension;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

@Mod(ModItems.MOD_ID)
public final class MeowArchiveExporterForge {
    /**
     * 1.19.2 没有创造模式标签页注册表，Forge 允许用只有一个名称的构造函数创建标签页，
     * 标签内容由 fillItemList 自己填充。
     */
    public static final ItemGroup TAB = new ItemGroup(ModItems.MOD_ID + ".main") {
        @Override
        public ItemStack makeIcon() {
            return ModItems.createStack();
        }

        @Override
        public void fillItemList(NonNullList<ItemStack> items) {
            items.add(ModItems.createStack());
        }
    };

    private static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, ModItems.MOD_ID);
    private static final DeferredRegister<ModDimension> DIMENSIONS =
            DeferredRegister.create(ForgeRegistries.MOD_DIMENSIONS, ModItems.MOD_ID);

    public MeowArchiveExporterForge() {
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
        ITEMS.register("miao_wu_ji", () -> ModItems.MIAO_WU_JI);
        ITEMS.register(bus);
        // 虚空拍照维度：1.15 没有数据包维度，用 Forge ModDimension 注册
        DIMENSIONS.register("meow_world", VoidDimension::create);
        // 群系地形采样维度：固定默认主世界生成器，超平坦存档也能采到全部群系地形
        DIMENSIONS.register("meow_terrain", TerrainDimension::create);
        DIMENSIONS.register(bus);
        MinecraftForge.EVENT_BUS.addListener(VoidDimension::onRegisterDimensions);
        MinecraftForge.EVENT_BUS.addListener(TerrainDimension::onRegisterDimensions);
        if (FMLEnvironment.dist == Dist.CLIENT) {
            ForgeClientEvents.register(bus);
        }
    }
}
