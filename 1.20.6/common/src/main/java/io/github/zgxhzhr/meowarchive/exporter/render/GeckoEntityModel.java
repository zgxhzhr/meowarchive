package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;

/**
 * GeckoLib 4 可选适配。只缓存 API，不跨实体或资源重载缓存模型、贴图和动画状态。
 *
 * <p>GeckoLib 4 在 1.20.x 的各分支包名和签名并不统一：4.4–4.8 把动画接口放在
 * {@code core.animatable.GeoAnimatable}，骨骼工具类是 {@code util.RenderUtils}，
 * 骨骼绘制按 r/g/b/a 四个浮点传色；部分 4.7＋ 分支改用
 * {@code animatable.GeoAnimatable} 与 {@code util.RenderUtil}，并改为传打包的 argb 整数。
 * 这里按运行时实际类逐项匹配签名，缺少必需接口时整体退回普通模型或贴片。
 *
 * <p>1.20.2 / 1.20.4 / 1.20.6 没有对应版本的 GeckoLib JAR，未在真实整合包实测；
 * 分支与签名按 GeckoLib 4.4–4.8 分支核对（1.20.1 的 4.8.5 / 4.4.6，以及 4.7.5 的整型颜色分支）。
 */
final class GeckoEntityModel {
    private static final String ROOT = "software.bernie.geckolib.";
    private static final GeckoEntityModel API = load();

    private final Class<?> renderer;
    private final Class<?> animatable;
    private final Class<?> model;
    private final Method getModel;
    private final Method getTexture;
    private final Method modelTexture;
    private final Method modelResource;
    private final Method getBaked;
    private final Method roots;
    private final Method children;
    private final Method hideChildren;
    private final Method prepare;
    private final Method drawCubes;
    /** 4.4–4.8 的 renderCubesOfBone 末四项是 r/g/b/a 浮点；4.7＋ 部分分支改为单个 argb 整数。 */
    private final boolean drawCubesRgba;
    private final Method getColor;
    private final Method argb;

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

    private GeckoEntityModel() throws ReflectiveOperationException {
        renderer = type("renderer.GeoRenderer");
        model = type("model.GeoModel");
        Class<?> bone = optionalType("cache.object.GeoBone");
        if (bone == null) bone = optionalType("core.animatable.model.CoreGeoBone");
        if (bone == null) throw new ClassNotFoundException(ROOT + "GeoBone");
        Class<?> geoAnimatable = findAnimatable(renderer);
        if (geoAnimatable == null) throw new ClassNotFoundException(ROOT + "GeoAnimatable");
        animatable = geoAnimatable;
        getModel = renderer.getMethod("getGeoModel");
        if (!model.isAssignableFrom(getModel.getReturnType())) {
            throw new NoSuchMethodException("getGeoModel 未返回 " + ROOT + "model.GeoModel");
        }
        getTexture = findTexture(renderer, animatable);
        Method texture = findResource(model, "getTextureResource", animatable, renderer);
        Method resource = findResource(model, "getModelResource", animatable, renderer);
        if (texture == null || resource == null) {
            throw new NoSuchMethodException("GeoModel 缺少 getTextureResource / getModelResource");
        }
        modelTexture = texture;
        modelResource = resource;
        getBaked = findBaked(model);
        roots = findRoots(type("cache.object.BakedGeoModel"));
        Method draw = findDrawCubes(renderer, bone);
        if (draw == null) throw new NoSuchMethodException("renderCubesOfBone");
        drawCubes = draw;
        drawCubesRgba = draw.getParameterCount() == 9;
        prepare = findPrepare(bone);
        children = bone.getMethod("getChildBones");
        hideChildren = bone.getMethod("isHidingChildren");
        getColor = findRenderColor(renderer, animatable);
        argb = findArgb(getColor.getReturnType());
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(ROOT + name, false, GeckoEntityModel.class.getClassLoader());
    }

    private static Class<?> optionalType(String name) {
        try {
            return type(name);
        } catch (ClassNotFoundException | LinkageError absent) {
            return null;
        }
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

    /** 从渲染器实际方法签名反推动画接口类型：4.4–4.8 在 core.animatable，部分 4.7＋ 在 animatable。 */
    private static Class<?> findAnimatable(Class<?> renderer) {
        for (Method method : renderer.getMethods()) {
            if (!method.getName().equals("getTextureLocation") || method.getParameterCount() != 1) continue;
            Class<?> param = method.getParameterTypes()[0];
            if (param.getName().startsWith(ROOT)) return param;
        }
        for (String name : new String[]{"animatable.GeoAnimatable", "core.animatable.GeoAnimatable"}) {
            Class<?> found = optionalType(name);
            if (found != null) return found;
        }
        return null;
    }

    private static Method findTexture(Class<?> renderer, Class<?> animatable) throws NoSuchMethodException {
        for (Method method : renderer.getMethods()) {
            if (!method.getName().equals("getTextureLocation")) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length == 1 && params[0].isAssignableFrom(animatable)) return method;
        }
        throw new NoSuchMethodException("getTextureLocation");
    }

