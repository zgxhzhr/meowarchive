package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.world.item.ItemStack;

/** 使用游戏本身的物品与NBT判等。栈数量、导出文件名、来源和NBT序列化顺序不参与判定。 */
public final class ItemIdentity {
    private final ItemStack stack;

    public ItemIdentity(ItemStack stack) {
        // 不持有会被扫描器或渲染器继续修改的原栈。
        this.stack = stack.copy();
        this.stack.setCount(1);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ItemIdentity
                && ItemStack.matches(stack, ((ItemIdentity) other).stack);
    }

    @Override
    public int hashCode() {
        return 31 * stack.getItem().hashCode() + java.util.Objects.hashCode(stack.getTag());
    }
}
