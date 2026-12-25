package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/**
 * 带邻居上下文的模型烘焙（连接纹理、覆盖率、多方块覆盖层）。
 *
 * <p>「按状态取四边形」拿到的永远是孤立方块的样子：连接纹理这类外观由模组在
 * 取模型时按周围方块算出来。26.x 的 {@code BlockDisplayContext} 不携带邻居数据，
 * 模型烘焙统一走 {@code BlockStateModelSet}，这里没有可用的上下文入口，
 * 固定返回 {@code null}，调用方退回按状态共享的几何。
 */
public final class ModelContextQuads {
    private ModelContextQuads() {
    }

    /**
     * @return 这一格按真实邻居烘焙出的四边形；26.x 没有上下文入口，固定返回 null
     */
    public static List<BakedQuad> capture(BlockStateModel model, BlockState state, BlockPos pos) {
        return null;
    }
}
