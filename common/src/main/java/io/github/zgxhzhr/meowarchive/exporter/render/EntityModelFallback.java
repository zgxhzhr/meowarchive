package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.List;

/** 完整渲染器和现场实体均未能录制时，只绘制主模型，避开装备、特效和自定义渲染层。 */
public final class EntityModelFallback {
    private EntityModelFallback() {}

    public static List<Quad> capture(Entity entity) {
        try {
            EntityRenderDispatcher dispatcher = Minecraft.getInstance().getEntityRenderDispatcher();
            EntityRenderer<?, ?> renderer = dispatcher.getRenderer(entity);
            if (renderer == null) {
                return List.of();
            }
            if (GeckoEntityModel.supports(renderer, entity)) {
                PoseStack pose = new PoseStack();
                pose.mulPose(Axis.YP.rotationDegrees(180 - entity.getYRot()));
                float scale = entity instanceof LivingEntity mob ? mob.getScale() : 1;
                pose.scale(scale, scale, scale);
                return GeckoEntityModel.capture(renderer, entity, pose);
            }
            if (!(entity instanceof LivingEntity) || !(renderer instanceof LivingEntityRenderer<?, ?, ?> living)) {
                return List.of();
            }
            // 26.x 的实体渲染拆成「提取渲染状态 → 提交」：主模型需要的偏航、头身角和缩放都在状态里。
            EntityRenderState raw = dispatcher.extractEntity(entity, 0.0F);
            if (!(raw instanceof LivingEntityRenderState state)) {
                return List.of();
            }
            PoseStack pose = new PoseStack();
            // 与 LivingEntityRenderer.setupRotations 一致：身体朝向（bodyRot）决定整体偏航。
            pose.mulPose(Axis.YP.rotationDegrees(180 - state.bodyRot));
            float scale = state.scale;
            // 与 LivingEntityRenderer.submit 一致：镜像到方块坐标、脚底对齐到脚底原点。
            pose.scale(-scale, -scale, scale);
            pose.translate(0, -1.501F, 0);
            return livingModel(living, state, pose);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("实体主模型采集失败 {}", entity.getType(), ex);
        }
        return List.of();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Quad> livingModel(LivingEntityRenderer<?, ?, ?> living,
                                          LivingEntityRenderState state, PoseStack pose)
            throws ReflectiveOperationException {
        LivingEntityRenderer renderer = living;
        EntityModel model = renderer.getModel();
        if (model == null) {
            return List.of();
        }
        Identifier texture = renderer.getTextureLocation(state);
        // 原版提交路径会先 setupAnim(state) 再写几何；这里绕开装备/特效层，只画主模型。
        model.setupAnim(state);
        // 第 5 参为 ARGB 染色，-1 即不染色：原版 LivingEntityRenderer.submit 也以 iconst_m1 作为基础色。
        return BlockEntityModelCapture.recordModel(texture, vertices ->
                model.renderToBuffer(pose, vertices, BlockEntityModelCapture.LIGHT,
                        OverlayTexture.NO_OVERLAY, -1));
    }
}
