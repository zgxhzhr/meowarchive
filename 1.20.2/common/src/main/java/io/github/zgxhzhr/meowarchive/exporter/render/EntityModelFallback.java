package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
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
            pose.mulPose(Axis.YP.rotationDegrees(180 - entity.getYRot()));
            if (GeckoEntityModel.supports(renderer, entity)) {
                // 1.20.1–1.20.4 的 getScale() 只是幼体碰撞箱的 0.5 缩放，原版与 GeckoLib 4.4–4.8
                // 的 GeoEntityRenderer 都不施加它；幼体大小由模型自己处理，这里不再额外缩放。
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
            // 1.20.1–1.20.4 的 LivingEntityRenderer 不施加 getScale()（幼体为 0.5），
            // 幼体缩放由模型 young 分支完成；再乘 getScale() 会重复缩放。
            pose.scale(-1F, -1F, 1F);
            pose.translate(0, -1.501F, 0);
            model.prepareMobModel(mob, 0, 0, 1);
            model.setupAnim(mob, 0, 0, mob.tickCount, mob.yHeadRot - mob.yBodyRot, mob.getXRot());
            // 1.20.x 的主模型仍使用 8 参数接口，末四项为不受染色影响的默认颜色与透明度。
            return BlockEntityModelCapture.recordModel(texture, vertices ->
                    model.renderToBuffer(pose, vertices, BlockEntityModelCapture.LIGHT,
                            OverlayTexture.NO_OVERLAY, 1F, 1F, 1F, 1F));
        } finally {
            model.young = young;
            model.riding = riding;
            model.attackTime = attack;
        }
    }
}
