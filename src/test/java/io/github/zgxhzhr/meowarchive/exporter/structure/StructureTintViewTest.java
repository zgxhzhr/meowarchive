package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.block.state.IBlockState;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class StructureTintViewTest {
    private static IBlockState proxyState() {
        return (IBlockState) Proxy.newProxyInstance(IBlockState.class.getClassLoader(),
                new Class<?>[]{IBlockState.class}, new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        Class<?> type = method.getReturnType();
                        if (type == boolean.class) {
                            return Boolean.FALSE;
                        }
                        if (type == int.class) {
                            return Integer.valueOf(0);
                        }
                        if (type == float.class) {
                            return Float.valueOf(0.0F);
                        }
                        return null;
                    }
                });
    }

    @Test
    public void mapsWorldCoordinatesThroughOriginAndLimitsToSnapshot() {
        IBlockState state = proxyState();
        StructureData data = new StructureData(new ResourceLocation("demo", "probe"), 2, 2, 2);
        data.states.add(state);
        data.cells[data.index(1, 1, 1)] = 0;
        StructureTintView view = new StructureTintView(data, 10, 20, 30, null);
        // 结构坐标 (1,1,1) → 世界坐标 (11,21,31)
        assertSame(state, view.stateAt(1, 1, 1));
        assertSame(state, view.getBlockState(new BlockPos(11, 21, 31)));
        // 越界/空位不访问真实世界
        assertNull(view.stateAt(0, 0, 0));
        assertNull(view.stateAt(2, 0, 0));
        assertNull(view.stateAt(0, 2, 0));
        assertNull(view.stateAt(0, 0, 2));
        assertNull(view.stateAt(-1, 0, 0));
        assertNull(view.getTileEntity(new BlockPos(11, 21, 31)));
    }
}
