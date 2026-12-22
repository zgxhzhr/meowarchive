package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.gui.BlockPreviewScreen;
import io.github.zgxhzhr.meowarchive.exporter.gui.EntityPreviewScreen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import org.lwjgl.glfw.GLFW;

/**
 * 中键拾取：手持喵呜机时对准实体或方块按鼠标中键，打开对应的单独渲染界面。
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
        if (mc.window == null) {
            return;
        }
        // 选区模式优先：中键选角点、右键确认，此时不进入单方块/实体预览
        if (SelectionMode.tick(mc)) {
            return;
        }
        boolean down = GLFW.glfwGetMouseButton(mc.window.getWindow(),
                GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS;
        boolean edge = down && !wasDown;
        wasDown = down;

        // 有些加载器/版本的客户端 tick 事件排在原版处理按键之后，单靠清点击队列拦不住选取方块。
        // 在“手持喵呜机且准星对着实体/方块”时临时解绑中键，等条件消失再还原，保证创造模式不会拿到刷怪蛋/方块。
        boolean suppress = mc.screen == null && mc.player != null && holding(mc)
                && (mc.hitResult instanceof EntityHitResult || mc.hitResult instanceof BlockHitResult);
        suppressPickKey(mc, suppress);

        if (!edge || mc.screen != null || mc.player == null) {
            return;
        }
        if (!holding(mc)) {
            return;
        }
        if (!(mc.hitResult instanceof EntityHitResult) && !(mc.hitResult instanceof BlockHitResult)) {
            return;
        }
        // 事件排在原版之前的加载器：点击已经进了队列，这里再清一次
        while (mc.options.keyPickItem.consumeClick()) {
            // 丢弃这次点击
        }
        openForCrosshair(mc);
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
                Object unknown = unknownKey(field.getType());
                if (unknown == null) {
                    pickKeyUnavailable = true;
                    return;
                }
                pickKeyBackup = field.get(mc.options.keyPickItem);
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
     * 各版本 KeyMapping 没有公开的 getKey()，字段名在加载器运行时也不同。
     * 这里按类型找可写的按键字段（1.14.4 为 InputConstants$Key / InputMappings$Input），不依赖字段名。
     */
    private static java.lang.reflect.Field pickKeyField() {
        if (pickKeyField != null) {
            return pickKeyField;
        }
        for (java.lang.reflect.Field field : KeyMapping.class.getDeclaredFields()) {
            String typeName = field.getType().getName();
            boolean keyType = "com.mojang.blaze3d.platform.InputConstants$Key".equals(typeName)
                    || "net.minecraft.client.util.InputMappings$Input".equals(typeName);
            if (keyType && !java.lang.reflect.Modifier.isFinal(field.getModifiers())) {
                field.setAccessible(true);
                pickKeyField = field;
                return field;
            }
        }
        return null;
    }

    /** 反射取 InputConstants.UNKNOWN（MCP 叫 InputMappings.UNKNOWN），避开两边包名差异。 */
    private static Object unknownKey(Class<?> keyType) {
        String[] owners = {
                "com.mojang.blaze3d.platform.InputConstants",
                "net.minecraft.client.util.InputMappings",
        };
        for (String owner : owners) {
            try {
                Object value = Class.forName(owner).getField("UNKNOWN").get(null);
                if (value != null && keyType.isInstance(value)) {
                    return value;
                }
            } catch (Throwable ignored) {
                // 换下一个候选类名
            }
        }
        return null;
    }

    /** 命令入口：对准的实体或方块直接打开对应界面。 */
    public static void openForCrosshair() {
        openForCrosshair(Minecraft.getInstance());
    }

    private static void openForCrosshair(Minecraft mc) {
        if (mc.level == null) {
            return;
        }
        if (mc.hitResult instanceof EntityHitResult) {
            mc.setScreen(new EntityPreviewScreen(((EntityHitResult) mc.hitResult).getEntity()));
        } else if (mc.hitResult instanceof BlockHitResult) {
            mc.setScreen(blockScreen(mc, ((BlockHitResult) mc.hitResult).getBlockPos()));
        }
    }

    /** 打开前把方块实体 NBT 拷贝出来，避免界面打开后世界里的方块变化影响预览。 */
    private static BlockPreviewScreen blockScreen(Minecraft mc, BlockPos pos) {
        BlockState state = mc.level.getBlockState(pos);
        BlockEntity blockEntity = mc.level.getBlockEntity(pos);
        CompoundTag tag = null;
        if (blockEntity != null) {
            try {
                tag = blockEntity.save(new CompoundTag());
            } catch (Throwable ignored) {
                tag = null;
            }
        }
        return new BlockPreviewScreen(state, pos, tag);
    }

    private static boolean holding(Minecraft mc) {
        return mc.player.getMainHandItem().getItem() == ModItems.MIAO_WU_JI
                || mc.player.getOffhandItem().getItem() == ModItems.MIAO_WU_JI;
    }
}
