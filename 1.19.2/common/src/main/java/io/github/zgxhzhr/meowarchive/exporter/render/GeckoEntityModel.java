package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;

/**
 * GeckoLib 可选主模型适配。只缓存反射句柄，不跨实体或资源重载缓存模型、贴图和动画状态。
 *
 * <p>覆盖目标版本的接口差异：
 * <ul>
 *   <li>3.x（1.19.2，Fabric / Forge 均为 {@code renderers.geo}，并兼容旧版 {@code renderer.geo}、根包 {@code software.bernie.geckolib3}）：
 *       模型来自 {@code getGeoModelProvider()}，{@code getModel(ResourceLocation)}，骨骼先于 PoseStack 传入
 *       {@code renderCubesOfBone}，颜色由 {@code getRenderColor} 返回后转成红绿蓝浮点。</li>
 *   <li>4.0–4.8（1.19.3 / 1.19.4，根包 {@code software.bernie.geckolib}）：{@code GeoRenderer} 接口，
 *       {@code getGeoModel()}/{@code getBakedModel(ResourceLocation)}，{@code renderCubesOfBone} 用红绿蓝浮点，
 *       骨骼子树由 {@code getChildBones()}/{@code isHidingChildren()} 判断。</li>
 *   <li>4.9+：{@code renderCubesOfBone} 改为接收打包的 ARGB 颜色整数，其余接口与 4.0–4.8 基本一致；
 *       本适配器按方法签名自动识别，无需按版本分支。</li>
 * </ul>
 * GeckoLib 类名只以字符串出现在反射入口，不进入公共签名。
 */
final class GeckoEntityModel {
    private static final GeckoEntityModel API = load();

    @FunctionalInterface
    private interface Roots {
        List<?> apply(Object baked) throws ReflectiveOperationException;
    }

    @FunctionalInterface
    private interface Children {
        List<?> apply(Object bone) throws ReflectiveOperationException;
    }

    @FunctionalInterface
    private interface HideChildren {
        boolean apply(Object bone) throws ReflectiveOperationException;
    }

    @FunctionalInterface
    private interface CubeDraw {
        void draw(Object renderer, PoseStack pose, Object bone, VertexConsumer vertices, int argb)
                throws ReflectiveOperationException;
    }

    @FunctionalInterface
    private interface ColorSampler {
        int sample(Object renderer, Object entity, PoseStack pose, VertexConsumer vertices)
                throws ReflectiveOperationException;
    }

    @FunctionalInterface
    private interface ScaleApplier {
        void apply(Object renderer, Object entity, PoseStack pose) throws ReflectiveOperationException;
    }

    private final Class<?> rendererType;
    private final Class<?> animatableType;
    private final Method getModel;
    private final Method modelResource;
    private final Method getBaked;
    private final Method rendererTexture;
    private final Method modelTexture;
    private final Roots roots;
    private final Children children;
    private final HideChildren hideChildren;
    private final Method prepare;
    private final CubeDraw cubes;
    private final ColorSampler color;
    private final ScaleApplier scale;

