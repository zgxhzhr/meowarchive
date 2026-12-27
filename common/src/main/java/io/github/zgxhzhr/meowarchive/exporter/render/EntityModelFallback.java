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

import java.util.List;

/** 完整渲染器和现场实体均未能录制时，只绘制主模型，避开装备、特效和自定义渲染层。 */
public final class EntityModelFallback {
    private EntityModelFallback() {}

    public static List<Quad> capture(Entity entity) {
        try {
            var renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
            if (renderer == null) return List.of();
            PoseStack pose = new PoseStack();
            pose.mulPose(Vector3f.YP.rotationDegrees(180 - entity.getYRot()));
            // GeckoLib 的渲染器按自己的宽高缩放配置绘制，不会乘 LivingEntity.getScale()。
            if (GeckoEntityModel.supports(renderer, entity)) {
                return GeckoEntityModel.capture(renderer, entity, pose);
            }
            EntityRenderer<?> untyped = renderer;
            if (entity instanceof LivingEntity mob && untyped instanceof LivingEntityRenderer<?, ?> living) {
                return livingModel(living.getModel(), mob, renderer.getTextureLocation(entity), pose);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("实体主模型采集失败 {}", entity.getType(), ex);
        }
        return List.of();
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
            model.attackTime = mob.getAttackAnim(1);
            // 1.17.1–1.19.4 的 LivingEntityRenderer 只做 scale(-1,-1,1) → translate(0,-1.501,0)，
            // 不调用 LivingEntity.getScale()（它只用于碰撞箱/骑乘，幼体 0.5 由 model.young 处理），
            // 因此不乘 getScale()，避免幼体被二次缩小、脚底偏移被减半。
            pose.scale(-1.0F, -1.0F, 1.0F);
            pose.translate(0, -1.501F, 0);
            model.prepareMobModel(mob, 0, 0, 1);
            model.setupAnim(mob, 0, 0, mob.tickCount, mob.yHeadRot - mob.yBodyRot, mob.getXRot());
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
