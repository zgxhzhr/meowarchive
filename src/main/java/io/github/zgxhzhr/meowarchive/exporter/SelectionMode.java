package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.SelectionExportScreen;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.RayTraceFluidMode;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.text.TextComponentString;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

/**
 * 选区模式：手持喵呜机中键点两个角点，右键弹出导出确认页。
 *
 * <p>选点不要求命中方块：准星指着空气时，取准星方向上可达距离内的那一格，
 * 并在提示与 HUD「指向」行里标明“空气”。两个角点确定后由 RenderWorldLastEvent
 * 用实时发光线框勾勒包围盒（旧版没有 RenderType.lines，直接走 GL 线段），
 * 右键进入 {@link SelectionExportScreen}。
 *
 * <p>由 {@link io.github.zgxhzhr.meowarchive.exporter.client.ClientEvents} 的客户端 tick 最前面接管，
 * 早于中键拾取与右键使用。
 */
public final class SelectionMode {
    private static final float[] AIM_COLOR = {0.42F, 0.95F, 1.0F, 1.0F};
    private static final float[] CORNER_A_COLOR = {0.55F, 0.85F, 1.0F, 1.0F};
    private static final float[] CORNER_B_COLOR = {1.0F, 0.72F, 0.38F, 1.0F};
    private static final float[] BOX_COLOR = {0.42F, 1.0F, 0.72F, 1.0F};

