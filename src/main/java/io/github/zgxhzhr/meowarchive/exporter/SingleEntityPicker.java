package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.BlockPreviewScreen;
import io.github.zgxhzhr.meowarchive.exporter.gui.EntityPreviewScreen;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import org.lwjgl.input.Mouse;

/**
 * 中键拾取：手持喵呜机时对准实体或方块按鼠标中键，打开对应的单独渲染界面。
 * 用直接读 LWJGL2 鼠标状态 + 边沿检测实现，不依赖按键映射，也不需要 mixin。
 */
public final class SingleEntityPicker {
    private static boolean wasDown;

    private SingleEntityPicker() {
    }

    /**
     * 必须在原版处理“选取方块”之前调用（ClientTickEvent START 阶段）。
     * 命中实体或方块且手持喵呜机时，先清空准星命中避免创造模式拿到刷怪蛋/方块，再打开界面。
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
        RayTraceResult hit = mc.objectMouseOver;
        if (hit == null) {
            return;
        }
        if (hit.typeOfHit == RayTraceResult.Type.ENTITY && hit.entityHit != null) {
            Entity target = hit.entityHit;
            // 原版的创造模式中键选取方块在同一 tick 的鼠标事件循环里处理，
            // 这里先清掉准星命中，让它找不到实体，避免手里的喵呜机被换成刷怪蛋。
            mc.objectMouseOver = null;
            mc.displayGuiScreen(new EntityPreviewScreen(target));
        } else if (hit.typeOfHit == RayTraceResult.Type.BLOCK) {
            BlockPos pos = hit.getBlockPos();
            IBlockState state = mc.world == null ? null : mc.world.getBlockState(pos);
            if (state == null) {
                return;
            }
            NBTTagCompound tag = tileTag(mc, pos);
            // 方块命中同样要清掉，避免创造模式把喵呜机换成方块物品。
            mc.objectMouseOver = null;
            mc.displayGuiScreen(new BlockPreviewScreen(state, pos, tag));
        }
    }

    /** 命令入口：对准的实体或方块直接打开对应界面（方块优先于实体）。 */
    public static void openForCrosshair() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.world == null) {
            return;
        }
        RayTraceResult hit = mc.objectMouseOver;
        if (hit == null) {
            return;
        }
        if (hit.typeOfHit == RayTraceResult.Type.BLOCK) {
            BlockPos pos = hit.getBlockPos();
            IBlockState state = mc.world.getBlockState(pos);
            mc.displayGuiScreen(new BlockPreviewScreen(state, pos, tileTag(mc, pos)));
        } else if (hit.typeOfHit == RayTraceResult.Type.ENTITY && hit.entityHit != null) {
            mc.displayGuiScreen(new EntityPreviewScreen(hit.entityHit));
        }
    }

    private static boolean holding(Minecraft mc) {
        if (mc.player == null) {
            return false;
        }
        return mc.player.getHeldItemMainhand().getItem() == ModItems.MIAO_WU_JI
                || mc.player.getHeldItemOffhand().getItem() == ModItems.MIAO_WU_JI;
    }

    /** 把现场方块实体的完整 NBT 拷出来，避免界面打开后世界里的方块变化影响预览。 */
    private static NBTTagCompound tileTag(Minecraft mc, BlockPos pos) {
        try {
            TileEntity tile = mc.world == null ? null : mc.world.getTileEntity(pos);
            if (tile != null) {
                return tile.writeToNBT(new NBTTagCompound());
            }
        } catch (Throwable ignored) {
            // 单个模组方块实体写 NBT 失败时按无方块实体处理
        }
        return null;
    }
}
