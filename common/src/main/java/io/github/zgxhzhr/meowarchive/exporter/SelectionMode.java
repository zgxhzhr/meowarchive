package io.github.zgxhzhr.meowarchive.exporter;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.zgxhzhr.meowarchive.exporter.gui.SelectionExportScreen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.ShapeRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * 选区模式：手持喵呜机中键点两个角点，右键弹出导出确认页。
 *
 * <p>选点不要求命中方块：准星指着空气时，取准星方向上可达距离内的那一格，
 * 并用发光框线实时标出当前指向格，避免看起来像“点了没反应”。
 * 两个角点确定后用框线沿包围盒棱边勾勒，右键进入 {@link SelectionExportScreen}。
 *
 * <p>由 {@link SingleEntityPicker#tick()} 最前面接管，早于中键拾取与右键使用。
 */
public final class SelectionMode {
    private static boolean active;
    private static BlockPos cornerA;
    private static BlockPos cornerB;
    /** 当前准星指向的格子（含空气格），每 tick 更新，用于实时框线。 */
    private static BlockPos aimed;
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
        aimed = null;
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
        aimed = null;
        wasMiddle = false;
        wasRight = false;
    }

    /** 退出选区模式并还原右键按键。 */
    public static void end() {
        active = false;
        cornerA = null;
        cornerB = null;
        aimed = null;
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

        boolean middle = GLFW.glfwGetMouseButton(mc.getWindow().handle(),
                GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS;
        boolean right = GLFW.glfwGetMouseButton(mc.getWindow().handle(),
                GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS;
        boolean middleEdge = middle && !wasMiddle;
        boolean rightEdge = right && !wasRight;
        wasMiddle = middle;
        wasRight = right;

        // 界面打开时只保持按键抑制，不再读取点击
        if (mc.screen != null) {
            return true;
        }

        // 准星实时指向格：不必等中键也能看到当前框选的是哪一格（空气也会标出）
        aimed = aimedPos(mc);
        if (middleEdge) {
            pickCorner(mc);
        }
        if (rightEdge) {
            openConfirm(mc);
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
    }

    /**
     * 准星指向的格子：自己打一条射线，避免准星被实体挡住或 hitResult 还是上一帧的。
     * 没打到方块时才沿视线取可达距离内的一格，界面与粒子都会标明那是空气。
     */
    private static BlockPos aimedPos(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            return null;
        }
        double reach = Math.max(1.0, mc.player.blockInteractionRange());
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

    /**
     * 世界渲染阶段画框线：准星指向格（青白）、已选角点 A/B 与整体包围盒。
     * 用 RenderType.lines 绘制，不受光照影响，黑暗处也能看清。
     */
    public static void renderWorld(PoseStack poseStack, MultiBufferSource consumers, Vec3 cameraPos) {
        if (!active) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null || mc.level == null || cameraPos == null) {
            return;
        }
        VertexConsumer lines = consumers.getBuffer(RenderTypes.lines());
        poseStack.pushPose();
        poseStack.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        if (aimed != null) {
            renderLineBox(poseStack, lines, cellBox(aimed), 0.45F, 1.0F, 0.95F, 1.0F);
        }
        if (cornerA != null) {
            renderLineBox(poseStack, lines, cellBox(cornerA), 0.55F, 0.9F, 1.0F, 1.0F);
        }
        if (cornerB != null) {
            renderLineBox(poseStack, lines, cellBox(cornerB), 1.0F, 0.72F, 0.35F, 1.0F);
        }
        if (cornerA != null && cornerB != null) {
            double x0 = Math.min(cornerA.getX(), cornerB.getX()) - 0.003;
            double y0 = Math.min(cornerA.getY(), cornerB.getY()) - 0.003;
            double z0 = Math.min(cornerA.getZ(), cornerB.getZ()) - 0.003;
            double x1 = Math.max(cornerA.getX(), cornerB.getX()) + 1.003;
            double y1 = Math.max(cornerA.getY(), cornerB.getY()) + 1.003;
            double z1 = Math.max(cornerA.getZ(), cornerB.getZ()) + 1.003;
            renderLineBox(poseStack, lines, new AABB(x0, y0, z0, x1, y1, z1),
                    1.0F, 0.85F, 0.35F, 1.0F);
        }
        poseStack.popPose();
    }

    /** 1.21.11 起 ShapeRenderer 改为按 VoxelShape 渲染线段，这里把 AABB 包成形状。 */
    private static void renderLineBox(PoseStack poseStack, VertexConsumer lines, AABB box,
            float r, float g, float b, float a) {
        int color = ((int) (a * 255.0F) << 24) | ((int) (r * 255.0F) << 16)
                | ((int) (g * 255.0F) << 8) | (int) (b * 255.0F);
        ShapeRenderer.renderShape(poseStack, lines, Shapes.create(box), 0.0, 0.0, 0.0, color, 1.0F);
    }

    private static AABB cellBox(BlockPos pos) {
        return new AABB(pos.getX() - 0.003, pos.getY() - 0.003, pos.getZ() - 0.003,
                pos.getX() + 1.003, pos.getY() + 1.003, pos.getZ() + 1.003);
    }

    /** 游戏内常驻提示：模式说明 + 两个角点的坐标与方块/空气。 */
    public static void render(GuiGraphics graphics) {
        if (!active || graphics == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null || mc.player == null) {
            return;
        }
        Font font = mc.font;
        int centerX = graphics.guiWidth() / 2;
        int y = graphics.guiHeight() - 74;
        graphics.fill(centerX - 170, y - 4, centerX + 170, y + 42, 0x66000000);
        graphics.drawCenteredString(font,
                Component.literal("选区模式 · 中键点两个角点 · 右键确认导出"),
                centerX, y, 0xFFFFD700);
        graphics.drawCenteredString(font,
                Component.literal("指向：" + describe(mc, aimed)), centerX, y + 11, 0xFFB8E8FF);
        graphics.drawCenteredString(font,
                Component.literal("A：" + describe(mc, cornerA)), centerX, y + 21, 0xFF9FE8FF);
        graphics.drawCenteredString(font,
                Component.literal("B：" + describe(mc, cornerB)), centerX, y + 31, 0xFFFFC182);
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
