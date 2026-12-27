package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * GeckoLib 5 可选适配：只绘制主模型本体，避开全局渲染缓冲与附加层。
 *
 * <p>1.21.10 与 1.21.11 的 GeckoLib 5 上游接口并不相同：5.3（1.21.10）仍在
 * {@code renderer.base.GeoRenderer} 上暴露 {@code renderBone} / {@code renderCubesOfBone}，
 * 5.4（1.21.11）把提交拆成 {@code RenderPassInfo} + {@code BakedGeoModel.render}，
 * 26.x 的根包还从 {@code software.bernie.geckolib} 改成了 {@code com.geckolib}。
 * 这里按“根包 × 接口代际”逐组反射探测，缺类或缺方法时整组丢弃，
 * 让 {@link #supports} 返回 false，实体自然退回普通主模型或贴片。
 *
 * <p>只缓存接口类与方法，不跨实体或资源重载缓存模型、贴图与动画状态；
 * GeckoLib 类型不出现在公共签名、import 或字段里。接口按上游 1.21.10（5.3）与
 * 1.21.11（5.4）分支核对，未在真实整合包/游戏内实测。
 */
final class GeckoEntityModel {
    private static final String[] ROOTS = {"software.bernie.geckolib.", "com.geckolib."};
    private static final GeckoEntityModel API = load();

    private final Adapter adapter;

    private GeckoEntityModel(Adapter adapter) {
        this.adapter = adapter;
    }

    /** 两组接口代际的公共入口；实现类各自持有探测到的反射句柄。 */
    private interface Adapter {
        boolean supports(Object renderer, Object entity);

        List<Quad> capture(Object renderer, Object entity, PoseStack pose) throws ReflectiveOperationException;
    }

    private static GeckoEntityModel load() {
        for (String root : ROOTS) {
            try {
                Adapter adapter = RenderPassAdapter.create(root);
                if (adapter == null) {
                    adapter = BoneAdapter.create(root);
                }
                if (adapter != null) {
                    return new GeckoEntityModel(adapter);
                }
            } catch (LinkageError | RuntimeException incompatible) {
                ExporterLog.LOG.debug("GeckoLib 模型接口不可用 {}", root, incompatible);
            }
        }
        return null;
    }

    static boolean supports(Object renderer, Object entity) {
        return API != null && API.adapter.supports(renderer, entity);
    }

    static List<Quad> capture(Object renderer, Object entity, PoseStack pose) throws ReflectiveOperationException {
        if (API == null) {
            return List.of();
        }
        return API.adapter.capture(renderer, entity, pose);
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, GeckoEntityModel.class.getClassLoader());
    }

    /** 按名字与参数个数取公开方法；GeckoLib 方法名稳定，不依赖 Minecraft 映射名。 */
    private static Method method(Class<?> owner, String name, int parameters) throws NoSuchMethodException {
        for (Method method : owner.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameters) {
                return method;
            }
        }
        throw new NoSuchMethodException(owner.getName() + "#" + name);
    }

    private static Field field(Class<?> owner, String name) {
        for (Class<?> current = owner; current != null && current != Object.class; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                if (field.trySetAccessible()) {
                    return field;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // 字段不在这一层，继续向父类找
            }
        }
        return null;
    }

    /**
     * 生成实体渲染状态。必须走原版 {@code EntityRenderer.createRenderState(entity, 1.0F)}：
     * GeoEntityRenderer 覆盖了它来填充 GeckoLib 的 DataTickets，而它本身是 Minecraft 方法，
     * 不能按名字反射（Fabric 运行时是 intermediary 名）。参数用编译期类型引用，
     * 由加载器在运行时重映射。
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static EntityRenderState state(Object renderer, Object entity) {
        return ((EntityRenderer) renderer).createRenderState((Entity) entity, 1.0F);
    }

    private static float scale(Field field, Object renderer, float fallback) {
        if (field == null) {
            return fallback;
        }
        try {
            return field.getFloat(renderer);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return fallback;
        }
    }

    /**
     * 上游 5.4+ / 26.x：{@code RenderPassInfo.create} 构建整次渲染，再把
     * {@code BakedGeoModel.render} 交给 {@code renderPosed}，让骨骼动画控制器生效。
     * 缩放与朝向调用渲染器自己的 {@code scaleModelForRender} / {@code adjustRenderPose}，
     * 避免与 GeoEntityRenderer 的 scaleWidth/scaleHeight、实体缩放重复叠乘。
     */
    private static final class RenderPassAdapter implements Adapter {
        private final Class<?> renderer;
        private final Class<?> animatable;
        private final Class<?> pass;
        private final Class<?> geoState;
        private final Method createPass;
        private final Method renderPosed;
        private final Method captureModelPose;
        private final Method passModel;
        private final Method modelRender;
        private final Method scaleModel;
        private final Method adjustPose;
        private final Method getGeoModel;
        private final Method getTexture;
        private final Method modelTexture;
        private final Method getColor;

        private RenderPassAdapter(String root) throws ReflectiveOperationException {
            renderer = type(root + "renderer.base.GeoRenderer");
            animatable = type(root + "animatable.GeoAnimatable");
            geoState = type(root + "renderer.base.GeoRenderState");
            pass = type(root + "renderer.base.RenderPassInfo");
            Class<?> baked = type(root + "cache.model.BakedGeoModel");
            Class<?> model = type(root + "model.GeoModel");
            createPass = pass.getMethod("create", renderer, geoState, PoseStack.class,
                    CameraRenderState.class, boolean.class);
            renderPosed = pass.getMethod("renderPosed", Runnable.class);
            captureModelPose = pass.getMethod("captureModelRenderPose");
            passModel = pass.getMethod("model");
            modelRender = baked.getMethod("render", pass, com.mojang.blaze3d.vertex.VertexConsumer.class,
                    int.class, int.class, int.class);
            scaleModel = renderer.getMethod("scaleModelForRender", pass, float.class, float.class);
            adjustPose = renderer.getMethod("adjustRenderPose", pass);
            getGeoModel = renderer.getMethod("getGeoModel");
            getTexture = renderer.getMethod("getTextureLocation", geoState);
            modelTexture = model.getMethod("getTextureResource", geoState);
            getColor = optionalColor(renderer, animatable);
        }

        static Adapter create(String root) {
            try {
                return new RenderPassAdapter(root);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                return null;
            }
        }

        @Override
        public boolean supports(Object candidate, Object entity) {
            return renderer.isInstance(candidate) && animatable.isInstance(entity);
        }

        @Override
        public List<Quad> capture(Object rendererObject, Object entity, PoseStack pose) throws ReflectiveOperationException {
            if (!(rendererObject instanceof EntityRenderer) || !(entity instanceof Entity)) {
                return List.of();
            }
            EntityRenderState state = GeckoEntityModel.state(rendererObject, entity);
            ResourceLocation texture = texture(rendererObject, state);
            int color = color(rendererObject, entity);
            pose.pushPose();
            try {
                Object info = createPass.invoke(null, rendererObject, state, pose, new CameraRenderState(), true);
                scaleModel.invoke(rendererObject, info, 1.0F, 1.0F);
                adjustPose.invoke(rendererObject, info);
                captureModelPose.invoke(info);
                Object baked = passModel.invoke(info);
                Throwable[] failure = new Throwable[1];
                List<Quad> quads = BlockEntityModelCapture.recordModel(texture, vertices ->
                        renderPosed.invoke(info, (Runnable) () -> {
                            try {
                                modelRender.invoke(baked, info, vertices, BlockEntityModelCapture.LIGHT,
                                        OverlayTexture.NO_OVERLAY, color);
                            } catch (ReflectiveOperationException | RuntimeException ex) {
                                failure[0] = ex;
                            }
                        }));
                if (failure[0] != null) {
                    if (failure[0] instanceof ReflectiveOperationException reflective) {
                        throw reflective;
                    }
                    if (failure[0] instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    throw new IllegalStateException(failure[0]);
                }
                return quads;
            } finally {
                pose.popPose();
            }
        }

        private ResourceLocation texture(Object rendererObject, EntityRenderState state) throws ReflectiveOperationException {
            Object value;
            try {
                value = getTexture.invoke(rendererObject, state);
            } catch (ReflectiveOperationException failed) {
                value = null;
            }
            if (value == null) {
                Object geoModel = getGeoModel.invoke(rendererObject);
                value = modelTexture.invoke(geoModel, state);
            }
            return (ResourceLocation) value;
        }

        private int color(Object rendererObject, Object entity) {
            if (getColor == null) {
                return -1;
            }
            try {
                return (int) getColor.invoke(rendererObject, entity, null, 1.0F);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return -1;
            }
        }
    }

    /**
     * 上游 5.3（1.21.10）：{@code BakedGeoModel.topLevelBones()} + {@code GeoRenderer.renderBone}。
     * 姿态按 GeoEntityRenderer.submitRenderTasks 的顺序还原：缩放（实体缩放 × scaleWidth/Height）、
     * 偏航（180 - bodyRot）、上移 0.01；不经过提交队列、渲染层与全局缓冲。
     */
    private static final class BoneAdapter implements Adapter {
        private final Class<?> renderer;
        private final Class<?> animatable;
        private final Method getGeoModel;
        private final Method getTexture;
        private final Method modelTexture;
        private final Method modelResource;
        private final Method getBaked;
        private final Method topLevelBones;
        private final Method renderBone;
        private final Method getColor;
        private final Method createAnimationState;
        private final Method handleAnimations;
        private final Field scaleWidth;
        private final Field scaleHeight;

        private BoneAdapter(String root) throws ReflectiveOperationException {
            renderer = type(root + "renderer.base.GeoRenderer");
            animatable = type(root + "animatable.GeoAnimatable");
            Class<?> geoState = type(root + "renderer.base.GeoRenderState");
            Class<?> bone = type(root + "cache.object.GeoBone");
            Class<?> baked = type(root + "cache.object.BakedGeoModel");
            Class<?> model = type(root + "model.GeoModel");
            getGeoModel = renderer.getMethod("getGeoModel");
            getTexture = renderer.getMethod("getTextureLocation", geoState);
            modelTexture = model.getMethod("getTextureResource", geoState);
            modelResource = model.getMethod("getModelResource", geoState);
            getBaked = method(model, "getBakedModel", 1);
            topLevelBones = baked.getMethod("topLevelBones");
            renderBone = renderer.getMethod("renderBone", geoState, PoseStack.class, bone,
                    com.mojang.blaze3d.vertex.VertexConsumer.class, CameraRenderState.class,
                    int.class, int.class, int.class);
            getColor = optionalColor(renderer, animatable);
            createAnimationState = optionalMethod(renderer, "createAnimationState", 1);
            Method animations = null;
            if (createAnimationState != null) {
                try {
                    Class<?> animationState = type(root + "animatable.processing.AnimationState");
                    animations = model.getMethod("handleAnimations", animationState);
                } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                    // 没有动画接口时按静态骨骼采集
                }
            }
            handleAnimations = animations;
            scaleWidth = field(renderer, "scaleWidth");
            scaleHeight = field(renderer, "scaleHeight");
        }

        static Adapter create(String root) {
            try {
                return new BoneAdapter(root);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                return null;
            }
        }

        @Override
        public boolean supports(Object candidate, Object entity) {
            return renderer.isInstance(candidate) && animatable.isInstance(entity);
        }

        @Override
        public List<Quad> capture(Object rendererObject, Object entity, PoseStack pose) throws ReflectiveOperationException {
            if (!(rendererObject instanceof EntityRenderer) || !(entity instanceof Entity)) {
                return List.of();
            }
            EntityRenderState state = GeckoEntityModel.state(rendererObject, entity);
            ResourceLocation texture = texture(rendererObject, state);
            int color = color(rendererObject, entity);
            Object geoModel = getGeoModel.invoke(rendererObject);
            Object modelLocation = modelResource.invoke(geoModel, state);
            Object baked = getBaked.invoke(geoModel, modelLocation);
            // 动画控制器只在骨骼上施加待机姿态；计算失败时退回模型默认骨骼姿态
            if (createAnimationState != null && handleAnimations != null) {
                try {
                    Object animationState = createAnimationState.invoke(rendererObject, state);
                    handleAnimations.invoke(geoModel, animationState);
                } catch (ReflectiveOperationException | RuntimeException ex) {
                    ExporterLog.LOG.debug("GeckoLib 动画计算失败，按静态骨骼采集", ex);
                }
            }
            float yaw;
            float nativeScale;
            if (state instanceof LivingEntityRenderState living) {
                yaw = living.bodyRot;
                nativeScale = living.scale;
            } else {
                yaw = ((Entity) entity).getYRot();
                nativeScale = 1.0F;
            }
            float width = nativeScale * scale(scaleWidth, rendererObject, 1.0F);
            float height = nativeScale * scale(scaleHeight, rendererObject, 1.0F);
            List<?> roots = (List<?>) topLevelBones.invoke(baked);
            pose.pushPose();
            try {
                pose.scale(width, height, width);
                pose.mulPose(Axis.YP.rotationDegrees(180.0F - yaw));
                pose.translate(0.0F, 0.01F, 0.0F);
                return BlockEntityModelCapture.recordModel(texture, vertices -> {
                    CameraRenderState camera = new CameraRenderState();
                    for (Object bone : roots) {
                        renderBone.invoke(rendererObject, state, pose, bone, vertices, camera,
                                BlockEntityModelCapture.LIGHT, OverlayTexture.NO_OVERLAY, color);
                    }
                });
            } finally {
                pose.popPose();
            }
        }

        private ResourceLocation texture(Object rendererObject, EntityRenderState state) throws ReflectiveOperationException {
            Object value;
            try {
                value = getTexture.invoke(rendererObject, state);
            } catch (ReflectiveOperationException failed) {
                value = null;
            }
            if (value == null) {
                Object geoModel = getGeoModel.invoke(rendererObject);
                value = modelTexture.invoke(geoModel, state);
            }
            return (ResourceLocation) value;
        }

        private int color(Object rendererObject, Object entity) {
            if (getColor == null) {
                return -1;
            }
            try {
                return (int) getColor.invoke(rendererObject, entity, null, 1.0F);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return -1;
            }
        }
    }

    private static Method optionalMethod(Class<?> owner, String name, int parameters) {
        try {
            return method(owner, name, parameters);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static Method optionalColor(Class<?> renderer, Class<?> animatable) {
        try {
            return renderer.getMethod("getRenderColor", animatable, Object.class, float.class);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }
}
