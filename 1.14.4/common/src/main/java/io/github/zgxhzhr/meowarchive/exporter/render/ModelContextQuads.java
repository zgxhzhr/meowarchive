package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import java.util.Random;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 带邻居上下文的模型烘焙（连接纹理、覆盖率、多方块覆盖层）。
 *
 * <p>「按状态取四边形」拿到的永远是孤立方块的样子：连接纹理这类外观由模组在
 * {@code getQuads(state, side, rand, modelData, renderType)} 里按周围方块算出来。
 * 各加载器给上下文的方式不同（NeoForge 用 ModelData、Forge 用 IModelData、
 * Fabric 用 FabricBakedModel），公共模块又只对着原版编译，所以这里全部用反射找入口；
 * 一个都找不到时返回 {@code null}，调用方退回按状态共享的几何。
 */
public final class ModelContextQuads {
    /** 反射出来的调用入口；{@code ready == false} 表示这个加载器不支持，别每次都重找。 */
    private static final class Hook {
        boolean resolved;
        boolean available;
        Object emptyData;
        Method modelData;
        Method quadsWithType;
        Method quadsPlain;
        Method renderTypes;
    }

    private static final Hook HOOK = new Hook();

    private ModelContextQuads() {
    }

    /**
     * @return 这一格按真实邻居烘焙出的四边形；当前加载器不支持或出错时返回 null
     */
    public static List<BakedQuad> capture(BakedModel model, BlockState state, BlockPos pos) {
        net.minecraft.world.level.Level level = Minecraft.getInstance().level;
        // 走真实世界上下文；结构导出路径没有实时世界，由调用方传入快照 view。
        return capture(model, level, state, pos);
    }

    /**
     * 在给定视图（实时世界或导出快照）上按邻居烘焙模型。
     * 快照 view 同样实现 {@link net.minecraft.world.level.BlockAndBiomeGetter}，
     * 反射找到的 {@code getModelData}/{@code getQuads} 都能直接接受它。
     */
    public static List<BakedQuad> capture(BakedModel model, net.minecraft.world.level.BlockAndBiomeGetter view,
                                          BlockState state, BlockPos pos) {
        if (model == null || state == null || view == null) {
            return null;
        }
        Hook hook = hook();
        if (!hook.available) {
            return null;
        }
        try {
            Object modelData = hook.emptyData;
            if (hook.modelData != null) {
                modelData = hook.modelData.invoke(model, view, pos, state, modelData);
            }
            // 与按状态构建几何时使用同一随机种子，静态模型才能被判定为几何一致，
            // 不被误搬到逐格附加几何里（那样既撑大输出，又会失去按层剖切和双面剔除）。
            Random random = new Random(42L);
            List<BakedQuad> out = new ArrayList<>();
            if (hook.quadsWithType != null) {
                for (Object type : renderTypes(hook, model, state, random, modelData)) {
                    collect(out, hook.quadsWithType, model, state, random, modelData, type);
                }
            } else {
                collect(out, hook.quadsPlain, model, state, random, modelData, null);
            }
            return out;
        } catch (Throwable t) {
            ExporterLog.LOG.debug("按邻居烘焙模型失败 {}: {}", state, t.toString());
            return null;
        }
    }

    private static void collect(List<BakedQuad> out, Method method, BakedModel model, BlockState state,
                                Random random, Object modelData, Object renderType) throws Exception {
        Object[] args = method.getParameterCount() == 5
                ? new Object[]{state, null, random, modelData, renderType}
                : new Object[]{state, null, random, modelData};
        addAll(out, (List<?>) method.invoke(model, args));
        for (Direction direction : Direction.values()) {
            args[1] = direction;
            addAll(out, (List<?>) method.invoke(model, args));
        }
    }

    private static Iterable<?> renderTypes(Hook hook, BakedModel model, BlockState state,
                                           Random random, Object modelData) {
        if (hook.renderTypes == null) {
            return Collections.singletonList(null);
        }
        try {
            return (Iterable<?>) hook.renderTypes.invoke(model, state, random, modelData);
        } catch (Throwable t) {
            return Collections.singletonList(null);
        }
    }

    private static void addAll(List<BakedQuad> out, List<?> quads) {
        if (quads == null) {
            return;
        }
        for (Object quad : quads) {
            if (quad instanceof BakedQuad) {
                out.add((BakedQuad) quad);
            }
        }
    }

    private static synchronized Hook hook() {
        if (HOOK.resolved) {
            return HOOK;
        }
        HOOK.resolved = true;
        Class<?> dataClass = findClass("net.neoforged.neoforge.client.model.data.ModelData",
                "net.minecraftforge.client.model.data.ModelData",
                "net.minecraftforge.client.model.data.IModelData");
        if (dataClass != null) {
            try {
                try {
                    Field empty = dataClass.getField("EMPTY");
                    HOOK.emptyData = empty.get(null);
                } catch (Throwable ignored) {
                    // 老版本加载器没有 EMPTY，就让模型数据保持 null
                    HOOK.emptyData = null;
                }
                // 1.14.4 原版没有 RenderType，Forge 的带类型重载只在类存在时才查
                Class<?> renderTypeClass = findClass("net.minecraft.client.renderer.RenderType");
                if (renderTypeClass != null) {
                    HOOK.quadsWithType = findMethod(BakedModel.class, "getQuads",
                            BlockState.class, Direction.class, Random.class, dataClass, renderTypeClass);
                }
                HOOK.quadsPlain = findMethod(BakedModel.class, "getQuads",
                        BlockState.class, Direction.class, Random.class, dataClass);
                // 1.14.4 的 Forge 用 IForgeBlockGetter（无 BlockAndTintGetter），按实际存在的接口查
                Class<?> blockGetter = findClass("net.minecraft.world.level.BlockAndBiomeGetter",
                        "net.minecraft.world.level.BlockGetter",
                        "net.minecraftforge.client.extensions.IForgeBakedModel");
                if (blockGetter != null) {
                    for (java.lang.reflect.Method method : BakedModel.class.getMethods()) {
                        if (method.getName().equals("getModelData")
                                && method.getParameterCount() == 4) {
                            HOOK.modelData = method;
                            break;
                        }
                    }
                }
                HOOK.renderTypes = findMethod(BakedModel.class, "getRenderTypes",
                        BlockState.class, Random.class, dataClass);
                HOOK.available = HOOK.quadsWithType != null || HOOK.quadsPlain != null;
            } catch (Throwable t) {
                HOOK.available = false;
            }
        }
        if (!HOOK.available) {
            ExporterLog.LOG.info("当前加载器没有「按邻居取模型」的入口，连接纹理将按状态烘焙");
        }
        return HOOK;
    }

    private static Class<?> findClass(String... names) {
        for (String name : names) {
            try {
                return Class.forName(name);
            } catch (Throwable ignored) {
                // 换下一个候选
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> owner, String name, Class<?>... params) {
        try {
            return owner.getMethod(name, params);
        } catch (Throwable t) {
            return null;
        }
    }
}
