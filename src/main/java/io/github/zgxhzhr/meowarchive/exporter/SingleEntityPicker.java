package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.EntityPreviewScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MovingObjectPosition;
import org.lwjgl.input.Mouse;

/**
 * 中键拾取：手持喵呜机时对准实体按鼠标中键，打开单实体渲染界面。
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
        Entity target = crosshairEntity(mc);
        if (target == null) {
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
        mc.displayGuiScreen(new EntityPreviewScreen(target));
    }

    /** 命令入口：对准的实体直接打开界面。返回是否找到实体。 */
    public static boolean openForCrosshair() {
        Minecraft mc = Minecraft.getMinecraft();
        Entity target = crosshairEntity(mc);
        if (target == null) {
            return false;
        }
        mc.displayGuiScreen(new EntityPreviewScreen(target));
        return true;
    }

    private static boolean holding(Minecraft mc) {
        EntityPlayer player = mc.thePlayer;
        return player != null && player.getHeldItem() != null
                && player.getHeldItem().getItem() == ModItems.MIAO_WU_JI;
    }

    private static Entity crosshairEntity(Minecraft mc) {
        MovingObjectPosition hit = mc.objectMouseOver;
        if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY
                && hit.entityHit != null) {
            return hit.entityHit;
        }
        return null;
    }
}
