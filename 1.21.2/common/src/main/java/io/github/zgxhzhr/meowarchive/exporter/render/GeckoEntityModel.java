package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * GeckoLib 可选适配。只缓存 API 与方法引用，不跨实体或资源重载缓存模型、贴图和动画状态。
 *
 * <p>按 GeckoLib 上游分支准备两套实现：
 * <ul>
 *   <li>{@link Legacy}：4.x 旧接口（{@code renderer.GeoRenderer}，按实体参数取模型、贴图和颜色），
 *       对应 1.21.2 / 1.21.4 分支；同时兼容 4.8 的 {@code RenderUtils} 与 9 参数
 *       {@code renderCubesOfBone}。</li>
 *   <li>{@link State}：状态接口（{@code renderer.base.GeoRenderer} + {@code GeoRenderState}，
 *       模型、贴图与颜色从渲染状态读取，绘制交给渲染器的 {@code renderRecursively}），
 *       对应 1.21.5 / 1.21.8 分支。</li>
 * </ul>
 * 四个目标版本本地都没有 GeckoLib JAR，未做 JAR 级实测；接口对不上时 {@link #supports} 返回 false，
 * 安全退回普通主模型或贴片。发行包不打包也不强依赖 GeckoLib。
 */
final class GeckoEntityModel {
    private static final String ROOT = "software.bernie.geckolib.";
    private static final Adapter API = load();

    private interface Adapter {
        boolean supports(Object renderer, Object entity);

        List<Quad> capture(Object renderer, Object entity, EntityRenderState state, PoseStack pose)
                throws ReflectiveOperationException;
    }

    private GeckoEntityModel() {}

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(ROOT + name, false, GeckoEntityModel.class.getClassLoader());
    }

    private static Adapter load() {
        try {
            return new Legacy();
        } catch (ReflectiveOperationException | LinkageError | RuntimeException absent) {
            // 不是 4.x 旧接口（例如 1.21.5+ 的状态接口），继续尝试下一套
        }
        try {
            return new State();
        } catch (ReflectiveOperationException | LinkageError | RuntimeException absent) {
            ExporterLog.LOG.debug("GeckoLib 模型接口不可用", absent);
            return null;
        }
    }

    static boolean supports(Object renderer, Object entity) {
        return API != null && API.supports(renderer, entity);
    }

    /** 旧接口直接按实体取模型与贴图，不需要渲染状态；状态接口需要调用方先抽取状态。 */
    static boolean usesState() {
        return API instanceof State;
    }

    static List<Quad> capture(Object renderer, Object entity, EntityRenderState state, PoseStack pose)
            throws ReflectiveOperationException {
        if (API == null) return List.of();
        return API.capture(renderer, entity, state, pose);
    }

    private static Method optional(Class<?> owner, String name, Class<?>... params) {
        if (owner == null) return null;
        try {
            return owner.getMethod(name, params);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static Class<?> typeOrNull(String name) {
        try {
            return type(name);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException absent) {
            return null;
        }
    }

    /** 从 GeckoLib 的颜色对象（4.8 在 core.object、4.9 在 util 下）取 ARGB；取不到按不透明白色处理。 */
    private static int argbOf(Object color) {
        if (color == null) return -1;
        if (color instanceof Number number) return number.intValue();
        for (String name : new String[]{"argbInt", "getColor"}) {
            try {
                Method method = color.getClass().getMethod(name);
                Object value = method.invoke(color);
                if (value instanceof Number number) return number.intValue();
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // 试下一个取值入口
            }
        }
        return -1;
    }

    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == float.class) return Float.class;
        if (type == boolean.class) return Boolean.class;
        if (type == long.class) return Long.class;
        if (type == double.class) return Double.class;
        if (type == byte.class) return Byte.class;
        if (type == short.class) return Short.class;
        if (type == char.class) return Character.class;
        return type;
    }

    /**
     * 按运行期实参找公开方法，用于不同 GeckoLib 版本里参数被泛型擦除或换了基类的情况。
     * 空实参只匹配引用类型参数；桥接方法与更具体的方法同时存在时优先非桥接/更具体者。
     */
    private static Method findMethod(Object target, String name, Object... args) {
        Method best = null;
        for (Method method : target.getClass().getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length) continue;
            Class<?>[] types = method.getParameterTypes();
            boolean match = true;
            for (int i = 0; i < args.length; i++) {
                if (args[i] == null) {
                    match = !types[i].isPrimitive();
                } else {
                    match = wrap(types[i]).isInstance(args[i]);
                }
                if (!match) break;
            }
            if (!match) continue;
            if (best == null || moreSpecific(method, best)) best = method;
        }
        return best;
    }

    private static boolean moreSpecific(Method candidate, Method current) {
        if (candidate.isBridge() != current.isBridge()) return !candidate.isBridge();
        Class<?>[] a = candidate.getParameterTypes();
        Class<?>[] b = current.getParameterTypes();
        int scoreA = 0;
        int scoreB = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != Object.class) scoreA++;
            if (b[i] != Object.class) scoreB++;
        }
        return scoreA > scoreB;
    }

    /** GeoEntityRenderer.withScale 的缩放独立于实体自身的 scale 属性；字段不可见时仍绘制基础模型。 */
    private static final class ScaleFields {
        private final Field width;
        private final Field height;

        private ScaleFields(Field width, Field height) {
            this.width = width;
            this.height = height;
        }

        static ScaleFields find(String className) {
            try {
                Class<?> type = type(className);
                Field width = type.getDeclaredField("scaleWidth");
                Field height = type.getDeclaredField("scaleHeight");
                if (width.trySetAccessible() && height.trySetAccessible()) return new ScaleFields(width, height);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // 其他 GeckoLib 版本可能不提供这些字段
            }
            return null;
        }

        void apply(Object renderer, PoseStack pose) throws IllegalAccessException {
            if (!width.getDeclaringClass().isInstance(renderer)) return;
            float w = width.getFloat(renderer);
            float h = height.getFloat(renderer);
            pose.scale(w, h, w);
        }
    }

    /** GeckoLib 4.x 旧接口（1.21.2 / 1.21.4 分支）：按实体参数取模型、贴图与颜色。 */
    private static final class Legacy implements Adapter {
        private final Class<?> renderer = type("renderer.GeoRenderer");
        private final Class<?> animatable = type("animatable.GeoAnimatable");
        private final Class<?> model = type("model.GeoModel");
        private final Class<?> bone = type("cache.object.GeoBone");
        private final Method getModel = renderer.getMethod("getGeoModel");
        private final Method getTexture = optional(renderer, "getTextureLocation", animatable);
        private final Method modelTexture2 = optional(model, "getTextureResource", animatable, renderer);
        private final Method modelTexture1 = optional(model, "getTextureResource", animatable);
        private final Method modelResource2 = optional(model, "getModelResource", animatable, renderer);
        private final Method modelResource1 = optional(model, "getModelResource", animatable);
        private final Method getBaked = model.getMethod("getBakedModel", ResourceLocation.class);
        private final Method roots = type("cache.object.BakedGeoModel").getMethod("topLevelBones");
        private final Method children = bone.getMethod("getChildBones");
        private final Method hideChildren = bone.getMethod("isHidingChildren");
        private final Method prepare;
        private final Method drawCubes;
        private final boolean drawCubesWithColor;
        private final Method getColor;
        private final ScaleFields scale = ScaleFields.find("renderer.GeoEntityRenderer");

        Legacy() throws ReflectiveOperationException {
            if (modelResource1 == null && modelResource2 == null) throw new NoSuchMethodException("getModelResource");
            // 4.9.x 是 util.RenderUtil + GeoBone；4.8.x 是 util.RenderUtils + CoreGeoBone
            Method prep = optional(typeOrNull("util.RenderUtil"), "prepMatrixForBone", PoseStack.class, bone);
            if (prep == null) {
                prep = optional(typeOrNull("util.RenderUtils"), "prepMatrixForBone",
                        PoseStack.class, type("core.animatable.model.CoreGeoBone"));
            }
            if (prep == null) throw new NoSuchMethodException("prepMatrixForBone");
            prepare = prep;
            Method six = optional(renderer, "renderCubesOfBone", PoseStack.class, bone, VertexConsumer.class,
                    int.class, int.class, int.class);
            Method nine = optional(renderer, "renderCubesOfBone", PoseStack.class, bone, VertexConsumer.class,
                    int.class, int.class, float.class, float.class, float.class, float.class);
            if (six != null) {
                drawCubes = six;
                drawCubesWithColor = false;
            } else if (nine != null) {
                drawCubes = nine;
                drawCubesWithColor = true;
            } else {
                throw new NoSuchMethodException("renderCubesOfBone");
            }
            getColor = optional(renderer, "getRenderColor", animatable, float.class, int.class);
        }

        @Override
        public boolean supports(Object renderer, Object entity) {
            return this.renderer.isInstance(renderer) && this.animatable.isInstance(entity);
        }

        @Override
        public List<Quad> capture(Object renderer, Object entity, EntityRenderState state, PoseStack pose)
                throws ReflectiveOperationException {
            Object geoModel = getModel.invoke(renderer);
            Object resource = null;
            if (modelResource2 != null) resource = modelResource2.invoke(geoModel, entity, renderer);
            if (resource == null && modelResource1 != null) resource = modelResource1.invoke(geoModel, entity);
            Object baked = getBaked.invoke(geoModel, resource);
            ResourceLocation texture = null;
            if (getTexture != null) {
                try {
                    texture = (ResourceLocation) getTexture.invoke(renderer, entity);
                } catch (ReflectiveOperationException failed) {
                    texture = null;
                }
            }
            if (texture == null && modelTexture2 != null) {
                texture = (ResourceLocation) modelTexture2.invoke(geoModel, entity, renderer);
            }
            if (texture == null && modelTexture1 != null) {
                texture = (ResourceLocation) modelTexture1.invoke(geoModel, entity);
            }
            int color = -1;
            if (getColor != null) {
                try {
                    color = argbOf(getColor.invoke(renderer, entity, 1.0F, BlockEntityModelCapture.LIGHT));
                } catch (ReflectiveOperationException ignored) {
                    // 个别模组仅在完整渲染阶段计算颜色
                }
            }
            int tint = color;
            float red = ((tint >> 16) & 0xFF) / 255.0F;
            float green = ((tint >> 8) & 0xFF) / 255.0F;
            float blue = (tint & 0xFF) / 255.0F;
            float alpha = ((tint >>> 24) & 0xFF) / 255.0F;
            pose.pushPose();
            try {
                if (scale != null) scale.apply(renderer, pose);
                return BlockEntityModelCapture.recordModel(texture, vertices ->
                        draw(renderer, pose, (List<?>) roots.invoke(baked), vertices, tint, red, green, blue, alpha));
            } finally {
                pose.popPose();
            }
        }

        private void draw(Object renderer, PoseStack pose, List<?> bones, VertexConsumer vertices,
                          int color, float red, float green, float blue, float alpha)
                throws ReflectiveOperationException {
            for (Object part : bones) {
                pose.pushPose();
                try {
                    prepare.invoke(null, pose, part);
                    // 交给 GeckoLib 处理隐藏骨骼、立方体枢轴、旋转、镜像和 UV，绕开全局缓冲及附加层。
                    if (drawCubesWithColor) {
                        drawCubes.invoke(renderer, pose, part, vertices, BlockEntityModelCapture.LIGHT,
                                OverlayTexture.NO_OVERLAY, red, green, blue, alpha);
                    } else {
                        drawCubes.invoke(renderer, pose, part, vertices, BlockEntityModelCapture.LIGHT,
                                OverlayTexture.NO_OVERLAY, color);
                    }
                    if (!(boolean) hideChildren.invoke(part)) {
                        draw(renderer, pose, (List<?>) children.invoke(part), vertices, color,
                                red, green, blue, alpha);
                    }
                } finally {
                    pose.popPose();
                }
            }
        }
    }

    /** 状态接口（1.21.5 / 1.21.8 分支）：模型、贴图与颜色从渲染状态读取，递归交给渲染器。 */
    private static final class State implements Adapter {
        private final Class<?> renderer = type("renderer.base.GeoRenderer");
        private final Class<?> geoState = type("renderer.base.GeoRenderState");
        private final Class<?> animatable = type("animatable.GeoAnimatable");
        private final Class<?> model = type("model.GeoModel");
        private final Method getModel = renderer.getMethod("getGeoModel");
        private final Method roots = type("cache.object.BakedGeoModel").getMethod("topLevelBones");
        private final ScaleFields scale = ScaleFields.find("renderer.GeoEntityRenderer");

        State() throws ReflectiveOperationException {
            if (optional(model, "getBakedModel", ResourceLocation.class) == null) {
                throw new NoSuchMethodException("getBakedModel");
            }
        }

        @Override
        public boolean supports(Object renderer, Object entity) {
            return this.renderer.isInstance(renderer) && this.animatable.isInstance(entity);
        }

        @Override
        public List<Quad> capture(Object renderer, Object entity, EntityRenderState state, PoseStack pose)
                throws ReflectiveOperationException {
            // 1.21.5 起 GeoRenderState 通过 Mixin 注入到 EntityRenderState，渲染器抽取的状态直接携带模型数据
            if (state == null || !geoState.isInstance(state)) return List.of();
            Object geoModel = getModel.invoke(renderer);
            Object resource = callModel(geoModel, "getModelResource", state, entity, renderer);
            Object baked = callModel(geoModel, "getBakedModel", resource);
            ResourceLocation texture = null;
            Method textureMethod = findMethod(renderer, "getTextureLocation", state);
            if (textureMethod != null) {
                try {
                    texture = (ResourceLocation) textureMethod.invoke(renderer, state);
                } catch (ReflectiveOperationException failed) {
                    texture = null;
                }
            }
            if (texture == null) texture = (ResourceLocation) callModel(geoModel, "getTextureResource", state, entity, renderer);
            int color = -1;
            Method colorMethod = findMethod(renderer, "getRenderColor", entity, null, 1.0F);
            if (colorMethod != null) {
                try {
                    color = argbOf(colorMethod.invoke(renderer, entity, null, 1.0F));
                } catch (ReflectiveOperationException ignored) {
                    // 颜色取不到时按不透明白色处理
                }
            }
            final int renderColor = color;
            final ResourceLocation finalTexture = texture;
            pose.pushPose();
            try {
                if (scale != null) scale.apply(renderer, pose);
                // 与 GeoEntityRenderer.actuallyRender 一致：模型整体抬高 0.01 格
                pose.translate(0.0F, 0.01F, 0.0F);
                return BlockEntityModelCapture.recordModel(finalTexture, out -> {
                    MultiBufferSource buffers = renderType -> out;
                    List<?> bones = (List<?>) roots.invoke(baked);
                    for (Object part : bones) {
                        // 允许模组覆写 renderRecursively/renderChildBones；隐藏骨骼与子树由 GeckoLib 自行判断
                        Method recursive = findMethod(renderer, "renderRecursively", state, pose, part,
                                null, buffers, out, false, BlockEntityModelCapture.LIGHT,
                                OverlayTexture.NO_OVERLAY, renderColor);
                        if (recursive == null) throw new NoSuchMethodException("renderRecursively");
                        recursive.invoke(renderer, state, pose, part, null, buffers, out, false,
                                BlockEntityModelCapture.LIGHT, OverlayTexture.NO_OVERLAY, renderColor);
                    }
                });
            } finally {
                pose.popPose();
            }
        }

        /**
         * 状态版模型方法（{@code getModelResource(GeoRenderState)} / {@code getTextureResource(GeoRenderState)}）；
         * 若目标分支仍保留按实体取资源的旧签名则一并兼容。
         */
        private Object callModel(Object geoModel, String name, Object first, Object entity, Object renderer)
                throws ReflectiveOperationException {
            Method method = findMethod(geoModel, name, first);
            if (method != null) return method.invoke(geoModel, first);
            method = findMethod(geoModel, name, entity, renderer);
            if (method != null) return method.invoke(geoModel, entity, renderer);
            throw new NoSuchMethodException(name);
        }

        private Object callModel(Object geoModel, String name, Object arg) throws ReflectiveOperationException {
            Method method = findMethod(geoModel, name, arg);
            if (method == null) throw new NoSuchMethodException(name);
            return method.invoke(geoModel, arg);
        }
    }
}
