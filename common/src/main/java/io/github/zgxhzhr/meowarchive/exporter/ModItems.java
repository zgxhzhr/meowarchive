package io.github.zgxhzhr.meowarchive.exporter;

import java.util.List;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomModelData;

public final class ModItems {
    public static final String MOD_ID = "meowarchive";

    public static final ResourceKey<Item> MIAO_WU_JI_ID = ResourceKey.create(
            Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath(MOD_ID, "miao_wu_ji"));

    /** 物品图标候选数量，对应 assets/meowarchive/textures/item/miao_wu_ji/ 下的图片。 */
    private static final int ICON_COUNT = 19;
    /** 每次启动随机选一个，物品模型按 custom_model_data 分派。 */
    private static final int ICON_INDEX = IconRotation.nextIndex(ICON_COUNT);

    /** 当前生效的图标，切换维度时重新抽取。 */
    private static volatile int iconIndex = ICON_INDEX;

    public static final Item MIAO_WU_JI = new ExporterItem(new Item.Properties()
            .stacksTo(1)
            .setId(MIAO_WU_JI_ID)
            .component(DataComponents.CUSTOM_MODEL_DATA,
                    new CustomModelData(List.of((float) ICON_INDEX), List.of(), List.of(), List.of())));

    private ModItems() {
    }

    /** 切换维度时重新抽一个图标，并同步到玩家背包里的喵呜机。 */
    public static void rerollIcon(Player player) {
        iconIndex = IconRotation.nextIndex(ICON_COUNT);
        syncIcon(player);
    }

    /** 把当前图标写进玩家背包与副手的喵呜机（客户端调用，仅影响本地显示）。 */
    public static void syncIcon(Player player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            applyIcon(player.getInventory().getItem(i));
        }
        applyIcon(player.getOffhandItem());
    }

    private static void applyIcon(ItemStack stack) {
        if (stack.getItem() != MIAO_WU_JI) {
            return;
        }
        CustomModelData current = stack.get(DataComponents.CUSTOM_MODEL_DATA);
        if (current == null || current.floats().isEmpty()
                || current.floats().get(0) != (float) iconIndex) {
            stack.set(DataComponents.CUSTOM_MODEL_DATA,
                    new CustomModelData(List.of((float) iconIndex), List.of(), List.of(), List.of()));
        }
    }

    public static void register() {
        Registry.register(BuiltInRegistries.ITEM, MIAO_WU_JI_ID, MIAO_WU_JI);
    }
}
