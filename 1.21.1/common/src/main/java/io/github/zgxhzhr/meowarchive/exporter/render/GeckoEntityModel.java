package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/** GeckoLib 4 可选适配。只缓存 API，不跨实体或资源重载缓存模型、贴图和动画状态。 */
final class GeckoEntityModel {
    private static final String ROOT = "software.bernie.geckolib.";
    private static final GeckoEntityModel API = load();

    private final Class<?> renderer = type("renderer.GeoRenderer");
    private final Class<?> animatable = type("animatable.GeoAnimatable");
    private final Class<?> model = type("model.GeoModel");
    private final Class<?> bone = type("cache.object.GeoBone");
    private final Method getModel = renderer.getMethod("getGeoModel");
    private final Method getTexture = renderer.getMethod("getTextureLocation", animatable);
    private final Method modelTexture = model.getMethod("getTextureResource", animatable, renderer);
    private final Method modelResource = model.getMethod("getModelResource", animatable, renderer);
    private final Method getBaked = model.getMethod("getBakedModel", ResourceLocation.class);
    private final Method roots = type("cache.object.BakedGeoModel").getMethod("topLevelBones");
    private final Method children = bone.getMethod("getChildBones");
    private final Method hideChildren = bone.getMethod("isHidingChildren");
    private final Method prepare = type("util.RenderUtil").getMethod("prepMatrixForBone", PoseStack.class, bone);
    private final Method drawCubes = renderer.getMethod("renderCubesOfBone", PoseStack.class, bone,
            VertexConsumer.class, int.class, int.class, int.class);
    private final Method getColor = renderer.getMethod("getRenderColor", animatable, float.class, int.class);
    private final Method argb = getColor.getReturnType().getMethod("argbInt");

    private final ScaleFields scale = ScaleFields.find();

    // GeoEntityRenderer.withScale 的缩放独立于实体的 scale 属性。字段不可见时仍可绘制基础模型。
    private record ScaleFields(Field width, Field height) {
        static ScaleFields find() {
            try {
                Class<?> type = type("renderer.GeoEntityRenderer");
                Field width = type.getDeclaredField("scaleWidth"), height = type.getDeclaredField("scaleHeight");
                if (width.trySetAccessible() && height.trySetAccessible()) return new ScaleFields(width, height);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // 其他 GeckoLib 版本可能不提供这些字段。
            }
            return null;
        }

        void apply(Object renderer, PoseStack pose) throws IllegalAccessException {
            if (!width.getDeclaringClass().isInstance(renderer)) return;
            float w = width.getFloat(renderer), h = height.getFloat(renderer);
            pose.scale(w, h, w);
        }
    }

    private GeckoEntityModel() throws ReflectiveOperationException {}

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(ROOT + name, false, GeckoEntityModel.class.getClassLoader());
    }

    private static GeckoEntityModel load() {
        try {
            return new GeckoEntityModel();
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException incompatible) {
            ExporterLog.LOG.debug("GeckoLib 模型接口不可用", incompatible);
            return null;
        }
    }

    static boolean supports(Object renderer, Object entity) {
        return API != null && API.renderer.isInstance(renderer) && API.animatable.isInstance(entity);
    }

    static List<Quad> capture(Object renderer, Object entity, PoseStack pose) throws ReflectiveOperationException {
        Object model = API.getModel.invoke(renderer);
        Object baked = API.getBaked.invoke(model, API.modelResource.invoke(model, entity, renderer));
        ResourceLocation texture;
        try {
            texture = (ResourceLocation) API.getTexture.invoke(renderer, entity);
        } catch (ReflectiveOperationException failed) {
            texture = null;
        }
        if (texture == null) texture = (ResourceLocation) API.modelTexture.invoke(model, entity, renderer);
        int tint = -1;
        try {
            tint = (int) API.argb.invoke(API.getColor.invoke(renderer, entity, 1F, BlockEntityModelCapture.LIGHT));
        } catch (ReflectiveOperationException ignored) {
            // 个别模组仅在完整渲染阶段计算颜色。
        }
        int color = tint;
        pose.pushPose();
        try {
            if (API.scale != null) API.scale.apply(renderer, pose);
            return BlockEntityModelCapture.recordModel(texture, vertices ->
                    API.draw(renderer, pose, (List<?>) API.roots.invoke(baked), vertices, color));
        } finally {
            pose.popPose();
        }
    }

    private void draw(Object renderer, PoseStack pose, List<?> bones, VertexConsumer vertices, int color)
            throws ReflectiveOperationException {
        for (Object part : bones) {
            pose.pushPose();
            try {
                prepare.invoke(null, pose, part);
                // 交给 GeckoLib 处理隐藏骨骼、立方体枢轴、旋转、镜像和 UV，绕开全局缓冲及附加层。
                drawCubes.invoke(renderer, pose, part, vertices, BlockEntityModelCapture.LIGHT,
                        OverlayTexture.NO_OVERLAY, color);
                if (!(boolean) hideChildren.invoke(part)) {
                    draw(renderer, pose, (List<?>) children.invoke(part), vertices, color);
                }
            } finally {
                pose.popPose();
            }
        }
    }
}
