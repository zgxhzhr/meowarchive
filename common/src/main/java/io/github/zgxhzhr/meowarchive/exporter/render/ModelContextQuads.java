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

    /**
     * @return 这一格按真实邻居烘焙出的四边形；取不到时返回 null
     */
    public static List<BakedQuad> capture(BlockStateModel model, BlockState state, BlockPos pos) {
        if (model == null || state == null) {
            return null;
        }
        if (Minecraft.getInstance().level == null) {
            return null;
        }
        try {
            RandomSource random = RandomSource.create(42L);
            List<BakedQuad> out = new ArrayList<>();
            for (BlockModelPart part : model.collectParts(random)) {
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
