package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.BlockPreviewScreen;
import io.github.zgxhzhr.meowarchive.exporter.gui.EntityPreviewScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import org.lwjgl.sdl.SDLMouse;

/**
 * 中键拾取：手持喵呜机时对准实体或方块按鼠标中键，打开对应的单独渲染界面。
 * 26.4 的 MouseHandler 不再暴露中键状态，直接读 SDL 的物理鼠标按键，避免受“选取方块”键位设置影响。
 */
public final class SingleEntityPicker {
    private static boolean wasDown;
    /** 上一次看到的客户端 level，用来识别维度切换。 */
    private static Object lastLevel;

    private SingleEntityPicker() {
    }

    /** 物理鼠标中键是否按下；与键位绑定无关。 */
    private static boolean middleDown() {
        try {
            return (SDLMouse.SDL_GetMouseState(null, null) & SDLMouse.SDL_BUTTON_MMASK) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 必须在原版处理“选取方块”之前调用（Fabric START_CLIENT_TICK / NeoForge ClientTickEvent.Pre）。
     * 命中实体或方块且手持喵呜机时，先吞掉排队的选取点击，再打开界面，避免手里的喵呜机被替换。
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
        // 选区模式优先：中键选角点、右键确认，此时不进入单方块/实体预览
        if (SelectionMode.tick(mc)) {
            return;
        }
        boolean down = middleDown();
        boolean edge = down && !wasDown;
        wasDown = down;

        // 手持喵呜机时吞掉排队的选取点击，避免原版“选取方块”把手里的物品换掉。
        // 键位被解绑时这里没有点击可清，也不影响下面的物理中键检测。
        if (mc.gui.screen() == null && mc.player != null && holding(mc)) {
            while (mc.options.keyPickItem.consumeClick()) {
                // 丢弃这次点击
            }
        }

        if (!edge || mc.gui.screen() != null || mc.player == null) {
            return;
        }
        if (!holding(mc)) {
            return;
        }
        if (!(mc.hitResult instanceof EntityHitResult) && !(mc.hitResult instanceof BlockHitResult)) {
            return;
        }
        openForCrosshair(mc);
    }

    /** 命令入口：对准的实体或方块直接打开对应界面。 */
    public static void openForCrosshair() {
        openForCrosshair(Minecraft.getInstance());
    }

    private static void openForCrosshair(Minecraft mc) {
        if (mc.level == null) {
            return;
        }
        if (mc.hitResult instanceof EntityHitResult hit) {
            mc.gui.setScreen(new EntityPreviewScreen(hit.getEntity()));
        } else if (mc.hitResult instanceof BlockHitResult hit) {
            mc.gui.setScreen(blockScreen(mc, hit.getBlockPos()));
        }
    }

    /** 打开前把方块实体 NBT 拷贝出来，避免界面打开后世界里的方块变化影响预览。 */
    private static Screen blockScreen(Minecraft mc, BlockPos pos) {
        BlockState state = mc.level.getBlockState(pos);
        BlockEntity blockEntity = mc.level.getBlockEntity(pos);
        CompoundTag tag = null;
        if (blockEntity != null) {
            try {
                tag = blockEntity.saveWithFullMetadata(mc.level.registryAccess());
            } catch (Throwable ignored) {
                tag = null;
            }
        }
        return new BlockPreviewScreen(state, pos, tag);
    }

    private static boolean holding(Minecraft mc) {
        return mc.player.getMainHandItem().is(ModItems.MIAO_WU_JI)
                || mc.player.getOffhandItem().is(ModItems.MIAO_WU_JI);
    }

}
