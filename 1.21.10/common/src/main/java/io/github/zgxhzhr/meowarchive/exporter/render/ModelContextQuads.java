package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.lang.reflect.Method;
import java.util.List;

/**
 * 带邻居上下文的模型烘焙（连接纹理、覆盖率、多方块覆盖层）。
 *
 * <p>1.21.5 起模型接口改成 {@link BlockStateModel#collectParts(RandomSource)}，
 * 不再有按状态 + 邻居参数直接取四边形的公共入口；这里按原版模型部件收集四边形，
 * 上下文相关的差异由调用方比较样本格子后决定是否逐格展开。
 */
public final class ModelContextQuads {
    private ModelContextQuads() {
    }

    /** NeoForge 1.21.5 扩展的带邻居入口；公共接口没有就返回 null，退回按状态烘焙。 */
    private static final Method COLLECT_PARTS = resolveCollector();

    private static Method resolveCollector() {
        try {
            var method = BlockStateModel.class.getMethod("collectParts", net.minecraft.world.level.BlockAndTintGetter.class,
                    BlockPos.class, BlockState.class, RandomSource.class, List.class);
            // 忽略所有普通模型继承的默认实现，避免逐块调用原版随机模型。
            return method.getDeclaringClass().isInterface() ? null : method;
        } catch (NoSuchMethodException | SecurityException | LinkageError ignored) {
            return null;
        }
    }

    /**
     * @return 这一格按真实邻居烘焙出的四边形；取不到时返回 null
     */
    public static List<BakedQuad> capture(BlockStateModel model, BlockState state, BlockPos pos) {
        return capture(model, Minecraft.getInstance().level, state, pos);
    }

    /**
     * 在给定视图（实时世界或导出快照）上按邻居烘焙模型。
     * NeoForge 扩展入口能直接接受快照 view；公共接口退回按状态烘焙。
     */
    public static List<BakedQuad> capture(BlockStateModel model, net.minecraft.world.level.BlockAndTintGetter view,
                                          BlockState state, BlockPos pos) {
        if (model == null || state == null || view == null) {
            return null;
        }
        try {
            RandomSource random = RandomSource.create(42L);
            List<BlockModelPart> parts = new ArrayList<>();
            if (COLLECT_PARTS != null) {
                COLLECT_PARTS.invoke(model, view, pos, state, random, parts);
            } else {
                parts.addAll(model.collectParts(random));
            }
            List<BakedQuad> out = new ArrayList<>();
            for (BlockModelPart part : parts) {
                addAll(out, part.getQuads(null));
                for (Direction direction : Direction.values()) {
                    addAll(out, part.getQuads(direction));
                }
            }
            return out;
        } catch (Throwable t) {
            ExporterLog.LOG.debug("按邻居烘焙模型失败 {}: {}", state, t.toString());
            return null;
        }
    }

    private static void addAll(List<BakedQuad> out, List<BakedQuad> quads) {
        if (quads != null) {
            out.addAll(quads);
        }
    }
}
