package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.EntityPreviewScreen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import org.lwjgl.glfw.GLFW;

/**
 * 中键拾取：手持喵呜机时对准实体按鼠标中键，打开单实体渲染界面。
 * 用直接读 GLFW 鼠标状态 + 边沿检测实现，跨加载器通用，不依赖按键映射，也不需要 mixin。
 */
public final class SingleEntityPicker {
    private static boolean wasDown;
    private static boolean pickSuppressed;
    private static Object pickKeyBackup;
    private static java.lang.reflect.Field pickKeyField;
    private static boolean pickKeyUnavailable;
    /** 上一次看到的客户端 level，用来识别进入世界/切换维度。 */
    private static Object lastLevel;

    private SingleEntityPicker() {
    }

    /**
     * 必须在原版处理“选取方块”之前调用（Fabric START_CLIENT_TICK / Forge ClientTickEvent START 阶段）。
     * 命中实体且手持喵呜机时，先吞掉排队的选取点击，再打开界面，避免手里的喵呜机被换成刷怪蛋。
     */
    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        // 进入世界或切换维度时客户端 level 实例会变化：重新抽一个图标并同步到背包。
        if (mc.player != null && mc.level != null) {
            if (lastLevel != mc.level) {
                ModItems.rerollIcon(mc.player);
            }
            lastLevel = mc.level;
            ModItems.syncIcon(mc.player);
        } else {
            lastLevel = null;
        }
        if (mc.getWindow() == null) {
            return;
        }
        boolean down = GLFW.glfwGetMouseButton(mc.getWindow().getWindow(),
                GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS;
        boolean edge = down && !wasDown;
        wasDown = down;

        // 有些加载器/版本的客户端 tick 事件排在原版处理按键之后，单靠清点击队列拦不住选取方块。
        // 在“手持喵呜机且准星对着实体”时临时解绑中键，等条件消失再还原，保证创造模式不会拿到刷怪蛋。
        boolean suppress = mc.screen == null && mc.player != null && holding(mc)
                && mc.hitResult instanceof EntityHitResult;
        suppressPickKey(mc, suppress);

        if (!edge || mc.screen != null || mc.player == null) {
            return;
        }
        if (!holding(mc)) {
            return;
        }
        Entity target = crosshairEntity(mc);
        if (target == null) {
            return;
        }
        // 事件排在原版之前的加载器：点击已经进了队列，这里再清一次
        while (mc.options.keyPickItem.consumeClick()) {
            // 丢弃这次点击
        }
        mc.setScreen(new EntityPreviewScreen(target));
    }

    private static void suppressPickKey(Minecraft mc, boolean suppress) {
        if (suppress == pickSuppressed || pickKeyUnavailable) {
            return;
        }
        try {
            java.lang.reflect.Field field = pickKeyField();
            if (field == null) {
                pickKeyUnavailable = true;
                return;
            }
            if (suppress) {
                pickKeyBackup = field.get(mc.options.keyPickItem);
                Object unknown = unknownKey(field.getType());
                if (unknown == null) {
                    pickKeyUnavailable = true;
                    return;
                }
                field.set(mc.options.keyPickItem, unknown);
            } else if (pickKeyBackup != null) {
                field.set(mc.options.keyPickItem, pickKeyBackup);
                pickKeyBackup = null;
            }
            pickSuppressed = suppress;
            // setKey 只改实例字段，静态查找表要重建后才会生效
            KeyMapping.resetMapping();
        } catch (Throwable ignored) {
            // 反射拿不到字段时放弃解绑，仍由上面的 consumeClick 兜底
            pickKeyUnavailable = true;
        }
    }

    /**
     * 各版本 KeyMapping 没有公开的 getKey()，字段名在加载器运行时也不同（Fabric 是 intermediary）。
     * 这里按“可写、非原始类型/字符串”的字段特征找按键字段，不依赖字段名与类名——生产环境类名会被混淆。
     */
    private static java.lang.reflect.Field pickKeyField() {
        if (pickKeyField != null) {
            return pickKeyField;
        }
        for (java.lang.reflect.Field field : KeyMapping.class.getDeclaredFields()) {
            int mods = field.getModifiers();
            if (java.lang.reflect.Modifier.isFinal(mods)
                    || java.lang.reflect.Modifier.isStatic(mods)) {
                continue;
            }
            Class<?> type = field.getType();
            // 1.15.2 的 KeyMapping 可写引用字段只有 InputConstants.Key
            if (type.isPrimitive() || type.isArray() || type == String.class) {
                continue;
            }
            field.setAccessible(true);
            pickKeyField = field;
            return field;
        }
        return null;
    }

    /** 取按键类型外层类的 UNKNOWN 静态常量。 */
    private static Object unknownKey(Class<?> keyType) {
        try {
            Class<?> outer = keyType.getEnclosingClass();
            if (outer == null) {
                return null;
            }
            java.lang.reflect.Field unknown = outer.getField("UNKNOWN");
            return unknown.get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 命令入口：对准的实体直接打开界面。 */
    public static void openForCrosshair() {
        Minecraft mc = Minecraft.getInstance();
        Entity target = crosshairEntity(mc);
        if (target == null) {
            return;
        }
        mc.setScreen(new EntityPreviewScreen(target));
    }

    private static boolean holding(Minecraft mc) {
        return mc.player.getMainHandItem().getItem() == ModItems.MIAO_WU_JI
                || mc.player.getOffhandItem().getItem() == ModItems.MIAO_WU_JI;
    }

    private static Entity crosshairEntity(Minecraft mc) {
        if (mc.hitResult instanceof EntityHitResult) {
            return ((EntityHitResult) mc.hitResult).getEntity();
        }
        return null;
    }
}
