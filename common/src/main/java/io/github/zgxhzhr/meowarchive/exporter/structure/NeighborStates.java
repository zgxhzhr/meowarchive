package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 地貌采样时按邻居重新结算方块状态。
 *
 * <p>世界生成、结构模板贴放等阶段会跳过邻居更新（例如只以 flags=2 写入方块），
 * 存档里因此留下“尚未连接”的旧状态：暮色森林的荆棘与力场方块、原版的栅栏/围墙/铁栏杆/
 * 楼梯等都由 {@code updateShape} 依据邻居补全连接或形状属性。直接读区块只能拿到这份旧状态，
 * 与结构预览在临时维度里触发邻居更新后的外观不一致。</p>
 *
 * <p>这里对真实世界做只读视图，再走一遍原版 {@code Block.updateFromNeighbourShapes}：
 * 不写回方块、不安排方块刻，避免采样反过来改动存档。</p>
 */
final class NeighborStates {
    /** 方块是否重写了 updateShape；按参数签名识别，不依赖会被混淆的方法名。 */
    private static final Map<Block, Boolean> REACTIVE = new ConcurrentHashMap<>();

    private NeighborStates() {}

    /** 只读视图：吞掉 scheduleTick 等返回 void 的写操作，其余查询委托给真实世界。 */
    static LevelAccessor readOnly(LevelAccessor level) {
        return (LevelAccessor) Proxy.newProxyInstance(LevelAccessor.class.getClassLoader(),
                new Class<?>[]{LevelAccessor.class}, (proxy, method, args) -> {
                    Class<?> type = method.getReturnType();
                    if (type == void.class) {
                        return null;
                    }
                    // 采样不生成区域外的区块：邻居落在未加载区块时按空气处理，避免顺手生成一圈外围区块。
                    if (type == BlockState.class && args != null && args.length == 1
                            && args[0] instanceof BlockPos
                            && level instanceof net.minecraft.server.level.ServerLevel
                            && !((net.minecraft.server.level.ServerLevel) level).hasChunkAt((BlockPos) args[0])) {
                        return Blocks.AIR.defaultBlockState();
                    }
                    try {
                        return method.invoke(level, args);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }

    /** 只有会随邻居变化的方块才重新结算，其余状态原样返回。 */
    static BlockState settle(LevelAccessor view, BlockPos pos, BlockState state) {
        return reactive(state.getBlock()) ? Block.updateFromNeighbourShapes(state, view, pos) : state;
    }

    /**
     * 方块是否带上下东西南北六个布尔连接属性。
     *
     * <p>不直接引用 {@code PipeBlock/FourWayBlock.PROPERTY_BY_DIRECTION}：1.16.5 Forge 的 MCP
     * 映射里它是 {@code FourWayBlock} 的 protected 字段，而 Fabric 映射里是 public 字段。
     * 属性名是运行期字符串，两套映射一致，按名称核对六个方向的布尔属性即可，语义等价且跨加载器可用。</p>
     */
    static boolean sixWay(BlockState state) {
        int directions = 0;
        for (java.util.Map.Entry<?, ?> entry : state.getValues().entrySet()) {
            if (!(entry.getValue() instanceof Boolean)) continue;
            String name;
            try {
                name = (String) entry.getKey().getClass().getMethod("getName").invoke(entry.getKey());
            } catch (Throwable ignored) {
                continue;
            }
            if ("down".equals(name) || "up".equals(name) || "north".equals(name)
                    || "south".equals(name) || "east".equals(name) || "west".equals(name)) {
                directions++;
            }
        }
        return directions == 6;
    }

    static boolean reactive(Block block) {
        Boolean known = REACTIVE.get(block);
        if (known != null) {
            return known;
        }
        boolean found = false;
        try {
            // 基类 Block/BlockBehaviour 自带的默认 updateShape 不改变任何属性，扫到 Block 为止即可。
            // （1.14/1.15 没有 BlockBehaviour，1.16+ 的 Block 继承自它，统一以 Block 为界最省事。）
            for (Class<?> type = block.getClass(); type != null && type != Object.class
                    && type != Block.class; type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if (shapesWithNeighbours(method)) {
                        found = true;
                        break;
                    }
                }
                if (found) {
                    break;
                }
            }
        } catch (Throwable ignored) {
            // 个别类型信息不可读时保留原状态，不影响导出。
        }
        REACTIVE.put(block, found);
        return found;
    }

    /**
     * 是否为按邻居重算形状的方法。
     * 1.14–1.21.x：{@code updateShape(BlockState, Direction, BlockState, LevelAccessor, BlockPos, BlockPos)}；
     * 26.x 改为 8 个参数（多了 LevelReader、ScheduledTickAccess、RandomSource，去掉 Direction 前置）。
     * 这里只按参数位置与能引用到的类型判断，避免引用旧版本不存在的类型。
     */
    private static boolean shapesWithNeighbours(Method method) {
        if (method.getReturnType() != BlockState.class) {
            return false;
        }
        Class<?>[] args = method.getParameterTypes();
        if (args.length == 6) {
            return args[0] == BlockState.class && args[1] == Direction.class
                    && args[2] == BlockState.class && args[3] == LevelAccessor.class
                    && args[4] == BlockPos.class && args[5] == BlockPos.class;
        }
        return args.length == 8 && args[0] == BlockState.class
                && args[3] == BlockPos.class && args[4] == Direction.class
                && args[5] == BlockPos.class && args[6] == BlockState.class;
    }
}
