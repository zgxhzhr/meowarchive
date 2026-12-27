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

/**
 * 完整渲染器和现场实体均未能录制时，只绘制主模型，避开装备、特效和自定义渲染层。
 *
 * <p>1.17.1 / 1.18.2 的实体模型仍是旧接口：偏航用 {@code Vector3f.YP} 旋转，
 * {@code Model.renderToBuffer} 末尾带 1,1,1,1 四个颜色参数。常规生物按原版
 * {@link LivingEntityRenderer#render} 的姿态绘制：先绕 Y 轴转 180 度减偏航，
 * 再缩放 (-1,-1,1) 并下移 1.501 格，使模型脚底落在实体原点。1.17.1–1.19.4 的
 * {@code LivingEntity.getScale()} 只用于碰撞箱/骑乘（幼体 0.5），{@link LivingEntityRenderer}
 * 不调用它，幼体缩放由模型 {@code young} 字段处理，因此这里不乘实体缩放。
 * GeckoLib 3 的模型直接按 Y 轴朝上建模，渲染器不翻转 Y，宽度/高度缩放由
 * {@link GeckoEntityModel} 按渲染器配置处理。
 */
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
            // 与原版 LivingEntityRenderer.render 一致：只翻转 X/Y，不乘 getScale()；幼体缩放由 model.young 处理。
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
