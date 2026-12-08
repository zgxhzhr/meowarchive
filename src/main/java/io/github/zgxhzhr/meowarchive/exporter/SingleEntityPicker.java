package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.BlockPreviewScreen;
import io.github.zgxhzhr.meowarchive.exporter.gui.EntityPreviewScreen;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.client.util.InputMappings;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import org.lwjgl.glfw.GLFW;

/**
 * 中键拾取：手持喵呜机时对准实体或方块按鼠标中键，打开对应的单独渲染界面。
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
     * 命中实体或方块且手持喵呜机时，先吞掉排队的选取点击，再打开界面，避免手里的喵呜机被替换。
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

        RayTraceResult hit = mc.objectMouseOver;
        boolean pickable = hit != null
                && (hit.type == RayTraceResult.Type.ENTITY || hit.type == RayTraceResult.Type.BLOCK);
        // 有些加载器/版本的客户端 tick 事件排在原版处理按键之后，单靠清点击状态拦不住选取方块。
        // 在“手持喵呜机且准星对着实体/方块”时临时解绑中键，等条件消失再还原。
        boolean suppress = mc.currentScreen == null && mc.player != null && holding(mc) && pickable;
        suppressPickKey(mc, suppress);

        if (!edge || mc.currentScreen != null || mc.player == null) {
            return;
        }
        if (!holding(mc) || !pickable) {
            return;
        }
        clearPick(mc);
        if (hit.type == RayTraceResult.Type.ENTITY && hit.entity != null) {
            mc.displayGuiScreen(new EntityPreviewScreen(hit.entity));
        } else if (hit.type == RayTraceResult.Type.BLOCK) {
            BlockPos pos = hit.getBlockPos();
            IBlockState state = mc.world == null ? null : mc.world.getBlockState(pos);
            if (state == null) {
                return;
            }
            mc.displayGuiScreen(new BlockPreviewScreen(state, pos, tileTag(mc, pos)));
        }
    }

    /** 丢弃本 tick 排队的选取方块点击。 */
    private static void clearPick(Minecraft mc) {
        try {
            while (mc.gameSettings.keyBindPickBlock.isPressed()) {
                // 丢弃这次按下的选取方块
            }
            KeyBinding.unPressAllKeys();
        } catch (Throwable ignored) {
            // 清不掉也不影响打开界面
        }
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
                // 本 tick 若已排队一次选取，先消费掉，避免创造模式把手里物品换成刷怪蛋/方块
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

    /** 命令入口：对准的实体或方块直接打开对应界面（方块优先于实体）。 */
    public static void openForCrosshair() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.world == null) {
            return;
        }
        RayTraceResult hit = mc.objectMouseOver;
        if (hit == null) {
            return;
        }
        if (hit.type == RayTraceResult.Type.BLOCK) {
            BlockPos pos = hit.getBlockPos();
            IBlockState state = mc.world.getBlockState(pos);
            mc.displayGuiScreen(new BlockPreviewScreen(state, pos, tileTag(mc, pos)));
        } else if (hit.type == RayTraceResult.Type.ENTITY && hit.entity != null) {
            mc.displayGuiScreen(new EntityPreviewScreen(hit.entity));
        }
    }

    private static boolean holding(Minecraft mc) {
        return mc.player.getHeldItemMainhand().getItem() == ModItems.MIAO_WU_JI
                || mc.player.getHeldItemOffhand().getItem() == ModItems.MIAO_WU_JI;
    }

    /** 把现场方块实体的完整 NBT 拷出来，避免界面打开后世界里的方块变化影响预览。 */
    private static NBTTagCompound tileTag(Minecraft mc, BlockPos pos) {
        try {
            TileEntity tile = mc.world == null ? null : mc.world.getTileEntity(pos);
            if (tile != null) {
                return tile.write(new NBTTagCompound());
            }
        } catch (Throwable ignored) {
            // 单个模组方块实体写 NBT 失败时按无方块实体处理
        }
        return null;
    }
}
