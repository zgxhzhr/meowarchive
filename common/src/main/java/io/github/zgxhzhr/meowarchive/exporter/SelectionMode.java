package io.github.zgxhzhr.meowarchive.exporter;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.zgxhzhr.meowarchive.exporter.gui.SelectionExportScreen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.TextComponent;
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
            mc.player.displayClientMessage(new TextComponent(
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
        if (mc.window == null) {
            return true;
        }
        // 选区过程中右键不放置方块、中键不换物品
        suppressUse(mc, true);
        while (mc.options.keyPickItem.consumeClick()) {
            // 丢弃这次中键拾取
        }

        boolean middle = GLFW.glfwGetMouseButton(mc.window.getWindow(),
                GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS;
        boolean right = GLFW.glfwGetMouseButton(mc.window.getWindow(),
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
            mc.player.displayClientMessage(new TextComponent(text), false);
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
        // 1.20.1 没有 Player#blockInteractionRange，交互距离取游戏模式给出的拾取距离
        double reach = Math.max(1.0, mc.gameMode == null ? 4.5 : mc.gameMode.getPickRange());
        Vec3 eye = mc.player.getEyePosition(1.0F);
        Vec3 end = eye.add(mc.player.getLookAngle().scale(reach));
        net.minecraft.world.phys.BlockHitResult hit = mc.level.clip(
                new net.minecraft.world.level.ClipContext(eye, end,
                        net.minecraft.world.level.ClipContext.Block.OUTLINE,
                        net.minecraft.world.level.ClipContext.Fluid.NONE, mc.player));
        if (hit.getType() == HitResult.Type.BLOCK) {
            return hit.getBlockPos();
        }
        return new BlockPos(eye.add(mc.player.getLookAngle().scale(Math.max(1.0, reach - 0.5))));
    }

    private static void openConfirm(Minecraft mc) {
        if (cornerA == null || cornerB == null) {
            if (mc.player != null) {
                mc.player.displayClientMessage(new TextComponent(
                        "还没选够两个角点：中键再点一次"), true);
            }
            return;
        }
        mc.setScreen(new SelectionExportScreen(cornerA, cornerB));
    }

    /** 由各加载器的世界渲染末阶段调用：自动取当前摄像机位置后画框线。 */
    public static void renderWorldLast() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameRenderer == null) {
            return;
        }
        renderWorld(mc.gameRenderer.getMainCamera().getPosition());
    }

    /**
     * 世界渲染阶段画框线：准星指向格（青白）、已选角点 A/B 与整体包围盒。
     * 1.14.4 没有 RenderType.lines / VertexConsumer 世界线框管线，这里直接用固定管线画
     * 不受光照影响的亮色线段（关闭光照与深度测试，保证黑暗处与空气格也能看清）。
     */
    public static void renderWorld(Vec3 cameraPos) {
        if (!active) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null || mc.level == null || cameraPos == null) {
            return;
        }
        com.mojang.blaze3d.platform.GlStateManager.pushMatrix();
        com.mojang.blaze3d.platform.GlStateManager.translatef(
                (float) -cameraPos.x, (float) -cameraPos.y, (float) -cameraPos.z);
        if (aimed != null) {
            drawGlowBox(cellBox(aimed), 0.45F, 1.0F, 0.95F);
        }
        if (cornerA != null) {
            drawGlowBox(cellBox(cornerA), 0.55F, 0.9F, 1.0F);
        }
        if (cornerB != null) {
            drawGlowBox(cellBox(cornerB), 1.0F, 0.72F, 0.35F);
        }
        if (cornerA != null && cornerB != null) {
            double x0 = Math.min(cornerA.getX(), cornerB.getX()) - 0.003;
            double y0 = Math.min(cornerA.getY(), cornerB.getY()) - 0.003;
            double z0 = Math.min(cornerA.getZ(), cornerB.getZ()) - 0.003;
            double x1 = Math.max(cornerA.getX(), cornerB.getX()) + 1.003;
            double y1 = Math.max(cornerA.getY(), cornerB.getY()) + 1.003;
            double z1 = Math.max(cornerA.getZ(), cornerB.getZ()) + 1.003;
            drawGlowBox(new AABB(x0, y0, z0, x1, y1, z1), 1.0F, 0.85F, 0.35F);
        }
        com.mojang.blaze3d.platform.GlStateManager.popMatrix();
    }

    private static void drawGlowBox(AABB box, float r, float g, float b) {
        com.mojang.blaze3d.platform.GlStateManager.enableBlend();
        org.lwjgl.opengl.GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
        com.mojang.blaze3d.platform.GlStateManager.disableTexture();
        com.mojang.blaze3d.platform.GlStateManager.disableLighting();
        com.mojang.blaze3d.platform.GlStateManager.disableDepthTest();
        org.lwjgl.opengl.GL11.glLineWidth(2.0F);
        com.mojang.blaze3d.platform.GlStateManager.color4f(r, g, b, 1.0F);
        org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_LINES);
        edge(box.minX, box.minY, box.minZ, box.maxX, box.minY, box.minZ);
        edge(box.maxX, box.minY, box.minZ, box.maxX, box.minY, box.maxZ);
        edge(box.maxX, box.minY, box.maxZ, box.minX, box.minY, box.maxZ);
        edge(box.minX, box.minY, box.maxZ, box.minX, box.minY, box.minZ);
        edge(box.minX, box.maxY, box.minZ, box.maxX, box.maxY, box.minZ);
        edge(box.maxX, box.maxY, box.minZ, box.maxX, box.maxY, box.maxZ);
        edge(box.maxX, box.maxY, box.maxZ, box.minX, box.maxY, box.maxZ);
        edge(box.minX, box.maxY, box.maxZ, box.minX, box.maxY, box.minZ);
        edge(box.minX, box.minY, box.minZ, box.minX, box.maxY, box.minZ);
        edge(box.maxX, box.minY, box.minZ, box.maxX, box.maxY, box.minZ);
        edge(box.maxX, box.minY, box.maxZ, box.maxX, box.maxY, box.maxZ);
        edge(box.minX, box.minY, box.maxZ, box.minX, box.maxY, box.maxZ);
        org.lwjgl.opengl.GL11.glEnd();
        org.lwjgl.opengl.GL11.glLineWidth(1.0F);
        com.mojang.blaze3d.platform.GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        com.mojang.blaze3d.platform.GlStateManager.enableDepthTest();
        com.mojang.blaze3d.platform.GlStateManager.enableTexture();
        com.mojang.blaze3d.platform.GlStateManager.disableBlend();
    }

    private static void edge(double x1, double y1, double z1, double x2, double y2, double z2) {
        org.lwjgl.opengl.GL11.glVertex3d(x1, y1, z1);
        org.lwjgl.opengl.GL11.glVertex3d(x2, y2, z2);
    }

    private static AABB cellBox(BlockPos pos) {
        return new AABB(pos.getX() - 0.003, pos.getY() - 0.003, pos.getZ() - 0.003,
                pos.getX() + 1.003, pos.getY() + 1.003, pos.getZ() + 1.003);
    }

    /** 游戏内常驻提示：模式说明 + 两个角点的坐标与方块/空气。 */
    public static void render() {
        if (!active) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null || mc.player == null) {
            return;
        }
        int centerX = mc.window.getGuiScaledWidth() / 2;
        int y = mc.window.getGuiScaledHeight() - 74;
        Font font = mc.font;
        net.minecraft.client.gui.GuiComponent.fill(
                centerX - 170, y - 4, centerX + 170, y + 42, 0x66000000);
        font.drawShadow("选区模式 · 中键点两个角点 · 右键确认导出",
                centerX - font.width("选区模式 · 中键点两个角点 · 右键确认导出") / 2.0F, y, 0xFFFFD700);
        String aimedLine = "指向：" + describe(mc, aimed);
        font.drawShadow(aimedLine, centerX - font.width(aimedLine) / 2.0F, y + 11, 0xFFB8E8FF);
        String aLine = "A：" + describe(mc, cornerA);
        font.drawShadow(aLine, centerX - font.width(aLine) / 2.0F, y + 21, 0xFF9FE8FF);
        String bLine = "B：" + describe(mc, cornerB);
        font.drawShadow(bLine, centerX - font.width(bLine) / 2.0F, y + 31, 0xFFFFC182);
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