    private GeckoEntityModel(Class<?> rendererType, Class<?> animatableType, Method getModel, Method modelResource,
                             Method getBaked, Method rendererTexture, Method modelTexture, Roots roots,
                             Children children, HideChildren hideChildren, Method prepare, CubeDraw cubes,
                             ColorSampler color, ScaleApplier scale) {
        this.rendererType = rendererType;
        this.animatableType = animatableType;
        this.getModel = getModel;
        this.modelResource = modelResource;
        this.getBaked = getBaked;
        this.rendererTexture = rendererTexture;
        this.modelTexture = modelTexture;
        this.roots = roots;
        this.children = children;
        this.hideChildren = hideChildren;
        this.prepare = prepare;
        this.cubes = cubes;
        this.color = color;
        this.scale = scale;
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, GeckoEntityModel.class.getClassLoader());
    }

    private static Class<?> findType(String... names) throws ClassNotFoundException {
        ClassNotFoundException last = null;
        for (String name : names) {
            try {
                return type(name);
            } catch (ClassNotFoundException absent) {
                last = absent;
            }
        }
        throw last;
    }

    private static Class<?> optionalType(String name) {
        try {
            return type(name);
        } catch (ClassNotFoundException | LinkageError | RuntimeException absent) {
            return null;
        }
    }

    private static Method optionalMethod(Class<?> owner, String name, int params) {
        for (Method m : owner.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == params) {
                return m;
            }
        }
        return null;
    }

    private static Method method(Class<?> owner, String name, int params) throws NoSuchMethodException {
        for (Method m : owner.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == params
                    && !m.isBridge() && !m.isSynthetic()) {
                return m;
            }
        }
        Method fallback = optionalMethod(owner, name, params);
        if (fallback != null) {
            return fallback;
        }
        throw new NoSuchMethodException(owner.getName() + "." + name + "/" + params);
    }

    private static Method firstMethod(Class<?> owner, String... names) {
        for (String name : names) {
            Method m = optionalMethod(owner, name, 1);
            if (m != null) {
                return m;
            }
        }
        return null;
    }

    private static Field field(Class<?> owner, String name) {
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field found = c.getDeclaredField(name);
                if (!Modifier.isStatic(found.getModifiers())) {
                    return found;
                }
            } catch (NoSuchFieldException ignored) {
                // 继续向父类查找
            }
        }
        return null;
    }

    private static Roots roots(Class<?> baked) throws ReflectiveOperationException {
        Method m = optionalMethod(baked, "topLevelBones", 0);
        if (m != null) {
            return model -> (List<?>) m.invoke(model);
        }
        Field f = field(baked, "topLevelBones");
        if (f != null && f.trySetAccessible()) {
            return model -> (List<?>) f.get(model);
        }
        throw new NoSuchFieldException(baked.getName() + ".topLevelBones");
    }

    private static Children children(Class<?> bone) throws ReflectiveOperationException {
        Method m = optionalMethod(bone, "getChildBones", 0);
        if (m != null) {
            return b -> {
                List<?> list = (List<?>) m.invoke(b);
                return list == null ? List.of() : list;
            };
        }
        for (String name : new String[]{"childBones", "children"}) {
            Field f = field(bone, name);
            if (f != null && f.trySetAccessible()) {
                return b -> {
                    List<?> list = (List<?>) f.get(b);
                    return list == null ? List.of() : list;
                };
            }
        }
        throw new NoSuchFieldException(bone.getName() + ".childBones");
    }

    private static HideChildren hideChildren(Class<?> bone) throws ReflectiveOperationException {
        for (String name : new String[]{"isHidingChildren", "childBonesAreHiddenToo"}) {
            Method m = optionalMethod(bone, name, 0);
            if (m != null) {
                return b -> (boolean) m.invoke(b);
            }
        }
        for (String name : new String[]{"childrenHidden", "hideChildBonesToo"}) {
            Field f = field(bone, name);
            if (f != null && f.trySetAccessible()) {
                return b -> f.getBoolean(b);
            }
        }
        throw new NoSuchFieldException(bone.getName() + ".hideChildren");
    }

    private static Method staticPrepare(String root, Class<?> bone) throws ReflectiveOperationException {
        for (String className : new String[]{root + "util.RenderUtil", root + "util.RenderUtils"}) {
            Class<?> owner;
            try {
                owner = type(className);
            } catch (ClassNotFoundException absent) {
                continue;
            }
            for (Method m : owner.getMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) || !m.getName().equals("prepMatrixForBone")
                        || m.getParameterCount() != 2) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params[0] == PoseStack.class && params[1].isAssignableFrom(bone)) {
                    return m;
                }
            }
        }
        throw new NoSuchMethodException(root + "util.RenderUtil(s).prepMatrixForBone");
    }

    private static CubeDraw cubeDraw(Class<?> renderer, Class<?> bone) throws ReflectiveOperationException {
        Method old = null, classic = null, modern = null;
        for (Method m : renderer.getMethods()) {
            if (!m.getName().equals("renderCubesOfBone")) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 6 && p[0] == PoseStack.class && p[1].isAssignableFrom(bone)
                    && p[2] == VertexConsumer.class && p[3] == int.class && p[4] == int.class
                    && p[5] == int.class) {
                // 4.9+：最后一个参数是打包的 ARGB 颜色
                modern = m;
            } else if (p.length == 9 && p[2] == VertexConsumer.class && p[3] == int.class
                    && p[4] == int.class && p[5] == float.class && p[6] == float.class
                    && p[7] == float.class && p[8] == float.class) {
                if (p[0] == PoseStack.class && p[1].isAssignableFrom(bone)) {
                    // 4.0–4.8：PoseStack 在前，骨骼在后
                    classic = m;
                } else if (p[1] == PoseStack.class && p[0].isAssignableFrom(bone)) {
                    // 3.x：骨骼在前，PoseStack 在后
                    old = m;
                }
            }
        }
        if (modern != null) {
            Method draw = modern;
            return (r, pose, b, vertices, argb) -> draw.invoke(r, pose, b, vertices,
                    BlockEntityModelCapture.LIGHT, OverlayTexture.NO_OVERLAY, argb);
        }
        if (classic != null) {
            Method draw = classic;
            return (r, pose, b, vertices, argb) -> draw.invoke(r, pose, b, vertices,
                    BlockEntityModelCapture.LIGHT, OverlayTexture.NO_OVERLAY,
                    red(argb), green(argb), blue(argb), alpha(argb));
        }
        if (old != null) {
            Method draw = old;
            return (r, pose, b, vertices, argb) -> draw.invoke(r, b, pose, vertices,
                    BlockEntityModelCapture.LIGHT, OverlayTexture.NO_OVERLAY,
                    red(argb), green(argb), blue(argb), alpha(argb));
        }
        throw new NoSuchMethodException(renderer.getName() + ".renderCubesOfBone");
    }

    private static ColorSampler colorSampler(Class<?> renderer) {
        for (Method m : renderer.getMethods()) {
            if (!m.getName().equals("getRenderColor")) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            Method argb = argbAccessor(m.getReturnType());
            if (argb == null) {
                continue;
            }
            if (p.length == 3 && p[1] == float.class && p[2] == int.class) {
                // 4.x：getRenderColor(animatable, partialTick, packedLight) → Color
                return (r, entity, pose, vertices) -> (int) argb.invoke(
                        m.invoke(r, entity, 1.0F, BlockEntityModelCapture.LIGHT));
            }
            if (p.length == 6 && p[1] == float.class && p[2] == PoseStack.class && p[5] == int.class) {
                // 3.x：getRenderColor(animatable, partialTick, pose, buffers, consumer, packedLight) → Color
                return (r, entity, pose, vertices) -> {
                    MultiBufferSource buffers = type -> vertices;
                    return (int) argb.invoke(m.invoke(r, entity, 1.0F, pose, buffers, vertices,
                            BlockEntityModelCapture.LIGHT));
                };
            }
        }
        return (r, entity, pose, vertices) -> -1;
    }

    private static Method argbAccessor(Class<?> colorType) {
        for (String name : new String[]{"argbInt", "getColor"}) {
            Method m = optionalMethod(colorType, name, 0);
            if (m != null && (m.getReturnType() == int.class || m.getReturnType() == Integer.class)) {
                return m;
            }
        }
        return null;
    }

    private static ScaleApplier scale(Class<?> renderer, Class<?> geoEntity,
                                      String[] widthNames, String[] heightNames) {
        if (geoEntity != null) {
            Field width = null, height = null;
            for (String name : widthNames) {
                width = field(geoEntity, name);
                if (width != null) {
                    break;
                }
            }
            for (String name : heightNames) {
                height = field(geoEntity, name);
                if (height != null) {
                    break;
                }
            }
            if (width != null && height != null) {
                try {
                    if (width.trySetAccessible() && height.trySetAccessible()) {
                        Field w = width, h = height;
                        return (r, entity, pose) -> {
                            if (!w.getDeclaringClass().isInstance(r) || !h.getDeclaringClass().isInstance(r)) {
                                return;
                            }
                            float x = w.getFloat(r), y = h.getFloat(r);
                            pose.scale(x, y, x);
                        };
                    }
                } catch (RuntimeException ignored) {
                    // 字段无法开放时退回公开缩放方法
                }
            }
        }
        Method getWidth = optionalMethod(renderer, "getWidthScale", 1);
        Method getHeight = optionalMethod(renderer, "getHeightScale", 1);
        if (getWidth != null && getHeight != null) {
            return (r, entity, pose) -> {
                float x = ((Number) getWidth.invoke(r, entity)).floatValue();
                float y = ((Number) getHeight.invoke(r, entity)).floatValue();
                pose.scale(x, y, x);
            };
        }
        return (r, entity, pose) -> {};
    }

    private static GeckoEntityModel load4() throws ReflectiveOperationException {
        String root = "software.bernie.geckolib.";
        Class<?> renderer = findType(root + "renderer.GeoRenderer", root + "renderer.GeoEntityRenderer");
        Class<?> animatable = findType(root + "animatable.GeoAnimatable", root + "core.animatable.GeoAnimatable");
        Class<?> model = type(root + "model.GeoModel");
        Class<?> bone = type(root + "cache.object.GeoBone");
        Class<?> baked = type(root + "cache.object.BakedGeoModel");
        Class<?> geoEntity = optionalType(root + "renderer.GeoEntityRenderer");
        Method getModel = method(renderer, "getGeoModel", 0);
        Method modelResource = method(model, "getModelResource", 1);
        Method getBaked = method(model, "getBakedModel", 1);
        Method rendererTexture = firstMethod(renderer, "getTextureLocation", "getTextureResource");
        Method modelTexture = optionalMethod(model, "getTextureResource", 1);
        return new GeckoEntityModel(renderer, animatable, getModel, modelResource, getBaked,
                rendererTexture, modelTexture, roots(baked), children(bone), hideChildren(bone),
                staticPrepare(root, bone), cubeDraw(renderer, bone), colorSampler(renderer),
                scale(renderer, geoEntity, new String[]{"scaleWidth", "widthScale"},
                        new String[]{"scaleHeight", "heightScale"}));
    }

    private static GeckoEntityModel load3() throws ReflectiveOperationException {
        String root = "software.bernie.geckolib3.";
        Class<?> renderer = findType(root + "renderer.geo.IGeoRenderer", root + "renderers.geo.IGeoRenderer",
                root + "renderer.geo.GeoEntityRenderer", root + "renderers.geo.GeoEntityRenderer");
        Class<?> animatable = type(root + "core.IAnimatable");
        // getGeoModelProvider() 的声明返回类型是 GeoModelProvider；getModel / getModelResource 也定义在它上面。
        // 直接按 GeoModelProvider 查方法，普通 AnimatedGeoModel 与只继承 GeoModelProvider 的实现都能反射调用。
        Class<?> model = type(root + "model.provider.GeoModelProvider");
        Class<?> bone = type(root + "geo.render.built.GeoBone");
        Class<?> baked = type(root + "geo.render.built.GeoModel");
        Class<?> geoEntity = optionalType(root + "renderer.geo.GeoEntityRenderer");
        if (geoEntity == null) {
            geoEntity = optionalType(root + "renderers.geo.GeoEntityRenderer");
        }
        Method getModel = method(renderer, "getGeoModelProvider", 0);
        Method modelResource = method(model, "getModelResource", 1);
        Method getBaked = method(model, "getModel", 1);
        Method rendererTexture = firstMethod(renderer, "getTextureLocation", "getTextureResource");
        Method modelTexture = optionalMethod(model, "getTextureResource", 1);
        return new GeckoEntityModel(renderer, animatable, getModel, modelResource, getBaked,
                rendererTexture, modelTexture, roots(baked), children(bone), hideChildren(bone),
                staticPrepare(root, bone), cubeDraw(renderer, bone), colorSampler(renderer),
                scale(renderer, geoEntity, new String[]{"widthScale", "scaleWidth"},
                        new String[]{"heightScale", "scaleHeight"}));
    }

    private static GeckoEntityModel load() {
        try {
            return load4();
        } catch (ClassNotFoundException absent) {
            // 未安装 GeckoLib 4，继续尝试 3.x
        } catch (ReflectiveOperationException | LinkageError | RuntimeException incompatible) {
            ExporterLog.LOG.debug("GeckoLib 4 模型接口不可用", incompatible);
        }
        try {
            return load3();
        } catch (ClassNotFoundException absent) {
            // 未安装 GeckoLib
        } catch (ReflectiveOperationException | LinkageError | RuntimeException incompatible) {
            ExporterLog.LOG.debug("GeckoLib 3 模型接口不可用", incompatible);
        }
        return null;
    }

    static boolean supports(Object renderer, Object entity) {
        return API != null && API.rendererType.isInstance(renderer) && API.animatableType.isInstance(entity);
    }

    static List<Quad> capture(Object renderer, Object entity, PoseStack pose) throws ReflectiveOperationException {
        Object model = API.getModel.invoke(renderer);
        Object resource = API.modelResource.invoke(model, entity);
        Object baked = API.getBaked.invoke(model, resource);
        ResourceLocation texture = null;
        try {
            if (API.rendererTexture != null) {
                texture = (ResourceLocation) API.rendererTexture.invoke(renderer, entity);
            }
        } catch (ReflectiveOperationException | RuntimeException failed) {
            texture = null;
        }
        if (texture == null && API.modelTexture != null) {
            texture = (ResourceLocation) API.modelTexture.invoke(model, entity);
        }
        pose.pushPose();
        try {
            // GeckoLib 3.1.40 / 4.x 的 GeoEntityRenderer.render 在旋转之后、模型宽高缩放之前抬升 0.01 格。
            pose.translate(0, 0.01F, 0);
            API.scale.apply(renderer, entity, pose);
            return BlockEntityModelCapture.recordModel(texture, vertices -> {
                int argb = -1;
                try {
                    argb = API.color.sample(renderer, entity, pose, vertices);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // 个别模组仅在完整渲染阶段计算颜色。
                }
                API.draw(renderer, pose, API.roots.apply(baked), vertices, argb);
            });
        } finally {
            pose.popPose();
        }
    }

    private void draw(Object renderer, PoseStack pose, List<?> bones, VertexConsumer vertices, int argb)
            throws ReflectiveOperationException {
        for (Object part : bones) {
            pose.pushPose();
            try {
                prepare.invoke(null, pose, part);
                // 交给 GeckoLib 处理隐藏骨骼、立方体枢轴、旋转、镜像和 UV，绕开全局缓冲及附加层。
                cubes.draw(renderer, pose, part, vertices, argb);
                if (!hideChildren.apply(part)) {
                    draw(renderer, pose, children.apply(part), vertices, argb);
                }
            } finally {
                pose.popPose();
            }
        }
    }

    private static float red(int argb) {
        return ((argb >> 16) & 0xFF) / 255.0F;
    }

    private static float green(int argb) {
        return ((argb >> 8) & 0xFF) / 255.0F;
    }

    private static float blue(int argb) {
        return (argb & 0xFF) / 255.0F;
    }

    private static float alpha(int argb) {
        return ((argb >>> 24) & 0xFF) / 255.0F;
    }
}
