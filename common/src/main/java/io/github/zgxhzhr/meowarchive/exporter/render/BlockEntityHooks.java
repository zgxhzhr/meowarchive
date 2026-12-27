package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 1.14.4 各方块实体创建入口的兼容层。
 *
 * <p>原版 / Fabric 的 {@code EntityBlock#newBlockEntity(BlockGetter)} 与 Forge 的
 * {@code ITileEntityProvider#newBlockEntity(IBlockReader)} 都只接收世界，没有方块状态，
 * 无法按状态判断这一格是否真的会创建实体。Forge 在自己的
 * {@code IForgeBlockState} 上额外提供 {@code hasTileEntity()} 与
 * {@code createTileEntity(IBlockReader)}，这两个入口带有方块状态，可以按状态判空。
 *
 * <p>common 代码同时编译到 Fabric，不能直接引用 Forge 扩展类型，因此这里以方法名反射调用；
 * 方法不存在时返回不可用，调用方保留原来的回退路径。Forge 的扩展方法不属于 SRG 重混淆成员，
 * 在开发和生产环境中都保持原名。
 */
final class BlockEntityHooks {
    /** createTileEntity 的调用结果：区分入口不可用、工厂抛错、明确返回空和成功创建。 */
    static final class Creation {
        final boolean available;
        final boolean failed;
        final Object entity;

        Creation(boolean available, boolean failed, Object entity) {
            this.available = available;
            this.failed = failed;
            this.entity = entity;
        }
    }

    private BlockEntityHooks() {
    }

    /**
     * @return 方块状态按状态判断是否有方块实体；当前运行环境没有该接口时返回 null
     */
    static Boolean hasTileEntity(BlockState state) {
        if (state == null) {
            return null;
        }
        Method method = findMethod(state.getClass(), "hasTileEntity", 0);
        if (method == null) {
            return null;
        }
        try {
            Object result = method.invoke(state);
            return result instanceof Boolean ? (Boolean) result : null;
        } catch (InvocationTargetException failure) {
            ExporterLog.LOG.debug("方块状态 hasTileEntity 调用失败 {}: {}", state, failure.getCause());
            return null;
        } catch (Throwable failure) {
            ExporterLog.LOG.debug("方块状态 hasTileEntity 不可用 {}: {}", state, failure.toString());
            return null;
        }
    }

    /**
     * 调用方块状态自己的实体工厂。只有确实找到并按状态调用成功才能据此判空。
     */
    static Creation createTileEntity(BlockState state, Object world) {
        if (state == null) {
            return new Creation(false, false, null);
        }
        Method method = findMethod(state.getClass(), "createTileEntity", 1);
        if (method == null) {
            return new Creation(false, false, null);
        }
        try {
            Object entity = method.invoke(state, world);
            return new Creation(true, false, entity);
        } catch (InvocationTargetException failure) {
            ExporterLog.LOG.debug("方块状态 createTileEntity 调用失败 {}: {}", state, failure.getCause());
            return new Creation(true, true, null);
        } catch (Throwable failure) {
            // 参数类型不匹配等也按工厂不可用处理，让调用方回退，不能误判为明确为空。
            ExporterLog.LOG.debug("方块状态 createTileEntity 不可用 {}: {}", state, failure.toString());
            return new Creation(false, true, null);
        }
    }

    /** Forge 的接口默认方法在运行期才注入，按方法名与参数个数查找，避免依赖加载器专属类型。 */
    private static Method findMethod(Class<?> owner, String name, int parameterCount) {
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            Method[] methods;
            try {
                methods = type.getMethods();
            } catch (Throwable failure) {
                continue;
            }
            for (Method method : methods) {
                if (!method.getName().equals(name)
                        || method.getParameterTypes().length != parameterCount) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                } catch (Throwable ignored) {
                    // 公开方法不需要 setAccessible；访问失败时交给 invoke 处理。
                }
                return method;
            }
        }
        return null;
    }
}
