package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** 新版 NeoForge 扩展了模型接口。旧版和 Fabric 没有此入口，保持原版按状态烘焙。 */
public final class ModelContextQuads {
    private ModelContextQuads() {}

    public static Method collector(BlockStateModel model) {
        if (model == null) return null;
        try {
            var method = model.getClass().getMethod("collectParts", BlockAndTintGetter.class,
                    BlockPos.class, BlockState.class, RandomSource.class, List.class);
            // 忽略所有普通模型继承的默认实现，避免逐块调用原版随机模型。
            return method.getDeclaringClass().isInterface() ? null : method;
        } catch (NoSuchMethodException | SecurityException | LinkageError ignored) {
            return null;
        }
    }

    public static List<BlockStateModelPart> capture(Method method, BlockStateModel model, BlockAndTintGetter view,
                                                     BlockState state, BlockPos pos) throws ReflectiveOperationException {
        List<BlockStateModelPart> parts = new ArrayList<>();
        method.invoke(model, view, pos, state, RandomSource.create(42L), parts);
        return parts;
    }
}