    /** 先找两参数版本 (animatable, renderer)，再退回单参数版本 (animatable)。 */
    private static Method findResource(Class<?> model, String name, Class<?> animatable, Class<?> renderer) {
        for (int wanted = 2; wanted >= 1; wanted--) {
            for (Method method : model.getMethods()) {
                if (!method.getName().equals(name) || Modifier.isStatic(method.getModifiers())) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length != wanted || !params[0].isAssignableFrom(animatable)) continue;
                if (wanted == 2 && !params[1].isAssignableFrom(renderer)) continue;
                return method;
            }
        }
        return null;
    }

    private static Method findBaked(Class<?> model) throws NoSuchMethodException {
        try {
            return model.getMethod("getBakedModel", ResourceLocation.class);
        } catch (NoSuchMethodException newer) {
            return model.getMethod("getBakedGeoModel", String.class);
        }
    }

    private static Method findRoots(Class<?> baked) throws NoSuchMethodException {
        try {
            return baked.getMethod("topLevelBones");
        } catch (NoSuchMethodException older) {
            return baked.getMethod("getBones");
        }
    }

    private static Method findDrawCubes(Class<?> renderer, Class<?> bone) {
        for (Method method : renderer.getMethods()) {
            if (!method.getName().equals("renderCubesOfBone")) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length < 6 || params[0] != PoseStack.class || !params[1].isAssignableFrom(bone)
                    || params[2] != VertexConsumer.class || params[3] != int.class || params[4] != int.class) {
                continue;
            }
            if (params.length == 6 && params[5] == int.class) return method;
            if (params.length == 9 && params[5] == float.class && params[6] == float.class
                    && params[7] == float.class && params[8] == float.class) {
                return method;
            }
        }
        return null;
    }

    private static Method findPrepare(Class<?> bone) throws ReflectiveOperationException {
        for (String name : new String[]{"util.RenderUtil", "util.RenderUtils"}) {
            Class<?> util;
            try {
                util = type(name);
            } catch (ClassNotFoundException absent) {
                continue;
            }
            for (Method method : util.getMethods()) {
                if (!method.getName().equals("prepMatrixForBone") || !Modifier.isStatic(method.getModifiers())) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 2 && params[0] == PoseStack.class && params[1].isAssignableFrom(bone)) {
                    return method;
                }
            }
        }
        throw new NoSuchMethodException("RenderUtils.prepMatrixForBone");
    }

    private static Method findRenderColor(Class<?> renderer, Class<?> animatable) throws NoSuchMethodException {
        for (Method method : renderer.getMethods()) {
            if (!method.getName().equals("getRenderColor")) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length == 3 && params[0].isAssignableFrom(animatable)
                    && params[1] == float.class && params[2] == int.class) {
                return method;
            }
        }
        throw new NoSuchMethodException("getRenderColor");
    }

    private static Method findArgb(Class<?> colorType) throws NoSuchMethodException {
        if (colorType == int.class || colorType == Integer.class) return null;
        return colorType.getMethod("argbInt");
    }

    static boolean supports(Object renderer, Object entity) {
        return API != null && API.renderer.isInstance(renderer) && API.animatable.isInstance(entity);
    }

    static List<Quad> capture(Object renderer, Object entity, PoseStack pose) throws ReflectiveOperationException {
        Object geoModel = API.getModel.invoke(renderer);
        Object baked = API.baked(geoModel, entity, renderer);
        ResourceLocation texture;
        try {
            texture = (ResourceLocation) API.getTexture.invoke(renderer, entity);
        } catch (ReflectiveOperationException failed) {
            texture = null;
        }
        if (texture == null) texture = (ResourceLocation) API.texture(geoModel, entity, renderer);
        int tint = -1;
        try {
            Object value = API.getColor.invoke(renderer, entity, 1F, BlockEntityModelCapture.LIGHT);
            tint = (API.argb == null ? (Number) value : (Number) API.argb.invoke(value)).intValue();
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

    private Object baked(Object geoModel, Object entity, Object renderer) throws ReflectiveOperationException {
        Object resource = resource(modelResource, geoModel, entity, renderer);
        if (getBaked.getParameterTypes()[0] == String.class) {
            return getBaked.invoke(geoModel, String.valueOf(resource));
        }
        return getBaked.invoke(geoModel, resource);
    }

    private Object texture(Object geoModel, Object entity, Object renderer) throws ReflectiveOperationException {
        return resource(modelTexture, geoModel, entity, renderer);
    }

    private static Object resource(Method method, Object model, Object entity, Object renderer)
            throws ReflectiveOperationException {
        if (method.getParameterCount() == 2) return method.invoke(model, entity, renderer);
        return method.invoke(model, entity);
    }

    private void draw(Object renderer, PoseStack pose, List<?> bones, VertexConsumer vertices, int color)
            throws ReflectiveOperationException {
        for (Object part : bones) {
            pose.pushPose();
            try {
                prepare.invoke(null, pose, part);
                // 交给 GeckoLib 处理隐藏骨骼、立方体枢轴、旋转、镜像和 UV，绕开全局缓冲及附加层。
                if (drawCubesRgba) {
                    float red = ((color >> 16) & 0xFF) / 255.0F;
                    float green = ((color >> 8) & 0xFF) / 255.0F;
                    float blue = (color & 0xFF) / 255.0F;
                    float alpha = ((color >>> 24) & 0xFF) / 255.0F;
                    drawCubes.invoke(renderer, pose, part, vertices, BlockEntityModelCapture.LIGHT,
                            OverlayTexture.NO_OVERLAY, red, green, blue, alpha);
                } else {
                    drawCubes.invoke(renderer, pose, part, vertices, BlockEntityModelCapture.LIGHT,
                            OverlayTexture.NO_OVERLAY, color);
                }
                if (!(boolean) hideChildren.invoke(part)) {
                    draw(renderer, pose, (List<?>) children.invoke(part), vertices, color);
                }
            } finally {
                pose.popPose();
            }
        }
    }
}
