package io.github.zgxhzhr.meowarchive.exporter;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.gui.SelectionExportScreen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * 选区模式：手持喵呜机中键点两个角点，右键弹出导出确认页。
 *
 * <p>选点不要求命中方块：准星指着空气时，取准星方向上可达距离内的那一格，
 * 并在提示与粒子上都标明“空气”，避免看起来像“点了没反应”。
 * 两个角点确定后用粒子沿包围盒棱边勾勒，右键进入 {@link SelectionExportScreen}。
 *
 * <p>由 {@link SingleEntityPicker#tick()} 最前面接管，早于中键拾取与右键使用。
 */
public final class SelectionMode {
    /** 描边粒子每隔几个 tick 打一次，避免太密。 */
    private static final int PARTICLE_INTERVAL = 2;
    /** 最长边上的粒子数量，决定描边疏密。 */
    private static final int EDGE_POINTS = 20;

    private static boolean active;
    private static BlockPos cornerA;
    private static BlockPos cornerB;
    private static boolean wasMiddle;
    private static boolean wasRight;
    /** 选区期间临时解绑右键使用，避免选点顺带放置方块。 */
    private static InputConstants.Key useBackup;
    private static boolean useSuppressed;
    private static boolean useUnavailable;
    private static java.lang.reflect.Field useKeyField;

    private SelectionMode() {
    }

    public static boolean isActive() {
        return active;
    }

    public static BlockPos cornerA() {
        return cornerA;
    }

    public static BlockPos cornerB() {
        return cornerB;
    }

    /** 从导出主界面进入选区模式。 */
    public static void begin() {
        Minecraft mc = Minecraft.getInstance();
        active = true;
        cornerA = null;
        cornerB = null;
        wasMiddle = false;
        wasRight = false;
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal(
                    "选区模式：手持喵呜机中键点两个角点，右键确认导出"), false);
        }
    }

    /** 保留选区模式，只清掉已选角点（界面里的「重新选择」）。 */
    public static void clearCorners() {
        cornerA = null;
        cornerB = null;
        wasMiddle = false;
        wasRight = false;
    }

    /** 退出选区模式并还原右键按键。 */
    public static void end() {
        active = false;
        cornerA = null;
        cornerB = null;
        wasMiddle = false;
        wasRight = false;
        suppressUse(Minecraft.getInstance(), false);
    }

    /**
     * 每个客户端 tick 调用；返回 true 表示选区模式正在工作，外部不要再处理中键/右键。
     */
    public static boolean tick(Minecraft mc) {
        if (!active) {
            wasMiddle = false;
            wasRight = false;
            return false;
        }
        if (mc.player == null || mc.level == null) {
            end();
            return false;
        }
        if (mc.getWindow() == null) {
            return true;
        }
        // 选区过程中右键不放置方块、中键不换物品
        suppressUse(mc, true);
        while (mc.options.keyPickItem.consumeClick()) {
            // 丢弃这次中键拾取
        }

        boolean middle = GLFW.glfwGetMouseButton(mc.getWindow().getWindow(),
                GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS;
        boolean right = GLFW.glfwGetMouseButton(mc.getWindow().getWindow(),
                GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS;
        boolean middleEdge = middle && !wasMiddle;
        boolean rightEdge = right && !wasRight;
        wasMiddle = middle;
        wasRight = right;

        // 界面打开时只保持按键抑制，不再读取点击
        if (mc.screen != null) {
            return true;
        }

        if (middleEdge) {
            pickCorner(mc);
        }
        if (rightEdge) {
            openConfirm(mc);
        }
        if (mc.screen == null) {
            drawOutline(mc);
        }
        return true;
    }

    /** 中键选点：命中方块就取方块坐标，瞄空就取准星方向可达距离内的一格并标明是空气。 */
    private static void pickCorner(Minecraft mc) {
        BlockPos pos = aimedPos(mc);
        if (pos == null) {
            return;
        }
        boolean second = cornerA != null;
        if (cornerA == null) {
            cornerA = pos;
        } else {
            cornerB = pos;
        }
        BlockState state = mc.level.getBlockState(pos);
        String label = second ? "角点 B" : "角点 A";
        String where = pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
        String text = state.isAir()
                ? label + "（空气）：" + where
                : label + "：" + where + " · " + state.getBlock().getName().getString();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal(text), false);
        }
        // 空气也要看得见：在选中那一格立刻打一圈粒子
        markCorner(mc, pos);
    }

    /**
     * 准星指向的格子：自己打一条射线，避免准星被实体挡住或 hitResult 还是上一帧的。
     * 没打到方块时才沿视线取可达距离内的一格，界面与粒子都会标明那是空气。
     */
    private static BlockPos aimedPos(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            return null;
        }
        // 1.20.1 没有 Player#blockInteractionRange，交互距离取游戏模式给出的拾取距离
        double reach = Math.max(1.0, mc.gameMode == null ? 4.5 : mc.gameMode.getPickRange());
        Vec3 eye = mc.player.getEyePosition();
        Vec3 end = eye.add(mc.player.getLookAngle().scale(reach));
        net.minecraft.world.phys.BlockHitResult hit = mc.level.clip(
                new net.minecraft.world.level.ClipContext(eye, end,
                        net.minecraft.world.level.ClipContext.Block.OUTLINE,
                        net.minecraft.world.level.ClipContext.Fluid.NONE, mc.player));
        if (hit.getType() == HitResult.Type.BLOCK) {
            return hit.getBlockPos();
        }
        return BlockPos.containing(eye.add(mc.player.getLookAngle().scale(Math.max(1.0, reach - 0.5))));
    }

    private static void openConfirm(Minecraft mc) {
        if (cornerA == null || cornerB == null) {
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.literal(
                        "还没选够两个角点：中键再点一次"), true);
            }
            return;
        }
        mc.setScreen(new SelectionExportScreen(cornerA, cornerB));
    }

    /** 粒子勾勒：两角点各自打一个方块框，都选好后沿整体包围盒棱边描一圈。 */
    private static void drawOutline(Minecraft mc) {
        if (mc.level == null) {
            return;
        }
        if (mc.level.getGameTime() % PARTICLE_INTERVAL != 0) {
            return;
        }
        if (cornerA != null) {
            markCorner(mc, cornerA);
        }
        if (cornerB != null) {
            markCorner(mc, cornerB);
        }
        if (cornerA == null || cornerB == null) {
            return;
        }
        double x0 = Math.min(cornerA.getX(), cornerB.getX());
        double y0 = Math.min(cornerA.getY(), cornerB.getY());
        double z0 = Math.min(cornerA.getZ(), cornerB.getZ());
        double x1 = Math.max(cornerA.getX(), cornerB.getX()) + 1.0;
        double y1 = Math.max(cornerA.getY(), cornerB.getY()) + 1.0;
        double z1 = Math.max(cornerA.getZ(), cornerB.getZ()) + 1.0;
        double longest = Math.max(x1 - x0, Math.max(y1 - y0, z1 - z0));
        double step = Math.max(1.0, longest / EDGE_POINTS);
        box(mc, x0, y0, z0, x1, y1, z1, step);
    }

    /** 单格角点标记：12 条棱各打两个点，空气里也能看清位置。 */
    private static void markCorner(Minecraft mc, BlockPos pos) {
        if (mc.level == null) {
            return;
        }
        box(mc, pos.getX(), pos.getY(), pos.getZ(),
                pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0, 0.5);
    }

    /** 沿长方体 12 条棱按步长撒粒子。 */
    private static void box(Minecraft mc, double x0, double y0, double z0,
                            double x1, double y1, double z1, double step) {
        for (double x = x0; x <= x1 + 1.0E-4; x += step) {
            spawn(mc, x, y0, z0);
            spawn(mc, x, y0, z1);
            spawn(mc, x, y1, z0);
            spawn(mc, x, y1, z1);
        }
        for (double y = y0; y <= y1 + 1.0E-4; y += step) {
            spawn(mc, x0, y, z0);
            spawn(mc, x1, y, z0);
            spawn(mc, x0, y, z1);
            spawn(mc, x1, y, z1);
        }
        for (double z = z0; z <= z1 + 1.0E-4; z += step) {
            spawn(mc, x0, y0, z);
            spawn(mc, x1, y0, z);
            spawn(mc, x0, y1, z);
            spawn(mc, x1, y1, z);
        }
    }

    private static void spawn(Minecraft mc, double x, double y, double z) {
        if (mc.level == null) {
            return;
        }
        mc.level.addParticle(ParticleTypes.END_ROD, x, y, z, 0.0, 0.0, 0.0);
    }

    /** 游戏内常驻提示：模式说明 + 两个角点的坐标与方块/空气。 */
    public static void render(PoseStack pose) {
        if (!active) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null || mc.player == null) {
            return;
        }
        Font font = mc.font;
        int centerX = mc.getWindow().getGuiScaledWidth() / 2;
        int y = mc.getWindow().getGuiScaledHeight() - 62;
        GuiComponent.fill(pose, centerX - 160, y - 4, centerX + 160, y + 31, 0x66000000);
        centered(pose, font, Component.literal("选区模式 · 中键点两个角点 · 右键确认导出"),
                centerX, y, 0xFFFFD700);
        centered(pose, font, Component.literal("A：" + describe(mc, cornerA)),
                centerX, y + 11, 0xFF9FE8FF);
        centered(pose, font, Component.literal("B：" + describe(mc, cornerB)),
                centerX, y + 21, 0xFFFFC182);
    }

    private static void centered(PoseStack pose, Font font, Component text, int centerX, int y, int color) {
        font.draw(pose, text, centerX - font.width(text) / 2.0F, y, color);
    }

    private static String describe(Minecraft mc, BlockPos pos) {
        if (pos == null) {
            return "未选";
        }
        String coords = pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
        if (mc.level == null) {
            return coords;
        }
        BlockState state = mc.level.getBlockState(pos);
        return state.isAir() ? coords + "（空气）" : coords + " · " + state.getBlock().getName().getString();
    }

    /**
     * 选区期间把右键「使用」解绑，退出时还原。
     *
     * <p>和 {@link SingleEntityPicker} 处理中键一样：KeyMapping 没有公开的 getKey()，
     * 各加载器字段名不同，按类型找可写的 {@link InputConstants.Key} 字段。
     */
    private static void suppressUse(Minecraft mc, boolean suppress) {
        if (suppress == useSuppressed || useUnavailable) {
            return;
        }
        try {
            java.lang.reflect.Field field = useKeyField();
            if (field == null) {
                useUnavailable = true;
                return;
            }
            if (suppress) {
                useBackup = (InputConstants.Key) field.get(mc.options.keyUse);
                field.set(mc.options.keyUse, InputConstants.UNKNOWN);
            } else if (useBackup != null) {
                field.set(mc.options.keyUse, useBackup);
                useBackup = null;
            }
            useSuppressed = suppress;
            KeyMapping.resetMapping();
        } catch (Throwable ignored) {
            // 反射失败就放弃解绑，仍靠界面开关兜底
            useUnavailable = true;
        }
    }

    private static java.lang.reflect.Field useKeyField() {
        if (useKeyField != null) {
            return useKeyField;
        }
        for (java.lang.reflect.Field field : KeyMapping.class.getDeclaredFields()) {
            if (field.getType() == InputConstants.Key.class
                    && !java.lang.reflect.Modifier.isFinal(field.getModifiers())) {
                field.setAccessible(true);
                useKeyField = field;
                return field;
            }
        }
        return null;
    }
}
