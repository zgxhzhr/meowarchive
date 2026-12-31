package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class NeighborStatesTest {
    @Test void settlesConnectionsFromRealNeighbours() {
        TestRegistries.vanilla();
        BlockPos pos = new BlockPos(10, 64, 10);
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        blocks.put(pos, Blocks.OAK_FENCE.defaultBlockState());
        blocks.put(pos.offset(1, 0, 0), Blocks.STONE.defaultBlockState());
        blocks.put(pos.offset(-1, 0, 0), Blocks.STONE.defaultBlockState());
        LevelAccessor level = world(blocks, new AtomicBoolean());
        LevelAccessor view = NeighborStates.readOnly(level);

        BlockState settled = NeighborStates.settle(view, pos, blocks.get(pos));
        // 东西两边都是完整方块，都应连上；南北是空气，保持不连。
        assertTrue(settled.getValue(BlockStateProperties.EAST));
        assertTrue(settled.getValue(BlockStateProperties.WEST));
        assertFalse(settled.getValue(BlockStateProperties.NORTH));
        assertFalse(settled.getValue(BlockStateProperties.SOUTH));
        // 只读视图不写回世界。
        assertEquals(Blocks.OAK_FENCE.defaultBlockState(), blocks.get(pos));
    }

    @Test void skipsBlocksWithoutNeighbourShape() {
        TestRegistries.vanilla();
        assertFalse(NeighborStates.reactive(Blocks.STONE));
        assertFalse(NeighborStates.reactive(Blocks.DIRT));
        assertTrue(NeighborStates.reactive(Blocks.OAK_FENCE));
        assertTrue(NeighborStates.reactive(Blocks.IRON_BARS));
        assertTrue(NeighborStates.reactive(Blocks.OAK_STAIRS));
    }

    @Test void readOnlyViewSwallowsTickScheduling() {
        TestRegistries.vanilla();
        BlockPos pos = new BlockPos(0, 64, 0);
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        blocks.put(pos, Blocks.OAK_LEAVES.defaultBlockState());
        AtomicBoolean mutated = new AtomicBoolean();
        LevelAccessor view = NeighborStates.readOnly(world(blocks, mutated));

        // 原版 updateShape 会给水logged树叶/树叶安排方块刻，采样视图必须吞掉这类写操作。
        view.scheduleTick(pos, Blocks.WATER, 5);
        assertFalse(mutated.get());
        assertEquals(Blocks.OAK_LEAVES.defaultBlockState(), view.getBlockState(pos));
    }

    private static LevelAccessor world(Map<BlockPos, BlockState> blocks, AtomicBoolean mutated) {
        return (LevelAccessor) Proxy.newProxyInstance(LevelAccessor.class.getClassLoader(),
                new Class<?>[]{LevelAccessor.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getBlockState":
                            return blocks.getOrDefault(args[0], Blocks.AIR.defaultBlockState());
                        case "getFluidState":
                            return blocks.getOrDefault(args[0], Blocks.AIR.defaultBlockState()).getFluidState();
                        case "isEmptyBlock":
                            return blocks.getOrDefault(args[0], Blocks.AIR.defaultBlockState()).isAir();
                        case "scheduleTick":
                            mutated.set(true);
                            return null;
                        case "isInsideBuildHeight":
                            return true;
                        case "getMinBuildHeight":
                            return -64;
                        case "getMaxBuildHeight":
                            return 320;
                        case "getHeight":
                            return 384;
                        default:
                            break;
                    }
                    Class<?> type = method.getReturnType();
                    if (type == boolean.class) return false;
                    if (type == int.class) return 0;
                    if (type == long.class) return 0L;
                    if (type == float.class) return 0f;
                    if (type == double.class) return 0d;
                    return null;
                });
    }
}
