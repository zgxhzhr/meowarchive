package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.block.state.IBlockState;
import org.junit.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class StructureTintsTest {
    /** 23 数/面：4 顶点 × (x,y,z,u,v) 后接 r,g,b（初始为方向明暗）。 */
    private static JsonArray quad(float shade) {
        JsonArray face = new JsonArray();
        for (int v = 0; v < 4; v++) {
            face.add(new JsonPrimitive(v * 0.25F));
            face.add(new JsonPrimitive(0.0F));
            face.add(new JsonPrimitive(0.5F));
            face.add(new JsonPrimitive(v * 0.25F));
            face.add(new JsonPrimitive(1.0F));
        }
        face.add(new JsonPrimitive(shade));
        face.add(new JsonPrimitive(shade));
        face.add(new JsonPrimitive(shade));
        return face;
    }

    private static JsonObject state(JsonArray q, boolean translucent) {
        JsonObject state = new JsonObject();
        state.addProperty("id", "demo:block");
        state.addProperty("translucent", translucent);
        state.add("q", q);
        return state;
    }

    private static JsonArray states(JsonObject... entries) {
        JsonArray array = new JsonArray();
        for (JsonObject entry : entries) {
            array.add(entry);
        }
        return array;
    }

    private static float q(JsonArray states, int stateIndex, int index) {
        return states.get(stateIndex).getAsJsonObject().getAsJsonArray("q").get(index).getAsFloat();
    }

    private static StructureTints.TintProvider fixed(final int color) {
        return new StructureTints.TintProvider() {
            @Override
            public int color(IBlockState state, int x, int y, int z, int tintIndex) {
                return color;
            }
        };
    }

    @Test
    public void firstColorTintsOriginalStateAndReusesSameColor() {
        JsonArray q = new JsonArray();
        q.addAll(quad(1.0F));
        q.addAll(quad(0.68F));
        JsonArray states = states(state(q, false));
        StructureTints tints = new StructureTints(null, 0, states, fixed(0xFF8000));
        // 第一个面 shade=1，第二个面 shade=0.68
        tints.add(0, 20, 1.0F);
        tints.add(0, 43, 0.68F);

        assertEquals(0, tints.at(5, 6, 7));
        assertEquals(1, states.size());
        assertEquals("demo:block", states.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals(false, states.get(0).getAsJsonObject().get("translucent").getAsBoolean());
        assertEquals(46, states.get(0).getAsJsonObject().getAsJsonArray("q").size());
        assertEquals(1.0F, q(states, 0, 20), 0.001F);
        assertEquals(0.502F, q(states, 0, 21), 0.001F);
        assertEquals(0.0F, q(states, 0, 22), 0.001F);
        assertEquals(0.68F, q(states, 0, 43), 0.001F);
        assertEquals(0.341F, q(states, 0, 44), 0.001F);
        assertEquals(0.0F, q(states, 0, 45), 0.001F);
        // 坐标与 UV 不变
        assertEquals(0.25F, q(states, 0, 5), 0.0001F);
        assertEquals(1.0F, q(states, 0, 19), 0.0001F);

        // 同色复用：不新增状态
        assertEquals(0, tints.at(50, 60, 70));
        assertEquals(1, states.size());
    }

    @Test
    public void differentColorsCreateVariantStatesAndKeepOtherFields() {
        JsonArray q = new JsonArray();
        q.addAll(quad(1.0F));
        q.addAll(quad(0.68F));
        JsonObject original = state(q, true);
        original.addProperty("custom", 7);
        JsonArray states = states(original);
        StructureTints tints = new StructureTints(null, 0, states,
                new StructureTints.TintProvider() {
                    @Override
                    public int color(IBlockState state, int x, int y, int z, int tintIndex) {
                        return x == 0 ? 0xFF0000 : 0x0000FF;
                    }
                });
        tints.add(0, 20, 1.0F);
        tints.add(0, 43, 0.68F);
        assertEquals(0, tints.at(0, 0, 0));
        assertEquals(1, tints.at(1, 0, 0));
        assertEquals(2, states.size());
        // 原状态仍是红色
        assertEquals(1.0F, q(states, 0, 20), 0.001F);
        assertEquals(0.0F, q(states, 0, 21), 0.001F);
        assertEquals(0.0F, q(states, 0, 22), 0.001F);
        // 新状态是蓝色，保留 id / translucent / 其它字段与第二个面
        assertEquals("demo:block", states.get(1).getAsJsonObject().get("id").getAsString());
        assertTrue(states.get(1).getAsJsonObject().get("translucent").getAsBoolean());
        assertEquals(7, states.get(1).getAsJsonObject().get("custom").getAsInt());
        assertEquals(46, states.get(1).getAsJsonObject().getAsJsonArray("q").size());
        assertEquals(0.0F, q(states, 1, 20), 0.001F);
        assertEquals(0.0F, q(states, 1, 21), 0.001F);
        assertEquals(1.0F, q(states, 1, 22), 0.001F);
        assertEquals(0.0F, q(states, 1, 43), 0.001F);
        assertEquals(0.0F, q(states, 1, 44), 0.001F);
        assertEquals(0.68F, q(states, 1, 45), 0.001F);
        assertEquals(1.0F, q(states, 1, 19), 0.0001F);
    }

    @Test
    public void multipleTintSlotsAreSampledSeparately() {
        JsonArray q = new JsonArray();
        q.addAll(quad(1.0F));   // tintIndex 0
        q.addAll(quad(0.58F));  // tintIndex 1
        JsonArray states = states(state(q, false));
        StructureTints tints = new StructureTints(null, 0, states,
                new StructureTints.TintProvider() {
                    @Override
                    public int color(IBlockState state, int x, int y, int z, int tintIndex) {
                        return tintIndex == 0 ? 0xFF0000 : 0x00FF00;
                    }
                });
        tints.add(0, 20, 1.0F);
        tints.add(1, 43, 0.58F);
        assertEquals(0, tints.at(3, 4, 5));
        assertEquals(1, states.size());
        // 第一面红、第二面绿，且各自乘方向明暗
        assertEquals(1.0F, q(states, 0, 20), 0.001F);
        assertEquals(0.0F, q(states, 0, 21), 0.001F);
        assertEquals(0.0F, q(states, 0, 22), 0.001F);
        assertEquals(0.0F, q(states, 0, 43), 0.001F);
        assertEquals(0.58F, q(states, 0, 44), 0.001F);
        assertEquals(0.0F, q(states, 0, 45), 0.001F);
        // 同色组合复用；任一槽颜色不同则新建状态
        assertEquals(0, tints.at(9, 9, 9));
        assertEquals(1, states.size());
    }

    @Test
    public void variantCountPerStateIsCappedAt512() {
        JsonArray q = new JsonArray();
        q.addAll(quad(1.0F));
        JsonArray states = states(state(q, false));
        StructureTints tints = new StructureTints(null, 0, states,
                new StructureTints.TintProvider() {
                    @Override
                    public int color(IBlockState state, int x, int y, int z, int tintIndex) {
                        return (x * 4099) & 0xFFFFFF;
                    }
                });
        tints.add(0, 20, 1.0F);
        Set<Integer> distinct = new HashSet<Integer>();
        for (int x = 0; x < 600; x++) {
            int index = tints.at(x, 0, 0);
            distinct.add(index);
            if (x >= 512) {
                assertEquals("超出上限后沿用原状态", 0, index);
            }
        }
        assertEquals(512, distinct.size());
        assertEquals(512, states.size());
        assertEquals(0, tints.at(9999, 0, 0));
        assertEquals(512, states.size());
    }

    @Test
    public void expansionStopsWhenStateTableReaches16383() {
        JsonArray q = new JsonArray();
        q.addAll(quad(1.0F));
        JsonObject real = state(q, false);
        JsonArray states = new JsonArray();
        states.add(real);
        for (int i = 1; i < 16382; i++) {
            JsonObject dummy = new JsonObject();
            dummy.addProperty("id", "demo:dummy");
            states.add(dummy);
        }
        StructureTints tints = new StructureTints(null, 0, states,
                new StructureTints.TintProvider() {
                    @Override
                    public int color(IBlockState state, int x, int y, int z, int tintIndex) {
                        return x == 0 ? 0xFF0000 : (x == 1 ? 0x0000FF : 0x00FF00);
                    }
                });
        tints.add(0, 20, 1.0F);
        assertEquals(0, tints.at(0, 0, 0));
        assertEquals(16382, states.size());
        assertEquals(16382, tints.at(1, 0, 0));
        assertEquals(16383, states.size());
        // 状态表已满：不再扩新状态，保留已有红色
        assertEquals(0, tints.at(2, 0, 0));
        assertEquals(16383, states.size());
        assertEquals(1.0F, q(states, 0, 20), 0.001F);
    }

    @Test
    public void providerFailureKeepsExistingColors() {
        JsonArray q = new JsonArray();
        q.addAll(quad(1.0F));
        JsonArray states = states(state(q, false));
        final AtomicInteger calls = new AtomicInteger();
        StructureTints tints = new StructureTints(null, 0, states,
                new StructureTints.TintProvider() {
                    @Override
                    public int color(IBlockState state, int x, int y, int z, int tintIndex) {
                        int call = calls.incrementAndGet();
                        if (call == 2) {
                            throw new IllegalStateException("provider boom");
                        }
                        return 0xFF0000;
                    }
                });
        tints.add(0, 20, 1.0F);
        assertEquals(0, tints.at(0, 0, 0));
        // 第二次采样异常：沿用已有颜色，不再调用提供器
        assertEquals(0, tints.at(1, 0, 0));
        assertEquals(0, tints.at(2, 0, 0));
        assertEquals(2, calls.get());
        assertEquals(1, states.size());
        assertEquals(1.0F, q(states, 0, 20), 0.001F);
        assertEquals(0.0F, q(states, 0, 21), 0.001F);
    }

    @Test
    public void whiteColorLeavesQuadUnchanged() {
        JsonArray q = new JsonArray();
        q.addAll(quad(0.86F));
        JsonArray states = states(state(q, false));
        StructureTints tints = new StructureTints(null, 0, states, fixed(0xFFFFFF));
        tints.add(0, 20, 0.86F);
        assertEquals(0, tints.at(0, 0, 0));
        assertEquals(1, states.size());
        assertEquals(0.86F, q(states, 0, 20), 0.001F);
        assertEquals(0.86F, q(states, 0, 21), 0.001F);
        assertEquals(0.86F, q(states, 0, 22), 0.001F);
    }
}
