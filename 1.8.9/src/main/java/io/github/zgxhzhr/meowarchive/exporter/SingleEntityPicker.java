package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.EntityPreviewScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MovingObjectPosition;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * 中键拾取：手持喵呜机时对准实体按鼠标中键，打开单实体渲染界面。
 * 用直接读 LWJGL 鼠标状态 + 边沿检测实现，不依赖按键映射，也不需要 mixin。
 */
public final class SingleEntityPicker {
    private static boolean wasDown;
    private static boolean pickSuppressed;
    private static Integer pickKeyBackup;
    private static java.lang.reflect.Field keyCodeField;
    private static java.lang.reflect.Field pressedField;

    private SingleEntityPicker() {
    }

    /**
     * 必须在原版处理“选取方块”之前调用（ClientTickEvent START 阶段）。
     * 命中实体且手持喵呜机时，先解绑中键，再打开界面，避免手里的喵呜机被换成刷怪蛋。
     */
    public static void tick() {
        Minecraft mc = Minecraft.getMinecraft();
        boolean down;
        try {
            down = Mouse.isButtonDown(2);
        } catch (Throwable t) {
            return;
        }
        boolean edge = down && !wasDown;
        wasDown = down;

        // 1.8.9 的 KeyBinding 直接暴露 keyCode，可在“手持喵呜机且准星对着实体”时临时置空
        boolean suppress = mc.currentScreen == null && mc.thePlayer != null && holding(mc)
                && crosshairEntity(mc) != null;
        suppressPickKey(mc, suppress);

        if (!edge || mc.currentScreen != null || mc.thePlayer == null) {
            return;
        }
        if (!holding(mc)) {
            return;
        }
        Entity target = crosshairEntity(mc);
        if (target == null) {
            return;
        }
        // 事件排在本帧输入之后时，点击可能已被消费，这里再清一次按下状态
        setPressed(mc.gameSettings == null ? null : mc.gameSettings.keyBindPickBlock, false);
        mc.displayGuiScreen(new EntityPreviewScreen(target));
    }

    private static void suppressPickKey(Minecraft mc, boolean suppress) {
        KeyBinding binding = mc.gameSettings == null ? null : mc.gameSettings.keyBindPickBlock;
        if (binding == null || suppress == pickSuppressed) {
            return;
        }
        try {
            if (suppress) {
                pushFields();
                pickKeyBackup = keyCodeField.getInt(binding);
                keyCodeField.setInt(binding, Keyboard.KEY_NONE);
                pressedField.setBoolean(binding, false);
            } else if (pickKeyBackup != null) {
                pushFields();
                keyCodeField.setInt(binding, pickKeyBackup);
                pickKeyBackup = null;
            }
            pickSuppressed = suppress;
        } catch (Throwable ignored) {
            // 拿不到可写字段时放弃解绑，仍由 setPressed 兜底
        }
    }

    /** MCP stable_22 把 KeyBinding 的 keyCode/pressed 设为私有，按字段名反射一次并缓存。 */
    private static void pushFields() throws NoSuchFieldException {
        if (keyCodeField == null) {
            keyCodeField = KeyBinding.class.getDeclaredField("keyCode");
            keyCodeField.setAccessible(true);
        }
        if (pressedField == null) {
            pressedField = KeyBinding.class.getDeclaredField("pressed");
            pressedField.setAccessible(true);
        }
    }

    private static void setPressed(KeyBinding binding, boolean value) {
        if (binding == null) {
            return;
        }
        try {
            pushFields();
            pressedField.setBoolean(binding, value);
        } catch (Throwable ignored) {
            // 反射失败不影响打开界面
        }
    }

    /** 命令入口：对准的实体直接打开界面。 */
    public static void openForCrosshair() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) {
            return;
        }
        Entity target = crosshairEntity(mc);
        if (target == null) {
            return;
        }
        mc.displayGuiScreen(new EntityPreviewScreen(target));
    }

    private static boolean holding(Minecraft mc) {
        ItemStack held = mc.thePlayer.getHeldItem();
        return held != null && held.getItem() == ModItems.MIAO_WU_JI;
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
