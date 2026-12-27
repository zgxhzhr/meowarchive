package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.List;

/**
 * 完整渲染器和现场实体均未能录制时，只绘制主模型，避开装备、特效和自定义渲染层。
 *
 * <p>1.21.2 起实体渲染改为「先抽取 {@link EntityRenderState}，再按状态绘制」：
 * 这里先用 {@code renderer.createRenderState(entity, 1.0F)} 抽取与真实渲染一致的状态，
 * 姿态（身体偏航、缩放、行走/头部角度、幼体标记）全部从状态读取，
 * 不再把旧版实体参数直接传给新接口。
 */
public final class EntityModelFallback {
    private EntityModelFallback() {}

    public static List<Quad> capture(Entity entity) {
        try {
            var renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
            if (renderer == null) return List.of();
            // 与 BlockEntityModelCapture.captureEntity 使用同一份渲染状态，保证姿态与普通录制一致
            EntityRenderState state = renderer.createRenderState(entity, 1.0F);
            if (state == null) return List.of();
            PoseStack pose = new PoseStack();
            if (GeckoEntityModel.supports(renderer, entity)) {
                // 旧接口（GeckoLib 4.x）按实体偏航定位；状态接口按身体偏航定位，与 GeoEntityRenderer.applyRotations 一致
                float yaw = GeckoEntityModel.usesState()
                        ? bodyYaw(state, entity) : entity.getYRot();
                pose.mulPose(Axis.YP.rotationDegrees(180.0F - yaw));
                float scale = state instanceof LivingEntityRenderState living ? living.scale : 1.0F;
                pose.scale(scale, scale, scale);
                return GeckoEntityModel.capture(renderer, entity, state, pose);
            }
            if (entity instanceof LivingEntity && renderer instanceof LivingEntityRenderer<?, ?, ?> living
                    && state instanceof LivingEntityRenderState livingState) {
                return livingModel(living, livingState);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("实体主模型采集失败 {}", entity.getType(), ex);
        }
        return List.of();
    }

    /** 身体偏航：活体取渲染状态里的 bodyRot，其余退回实体偏航。 */
    private static float bodyYaw(EntityRenderState state, Entity entity) {
        return state instanceof LivingEntityRenderState living ? living.bodyRot : entity.getYRot();
    }

    /**
     * 按 {@code LivingEntityRenderer.render} 的顺序复现主模型变换：
     * 身体偏航 → 实体缩放 → 上下镜像（-1,-1,1）→ 脚底下移 1.501 格，再调用 {@code model.setupAnim(state)}。
     * 1.21.2 起 {@link EntityModel} 只有 {@code setupAnim(state)}，幼体、骑乘与攻击姿态已包含在状态里。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Quad> livingModel(LivingEntityRenderer renderer, LivingEntityRenderState state)
            throws ReflectiveOperationException {
        ResourceLocation texture = renderer.getTextureLocation(state);
        EntityModel model = renderer.getModel();
        PoseStack pose = new PoseStack();
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - state.bodyRot));
        pose.scale(state.scale, state.scale, state.scale);
        pose.scale(-1.0F, -1.0F, 1.0F);
        pose.translate(0.0F, -1.501F, 0.0F);
        model.setupAnim(state);
        return BlockEntityModelCapture.recordModel(texture, vertices ->
                model.renderToBuffer(pose, vertices, BlockEntityModelCapture.LIGHT, OverlayTexture.NO_OVERLAY));
    }
}
