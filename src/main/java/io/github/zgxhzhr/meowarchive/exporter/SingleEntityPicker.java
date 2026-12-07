package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.EntityPreviewScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.RayTraceResult;
import org.lwjgl.input.Mouse;

/**
 * 中键拾取：手持喵呜机时对准实体按鼠标中键，打开单实体渲染界面。
 * 用直接读 LWJGL2 鼠标状态 + 边沿检测实现，不依赖按键映射，也不需要 mixin。
 */
public final class SingleEntityPicker {
    private static boolean wasDown;

    private SingleEntityPicker() {
    }

    /**
     * 必须在原版处理“选取方块”之前调用（ClientTickEvent START 阶段）。
     * 命中实体且手持喵呜机时，先清空准星命中避免创造模式拿到刷怪蛋，再打开界面。
     */
    public static void tick() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) {
            return;
        }
        boolean down = Mouse.isButtonDown(2);
        boolean edge = down && !wasDown;
        wasDown = down;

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
        // 原版的创造模式中键选取方块在同一 tick 的鼠标事件循环里处理，
        // 这里先清掉准星命中，让它找不到实体，避免手里的喵呜机被换成刷怪蛋。
        mc.objectMouseOver = null;
        mc.displayGuiScreen(new EntityPreviewScreen(target));
    }

    /** 命令入口：对准的实体直接打开界面。 */
    public static void openForCrosshair() {
        Minecraft mc = Minecraft.getMinecraft();
        Entity target = crosshairEntity(mc);
        if (target == null) {
            return;
        }
        mc.displayGuiScreen(new EntityPreviewScreen(target));
    }

    private static boolean holding(Minecraft mc) {
        if (mc.player == null) {
            return false;
        }
        return mc.player.getHeldItemMainhand().getItem() == ModItems.MIAO_WU_JI
                || mc.player.getHeldItemOffhand().getItem() == ModItems.MIAO_WU_JI;
    }

    private static Entity crosshairEntity(Minecraft mc) {
        RayTraceResult hit = mc.objectMouseOver;
        if (hit != null && hit.typeOfHit == RayTraceResult.Type.ENTITY) {
            return hit.entityHit;
        }
        return null;
    }
}
