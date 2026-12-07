package io.github.zgxhzhr.meowarchive.exporter;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

public final class ModItems {
    public static final String MOD_ID = "meowarchive";

    /** 物品图标候选数量，对应 assets/meowarchive/textures/item/miao_wu_ji/ 下的图片。 */
    private static final int ICON_COUNT = 19;
    /** 启动时随机选一个，物品模型按 NBT CustomModelData 分派。 */
    private static final int ICON_INDEX = IconRotation.nextIndex(ICON_COUNT);

    /** 当前生效的图标，切换维度/进入世界时重新抽取。 */
    private static volatile int iconIndex = ICON_INDEX;
    public static final ResourceLocation MIAO_WU_JI_ID = new ResourceLocation(MOD_ID, "miao_wu_ji");

    public static final Item MIAO_WU_JI = new ExporterItem(new Item.Properties().stacksTo(1));

    private ModItems() {
    }

    /** 带当前图标 NBT 的物品栈。 */
    public static ItemStack createStack() {
        ItemStack stack = new ItemStack(MIAO_WU_JI);
        stack.getOrCreateTag().putInt("CustomModelData", iconIndex);
        return stack;
    }

    /** 切换维度/进入世界时重新抽一个图标，并同步到玩家背包里的喵呜机。 */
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
        CompoundTag tag = stack.getTag();
        if (tag == null || tag.getInt("CustomModelData") != iconIndex) {
            stack.getOrCreateTag().putInt("CustomModelData", iconIndex);
        }
    }
    public static void register() {
        Registry.register(BuiltInRegistries.ITEM, MIAO_WU_JI_ID, MIAO_WU_JI);
    }
}
