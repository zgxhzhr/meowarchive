package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.List;

/**
 * 完整渲染器和现场实体均未能录制时，只绘制主模型，避开装备、特效和自定义渲染层。
 *
 * <p>1.21.10 起实体渲染改为「先抽状态、再提交」：常规生物用
 * {@code renderer.createRenderState(entity, 1.0F)} 生成状态，再按
 * {@code LivingEntityRenderer.submit} 的同一套姿态与缩放直接绘制
 * {@code getModel()}，贴图取 {@code getTextureLocation(state)}。
 */
public final class EntityModelFallback {
    private EntityModelFallback() {}

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static List<Quad> capture(Entity entity) {
        try {
            EntityRenderer renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
            if (renderer == null) return List.of();
            PoseStack pose = new PoseStack();
            // GeckoLib 路径自己负责缩放、偏航与 scaleWidth/Height，调用方不再预变换姿态。
            if (GeckoEntityModel.supports(renderer, entity)) {
                return GeckoEntityModel.capture(renderer, entity, pose);
            }
            if (entity instanceof LivingEntity && renderer instanceof LivingEntityRenderer<?, ?, ?> livingRenderer) {
                EntityRenderState state = renderer.createRenderState(entity, 1.0F);
                if (state instanceof LivingEntityRenderState living) {
                    return livingModel(livingRenderer, living, pose);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("实体主模型采集失败 {}", entity.getType(), ex);
        }
        return List.of();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static List<Quad> livingModel(LivingEntityRenderer<?, ?, ?> renderer, LivingEntityRenderState state,
                                          PoseStack pose) throws ReflectiveOperationException {
        LivingEntityRenderer raw = renderer;
        EntityModel<LivingEntityRenderState> model = (EntityModel<LivingEntityRenderState>) raw.getModel();
        var texture = raw.getTextureLocation(state);
        // 与 LivingEntityRenderer.submit 一致：实体缩放 → 偏航（180 - bodyRot）→ 模型空间镜像 → 脚底偏移。
        float scale = state.scale;
        pose.scale(scale, scale, scale);
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - state.bodyRot));
        pose.scale(-1.0F, -1.0F, 1.0F);
        pose.translate(0.0F, -1.501F, 0.0F);
        model.setupAnim(state);
        return BlockEntityModelCapture.recordModel(texture, vertices ->
                model.renderToBuffer(pose, vertices, BlockEntityModelCapture.LIGHT,
                        OverlayTexture.NO_OVERLAY, -1));
    }
}
