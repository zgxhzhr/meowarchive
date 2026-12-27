package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Vector3f;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.Collections;
import java.util.List;

/** 完整渲染器和现场实体均未能录制时，只绘制主模型，避开装备、特效和自定义渲染层。 */
public final class EntityModelFallback {
    private EntityModelFallback() {}

    public static List<Quad> capture(Entity entity) {
        try {
            @SuppressWarnings("unchecked")
            EntityRenderer<Entity> renderer = (EntityRenderer<Entity>) (EntityRenderer<?>)
                    Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
            if (renderer == null) {
                return Collections.emptyList();
            }
            PoseStack pose = new PoseStack();
            pose.mulPose(Vector3f.YP.rotationDegrees(180.0F - entity.yRot));
            // GeckoLib 1.16 的 GeoEntityRenderer 在 renderEarly 里按 getWidthScale/getHeightScale 缩放，
            // 不会乘 LivingEntity.getScale()，实体缩放留给 GeckoEntityModel 自己处理。
            if (GeckoEntityModel.supports(renderer, entity)) {
                return GeckoEntityModel.capture(renderer, entity, pose);
            }
            if (entity instanceof LivingEntity && renderer instanceof LivingEntityRenderer<?, ?>) {
                LivingEntityRenderer<?, ?> living = (LivingEntityRenderer<?, ?>) renderer;
                return livingModel(living.getModel(), (LivingEntity) entity,
                        renderer.getTextureLocation(entity), pose);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("实体主模型采集失败 {}", entity.getType(), ex);
        }
        return Collections.emptyList();
    }

    @SuppressWarnings("unchecked")
    private static List<Quad> livingModel(EntityModel<?> source, LivingEntity mob, ResourceLocation texture,
                                          PoseStack pose) throws ReflectiveOperationException {
        EntityModel<LivingEntity> model = (EntityModel<LivingEntity>) source;
        boolean young = model.young, riding = model.riding;
        float attack = model.attackTime;
        try {
            model.young = mob.isBaby();
            model.riding = mob.isPassenger();
            model.attackTime = mob.getAttackAnim(1.0F);
            // 1.15.2/1.16.5 的 LivingEntityRenderer 只做 setupRotations → scale(-1,-1,1) → translate(0,-1.501,0)，
            // 并不调用 LivingEntity.getScale()（经 javap/字节码核对，它只被幼体碰撞箱等逻辑使用，幼体缩放由 model.young 处理），
            // 因此这里不乘 getScale()，避免幼体被二次缩小。
            pose.scale(-1.0F, -1.0F, 1.0F);
            pose.translate(0.0, -1.501F, 0.0);
            model.prepareMobModel(mob, 0.0F, 0.0F, 1.0F);
            model.setupAnim(mob, 0.0F, 0.0F, (float) mob.tickCount, mob.yHeadRot - mob.yBodyRot, mob.xRot);
            return BlockEntityModelCapture.recordModel(texture, vertices ->
                    model.renderToBuffer(pose, vertices, BlockEntityModelCapture.LIGHT, OverlayTexture.NO_OVERLAY,
                            1.0F, 1.0F, 1.0F, 1.0F));
        } finally {
            model.young = young;
            model.riding = riding;
            model.attackTime = attack;
        }
    }
}

