package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.EntityPreviewScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.client.util.InputMappings;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.RayTraceResult;
import org.lwjgl.glfw.GLFW;

/**
 * 中键拾取：手持喵呜机时对准实体按鼠标中键，打开单实体渲染界面。
 * 用直接读 GLFW 鼠标状态 + 边沿检测实现，不依赖按键映射，也不需要 mixin。
 */
public final class SingleEntityPicker {
    private static boolean wasDown;
    private static boolean pickSuppressed;
    private static InputMappings.Input pickKeyBackup;
    private static boolean pickKeyUnavailable;

    private SingleEntityPicker() {
    }

    /**
     * 必须在原版处理“选取方块”之前调用（ClientTickEvent 的 START 阶段）。
     * 命中实体且手持喵呜机时，先吞掉排队的选取点击，再打开界面，避免手里的喵呜机被换成刷怪蛋。
     */
    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.mainWindow == null) {
            return;
        }
        boolean down = GLFW.glfwGetMouseButton(mc.mainWindow.getHandle(),
                GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS;
        boolean edge = down && !wasDown;
        wasDown = down;

        // 有些加载器/版本的客户端 tick 事件排在原版处理按键之后，单靠清点击状态拦不住选取方块。
        // 在“手持喵呜机且准星对着实体”时临时解绑中键，等条件消失再还原，保证创造模式不会拿到刷怪蛋。
        boolean suppress = mc.currentScreen == null && mc.player != null && holding(mc)
                && crosshairEntity(mc) != null;
        suppressPickKey(mc, suppress);

        if (!edge || mc.currentScreen != null || mc.player == null) {
            return;
        }
        if (!holding(mc)) {
            return;
        }
        Entity target = crosshairEntity(mc);
        if (target == null) {
            return;
        }
        // 事件排在原版之前的版本：本次按下已经进了按键状态，这里再清一次
        try {
            while (mc.gameSettings.keyBindPickBlock.isPressed()) {
                // 丢弃这次按下的选取方块
            }
            KeyBinding.unPressAllKeys();
        } catch (Throwable ignored) {
            // 清不掉也不影响打开界面
        }
        mc.displayGuiScreen(new EntityPreviewScreen(target));
    }

    private static void suppressPickKey(Minecraft mc, boolean suppress) {
        if (suppress == pickSuppressed || pickKeyUnavailable) {
            return;
        }
        try {
            KeyBinding pick = mc.gameSettings.keyBindPickBlock;
            if (suppress) {
                pickKeyBackup = pick.getKey();
                pick.bind(InputMappings.INPUT_INVALID);
                // 本 tick 若已排队一次选取，先消费掉，避免创造模式把手里物品换成刷怪蛋
                while (pick.isPressed()) {
                    // 丢弃这次点击
                }
            } else if (pickKeyBackup != null) {
                pick.bind(pickKeyBackup);
                pickKeyBackup = null;
            }
            pickSuppressed = suppress;
            // bind 只改实例字段，静态查找表要重建后才会生效
            KeyBinding.resetKeyBindingArrayAndHash();
        } catch (Throwable ignored) {
            // 解绑失败时放弃抑制，仍由上面的按键清理兜底
            pickKeyUnavailable = true;
        }
    }

    /** 命令入口：对准的实体直接打开界面。 */
    public static void openForCrosshair() {
        Minecraft mc = Minecraft.getInstance();
        Entity target = crosshairEntity(mc);
        if (target == null) {
            return;
        }
        mc.displayGuiScreen(new EntityPreviewScreen(target));
    }

    private static boolean holding(Minecraft mc) {
        return mc.player.getHeldItemMainhand().getItem() == ModItems.MIAO_WU_JI
                || mc.player.getHeldItemOffhand().getItem() == ModItems.MIAO_WU_JI;
    }

    private static Entity crosshairEntity(Minecraft mc) {
        if (mc.objectMouseOver != null && mc.objectMouseOver.type == RayTraceResult.Type.ENTITY) {
            return mc.objectMouseOver.entity;
        }
        return null;
    }
}
