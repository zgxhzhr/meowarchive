package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.BlockPreviewScreen;
import io.github.zgxhzhr.meowarchive.exporter.gui.EntityPreviewScreen;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MovingObjectPosition;
import org.lwjgl.input.Mouse;

/**
 * 中键拾取：手持喵呜机时对准实体或方块按鼠标中键，打开对应的单独渲染界面。
 * 用直接读鼠标状态 + 边沿检测实现，不依赖按键映射，也不需要 mixin。
 *
 * <p>1.7.10 的鼠标事件在 runTick 内处理，而 FML 的 ClientTickEvent START 发生在它之前，
 * 因此在点击被消费前打开界面，中键「选取方块」就不会生效（界面会接管本次点击）。
 */
public final class SingleEntityPicker {
    private static boolean wasDown;

    private SingleEntityPicker() {
    }

    /**
     * 必须在原版处理「选取方块」之前调用（ClientTickEvent START 阶段）。
     */
    public static void tick() {
        Minecraft mc = Minecraft.getMinecraft();
        boolean down = Mouse.isButtonDown(2);
        boolean edge = down && !wasDown;
        wasDown = down;
        if (!edge) {
            return;
        }
        if (mc.currentScreen != null || mc.thePlayer == null) {
            return;
        }
        if (!holding(mc)) {
            return;
        }
        if (!hasCrosshairTarget(mc)) {
            return;
        }
        // 1.7.10 没有可复用的按键队列：界面在 START 阶段打开后会接管本次鼠标事件，
        // 原版的「中键选取方块」也就不会执行。清按键状态只在映射暴露该方法时尝试。
        try {
            java.lang.reflect.Field pressed = net.minecraft.client.settings.KeyBinding.class
                    .getDeclaredField("pressed");
            pressed.setAccessible(true);
            pressed.setBoolean(mc.gameSettings.keyBindPickBlock, false);
        } catch (Throwable ignored) {
            // 字段不可用时忽略
        }
        openForCrosshair(mc);
    }

    /** 命令入口：对准的实体或方块直接打开界面。返回是否找到目标。 */
    public static boolean openForCrosshair() {
        return openForCrosshair(Minecraft.getMinecraft());
    }

    private static boolean openForCrosshair(Minecraft mc) {
        MovingObjectPosition hit = mc.objectMouseOver;
        if (hit == null || mc.theWorld == null) {
            return false;
        }
        if (hit.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY && hit.entityHit != null) {
            mc.displayGuiScreen(new EntityPreviewScreen(hit.entityHit));
            return true;
        }
        if (hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) {
            mc.displayGuiScreen(blockScreen(mc, hit.blockX, hit.blockY, hit.blockZ));
            return true;
        }
        return false;
    }

    /** 打开前把方块实体 NBT 拷贝出来，避免界面打开后世界里的方块变化影响预览。 */
    private static BlockPreviewScreen blockScreen(Minecraft mc, int x, int y, int z) {
        Block block = mc.theWorld.getBlock(x, y, z);
        int metadata = mc.theWorld.getBlockMetadata(x, y, z);
        NBTTagCompound tag = null;
        TileEntity tileEntity = mc.theWorld.getTileEntity(x, y, z);
        if (tileEntity != null) {
            try {
                tag = new NBTTagCompound();
                tileEntity.writeToNBT(tag);
            } catch (Throwable ignored) {
                tag = null;
            }
        }
        return new BlockPreviewScreen(block, metadata, x, y, z, tag);
    }

    private static boolean hasCrosshairTarget(Minecraft mc) {
        MovingObjectPosition hit = mc.objectMouseOver;
        if (hit == null) {
            return false;
        }
        if (hit.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY) {
            return hit.entityHit != null;
        }
        return hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                && mc.theWorld != null
                && mc.theWorld.getBlock(hit.blockX, hit.blockY, hit.blockZ) != Blocks.air;
    }

    private static boolean holding(Minecraft mc) {
        EntityPlayer player = mc.thePlayer;
        return player != null && player.getHeldItem() != null
                && player.getHeldItem().getItem() == ModItems.MIAO_WU_JI;
    }
}