    private static boolean active;
    private static BlockPos cornerA;
    private static BlockPos cornerB;
    /** 准星当前指向的格子（用于 HUD「指向」行）。 */
    private static BlockPos aimed;
    private static boolean wasMiddle;
    private static boolean wasRight;
    /** 选区期间临时解绑右键使用与中键拾取，避免选点顺带放置方块或换掉手持物品。 */
    private static net.minecraft.client.util.InputMappings.Input useBackup;
    private static net.minecraft.client.util.InputMappings.Input pickBackup;
    private static boolean useSuppressed;
    private static boolean useUnavailable;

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
            mc.player.sendStatusMessage(new TextComponentString(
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
            aimed = null;
            wasMiddle = false;
            wasRight = false;
            return false;
        }
        if (mc.player == null || mc.world == null) {
            end();
            return false;
        }
        // 选区过程中右键不放置方块、中键不换物品
        suppressUse(mc, true);

        long handle = mc.mainWindow == null ? 0L : mc.mainWindow.getHandle();
        boolean middle = handle != 0L
                && GLFW.glfwGetMouseButton(handle, GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS;
        boolean right = handle != 0L
                && GLFW.glfwGetMouseButton(handle, GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS;
        boolean middleEdge = middle && !wasMiddle;
        boolean rightEdge = right && !wasRight;
        wasMiddle = middle;
        wasRight = right;

        // 界面打开时只保持按键抑制，不再读取点击
        if (mc.currentScreen != null) {
            aimed = null;
            return true;
        }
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
        BlockPos pos = aimed != null ? aimed : aimedPos(mc);
        if (pos == null) {
            return;
        }
        boolean second = cornerA != null;
        if (cornerA == null) {
            cornerA = pos;
        } else {
            cornerB = pos;
        }
        IBlockState state = mc.world.getBlockState(pos);
        String label = second ? "角点 B" : "角点 A";
        String where = pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
        String text = state.isAir()
                ? label + "（空气）：" + where
                : label + "：" + where + " · "
                        + net.minecraft.client.resources.I18n.format(state.getBlock().getTranslationKey());
        if (mc.player != null) {
            mc.player.sendStatusMessage(new TextComponentString(text), false);
        }
    }

    /**
     * 准星指向的格子：自己打一条射线，避免准星被实体挡住或 hitResult 还是上一帧的。
     * 没打到方块时才沿视线取可达距离内的一格，HUD 会标明那是空气。
     */
    private static BlockPos aimedPos(Minecraft mc) {
        if (mc.player == null || mc.world == null) {
            return null;
        }
        double reach = Math.max(1.0, mc.playerController == null ? 4.5
                : mc.playerController.getBlockReachDistance());
        Vec3d eye = mc.player.getEyePosition(1.0F);
        Vec3d look = mc.player.getLook(1.0F);
        Vec3d end = eye.add(look.scale(reach));
        RayTraceResult hit = mc.world.rayTraceBlocks(eye, end, RayTraceFluidMode.NEVER);
        if (hit != null && hit.type == RayTraceResult.Type.BLOCK && hit.getBlockPos() != null) {
            return hit.getBlockPos();
        }
        Vec3d tail = eye.add(look.scale(Math.max(1.0, reach - 0.5)));
        return new BlockPos(Math.floor(tail.x), Math.floor(tail.y), Math.floor(tail.z));
    }

    private static void openConfirm(Minecraft mc) {
        if (cornerA == null || cornerB == null) {
            if (mc.player != null) {
                mc.player.sendStatusMessage(new TextComponentString(
                        "还没选够两个角点：中键再点一次"), true);
            }
            return;
        }
        mc.displayGuiScreen(new SelectionExportScreen(cornerA, cornerB));
    }

    // ------------------------------------------------------------------ 世界内发光线框

    /** 由 ClientEvents 的 RenderWorldLastEvent 调用：用 GL 线段画发光线框（不依赖新版 RenderType）。 */
    public static void renderWorld(Minecraft mc, float partialTicks) {
        if (!active || mc.world == null || mc.player == null || mc.currentScreen != null) {
            return;
        }
        double camX = mc.getRenderManager().viewerPosX;
        double camY = mc.getRenderManager().viewerPosY;
        double camZ = mc.getRenderManager().viewerPosZ;
        GL11.glPushMatrix();
        GL11.glTranslated(-camX, -camY, -camZ);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        // 准星指向的单格：先画一层宽发光，再画亮芯
        if (aimed != null && !aimed.equals(cornerA) && !aimed.equals(cornerB)) {
            glowBox(aimed.getX(), aimed.getY(), aimed.getZ(),
                    aimed.getX() + 1.0, aimed.getY() + 1.0, aimed.getZ() + 1.0, AIM_COLOR, 0.0);
        }
        if (cornerA != null) {
            glowBox(cornerA.getX(), cornerA.getY(), cornerA.getZ(),
                    cornerA.getX() + 1.0, cornerA.getY() + 1.0, cornerA.getZ() + 1.0,
                    CORNER_A_COLOR, 0.002);
        }
        if (cornerB != null) {
            glowBox(cornerB.getX(), cornerB.getY(), cornerB.getZ(),
                    cornerB.getX() + 1.0, cornerB.getY() + 1.0, cornerB.getZ() + 1.0,
                    CORNER_B_COLOR, 0.002);
        }
        if (cornerA != null && cornerB != null) {
            double x0 = Math.min(cornerA.getX(), cornerB.getX());
            double y0 = Math.min(cornerA.getY(), cornerB.getY());
            double z0 = Math.min(cornerA.getZ(), cornerB.getZ());
            double x1 = Math.max(cornerA.getX(), cornerB.getX()) + 1.0;
            double y1 = Math.max(cornerA.getY(), cornerB.getY()) + 1.0;
            double z1 = Math.max(cornerA.getZ(), cornerB.getZ()) + 1.0;
            glowBox(x0, y0, z0, x1, y1, z1, BOX_COLOR, 0.004);
        }

        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glLineWidth(1.0F);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glPopMatrix();
    }

    /** 画一层外扩的暗光 + 亮芯线框；旧 GL 下用两条 glLineWidth 近似发光。 */
    private static void glowBox(double x0, double y0, double z0, double x1, double y1, double z1,
                                float[] color, double inflate) {
        double pad = 0.002 + inflate;
        GL11.glLineWidth(4.0F);
        GL11.glColor4f(color[0], color[1], color[2], 0.22F);
        emitBox(x0 - pad, y0 - pad, z0 - pad, x1 + pad, y1 + pad, z1 + pad);
        GL11.glLineWidth(1.6F);
        GL11.glColor4f(color[0], color[1], color[2], 0.95F);
        emitBox(x0 - pad, y0 - pad, z0 - pad, x1 + pad, y1 + pad, z1 + pad);
    }

    private static void emitBox(double x0, double y0, double z0, double x1, double y1, double z1) {
        GL11.glBegin(GL11.GL_LINES);
        // 底面 4 条边
        edge(x0, y0, z0, x1, y0, z0);
        edge(x1, y0, z0, x1, y0, z1);
        edge(x1, y0, z1, x0, y0, z1);
        edge(x0, y0, z1, x0, y0, z0);
        // 顶面 4 条边
        edge(x0, y1, z0, x1, y1, z0);
        edge(x1, y1, z0, x1, y1, z1);
        edge(x1, y1, z1, x0, y1, z1);
        edge(x0, y1, z1, x0, y1, z0);
        // 4 条竖边
        edge(x0, y0, z0, x0, y1, z0);
        edge(x1, y0, z0, x1, y1, z0);
        edge(x1, y0, z1, x1, y1, z1);
        edge(x0, y0, z1, x0, y1, z1);
        GL11.glEnd();
    }

    private static void edge(double x1, double y1, double z1, double x2, double y2, double z2) {
        GL11.glVertex3d(x1, y1, z1);
        GL11.glVertex3d(x2, y2, z2);
    }

    // ------------------------------------------------------------------ HUD

    /** 游戏内常驻提示：模式说明 + 两个角点与准星当前指向。 */
    public static void render(Minecraft mc, int width, int height) {
        if (!active) {
            return;
        }
        if (mc.currentScreen != null || mc.player == null) {
            return;
        }
        int centerX = width / 2;
        int y = height - 74;
        Gui.drawRect(centerX - 170, y - 4, centerX + 170, y + 42, 0xB0141A2E);
        Gui.drawRect(centerX - 170, y - 4, centerX + 170, y - 3, 0xFF5668D4);
        Gui.drawRect(centerX - 170, y + 41, centerX + 170, y + 42, 0xFF5668D4);
        String title = "选区模式 · 中键点两个角点 · 右键确认导出";
        mc.fontRenderer.drawStringWithShadow(title,
                centerX - mc.fontRenderer.getStringWidth(title) / 2, y, 0xFFB8C4FF);
        String lineA = "A：" + describe(mc, cornerA);
        mc.fontRenderer.drawStringWithShadow(lineA,
                centerX - mc.fontRenderer.getStringWidth(lineA) / 2, y + 11, 0xFF9FE8FF);
        String lineB = "B：" + describe(mc, cornerB);
        mc.fontRenderer.drawStringWithShadow(lineB,
                centerX - mc.fontRenderer.getStringWidth(lineB) / 2, y + 21, 0xFFFFC182);
        String lineC = "指向：" + describe(mc, aimed);
        mc.fontRenderer.drawStringWithShadow(lineC,
                centerX - mc.fontRenderer.getStringWidth(lineC) / 2, y + 32, 0xFFE6EBFF);
    }

    private static String describe(Minecraft mc, BlockPos pos) {
        if (pos == null) {
            return "未选";
        }
        String coords = pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
        if (mc.world == null) {
            return coords;
        }
        IBlockState state = mc.world.getBlockState(pos);
        return state.isAir()
                ? coords + "（空气）" : coords + " · " + describeBlockName(state);
    }

    private static String describeBlockName(IBlockState state) {
        return net.minecraft.client.resources.I18n.format(state.getBlock().getTranslationKey());
    }

    /**
     * 选区期间把右键「使用」解绑，退出时还原。
     */
    private static void suppressUse(Minecraft mc, boolean suppress) {
        if (suppress == useSuppressed || useUnavailable || mc.gameSettings == null) {
            return;
        }
        try {
            KeyBinding use = mc.gameSettings.keyBindUseItem;
            KeyBinding pick = mc.gameSettings.keyBindPickBlock;
            if (suppress) {
                useBackup = use.getKey();
                pickBackup = pick.getKey();
                use.bind(net.minecraft.client.util.InputMappings.INPUT_INVALID);
                pick.bind(net.minecraft.client.util.InputMappings.INPUT_INVALID);
            } else {
                if (useBackup != null) {
                    use.bind(useBackup);
                    useBackup = null;
                }
                if (pickBackup != null) {
                    pick.bind(pickBackup);
                    pickBackup = null;
                }
            }
            useSuppressed = suppress;
            KeyBinding.resetKeyBindingArrayAndHash();
        } catch (Throwable ignored) {
            // 失败就放弃解绑，仍靠界面开关兜底
            useUnavailable = true;
        }
    }
}
