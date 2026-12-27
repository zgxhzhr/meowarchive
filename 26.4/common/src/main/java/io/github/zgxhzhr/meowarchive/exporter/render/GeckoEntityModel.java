package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * GeckoLib 可选适配。只缓存反射得到的接口与方法，不跨实体或资源重载缓存模型、贴图和动画状态。
 *
 * <p>基准按 26.2 上游分支的 {@code com.geckolib} 根包与状态化渲染（{@code GeoRenderState}）探测，
 * 同时保留 {@code software.bernie.geckolib}（GeckoLib 4.x）的旧布局作为候选。类名、方法名与签名
 * 都按候选逐项查找：缺类、缺方法或签名变化时整个适配器不可用，实体自动退回普通主模型与贴片；
 * GeckoLib 类型不出现在任何公共签名、import 或字段里，也不要求运行环境安装 GeckoLib。
 *
 * <p>本版没有真实 GeckoLib 26.x JAR 或整合包可供实测，实际反射结果需按 PORTING-GeckoLib.md
 * 用目标 JAR 逐项核对；即使反射成功也只代表能取到模型几何，不代表模组自身附加层一致。
 */
final class GeckoEntityModel {
    /** 候选根包：26.x 已迁移到 com.geckolib，旧版布局仍作为兜底候选。 */
    private static final String[] ROOTS = {"com.geckolib.", "software.bernie.geckolib."};
    private static final GeckoEntityModel API = load();

    private final Class<?> renderer;
    private final Class<?> animatable;
    private final Method getModel;
    private final List<Method> modelResources;
    private final List<Method> bakedGetters;
    private final Method roots;
    private final Method children;
    private final Method hideChildren;
    private final List<Method> prepares;
    private final List<Method> cubeDraws;
    private final List<Method> rendererTextures;
    private final List<Method> modelTextures;
    private final List<Method> colors;
    private final Method createState;
    private final List<Method> extractStates;
    private final ScaleFields scale;

    // GeoEntityRenderer.withScale 的缩放独立于实体的 scale 属性。字段不可见时仍可绘制基础模型。
    private record ScaleFields(Field width, Field height) {
        static ScaleFields find(String root) {
            for (String name : new String[]{"renderer.base.GeoEntityRenderer", "renderer.GeoEntityRenderer"}) {
                try {
                    Class<?> type = Class.forName(root + name, false, GeckoEntityModel.class.getClassLoader());
                    Field width = type.getDeclaredField("scaleWidth");
                    Field height = type.getDeclaredField("scaleHeight");
                    if (width.trySetAccessible() && height.trySetAccessible()) {
                        return new ScaleFields(width, height);
                    }
                } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                    // 该版本不提供这些字段时仍可绘制基础模型。
                }
            }
            return null;
        }

        void apply(Object renderer, PoseStack pose) throws IllegalAccessException {
            if (!width.getDeclaringClass().isInstance(renderer)) {
                return;
            }
            float w = width.getFloat(renderer);
            float h = height.getFloat(renderer);
            pose.scale(w, h, w);
        }
    }

    private GeckoEntityModel(String root) throws ReflectiveOperationException {
        // 候选类名按 26.x 布局优先，再试 GeckoLib 4.x 旧布局。
        Class<?> rendererType = first(root, "renderer.base.GeoRenderer", "renderer.GeoRenderer");
        Class<?> animatableType = first(root, "animatable.GeoAnimatable");
        Class<?> modelType = first(root, "model.GeoModel", "model.base.GeoModel");
        Class<?> boneType = first(root, "cache.model.GeoBone", "cache.object.GeoBone");
        Class<?> bakedType = first(root, "cache.model.BakedGeoModel", "cache.object.BakedGeoModel");
        Class<?> utilType = first(root, "util.RenderUtil", "renderer.base.RenderUtil",
                "renderer.base.GeoRenderUtil", "util.RenderUtils");
        if (rendererType == null || animatableType == null || modelType == null
                || boneType == null || bakedType == null || utilType == null) {
            throw new ClassNotFoundException("GeckoLib 入口类不完整：" + root);
        }
        this.renderer = rendererType;
        this.animatable = animatableType;
        this.getModel = require(rendererType, "getGeoModel", 0);
        this.modelResources = collect(modelType, "getModelResource");
        if (modelResources.isEmpty()) {
            throw new NoSuchMethodException("GeckoLib 模型资源入口缺失：" + root);
        }
        this.bakedGetters = collect(modelType, "getBakedModel");
        if (bakedGetters.isEmpty()) {
            throw new NoSuchMethodException("GeckoLib 烘焙模型入口缺失：" + root);
        }
        this.roots = require(bakedType, "topLevelBones", 0);
        this.children = require(boneType, "getChildBones", 0);
        this.hideChildren = require(boneType, "isHidingChildren", 0);
        this.prepares = collect(utilType, "prepMatrixForBone");
        if (prepares.isEmpty()) {
            throw new NoSuchMethodException("GeckoLib 骨骼矩阵入口缺失：" + root);
        }
        List<Method> cubes = collect(rendererType, "renderCubesOfBone", "renderCubes");
        if (cubes.isEmpty()) {
            cubes = collect(utilType, "renderCubesOfBone", "renderCubes");
        }
        if (cubes.isEmpty()) {
            throw new NoSuchMethodException("GeckoLib 骨骼绘制入口缺失：" + root);
        }
        this.cubeDraws = cubes;
        this.rendererTextures = collect(rendererType, "getTextureLocation", "getTextureResource");
        this.modelTextures = collect(modelType, "getTextureResource", "getTextureLocation");
        if (rendererTextures.isEmpty() && modelTextures.isEmpty()) {
            throw new NoSuchMethodException("GeckoLib 贴图入口缺失：" + root);
        }
        this.colors = collect(rendererType, "getRenderColor");
        // 26.x 走渲染状态：renderer 先 createRenderState()，再把实体提取进状态；缺任一步则用旧式单参调用。
        this.createState = optional(rendererType, "createRenderState", 0);
        this.extractStates = collect(rendererType, "extractRenderState");
        this.scale = ScaleFields.find(root);
    }

    private static GeckoEntityModel load() {
        for (String root : ROOTS) {
            try {
                return new GeckoEntityModel(root);
            } catch (ClassNotFoundException | NoSuchMethodException absent) {
                // 该根包或接口布局不存在，继续尝试下一个候选。
            } catch (ReflectiveOperationException | LinkageError | RuntimeException incompatible) {
                ExporterLog.LOG.debug("GeckoLib 模型接口不可用（{}）", root, incompatible);
            }
        }
        return null;
    }

    private static Class<?> first(String root, String... names) {
        for (String name : names) {
            try {
                return Class.forName(root + name, false, GeckoEntityModel.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError ignored) {
                // 换下一个候选类名。
            }
        }
        return null;
    }

    private static Method require(Class<?> type, String name, int arity) throws NoSuchMethodException {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == arity) {
                return method;
            }
        }
        throw new NoSuchMethodException(type.getName() + "#" + name + "/" + arity);
    }

    private static Method optional(Class<?> type, String name, int arity) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == arity) {
                return method;
            }
        }
        return null;
    }

    private static List<Method> collect(Class<?> type, String... names) {
        List<Method> out = new ArrayList<>();
        for (Method method : type.getMethods()) {
            for (String name : names) {
                if (method.getName().equals(name)) {
                    out.add(method);
                    break;
                }
            }
        }
        // 参数少的重载优先，避免带额外可选参数的方法抢先匹配。
        out.sort(Comparator.comparingInt(Method::getParameterCount));
        return out;
    }

    static boolean supports(Object renderer, Object entity) {
        return API != null && API.renderer.isInstance(renderer) && API.animatable.isInstance(entity);
    }

    static List<Quad> capture(Object renderer, Object entity, PoseStack pose) throws ReflectiveOperationException {
        Object model = API.getModel.invoke(renderer);
        if (model == null) {
            return List.of();
        }
        Object state = API.state(renderer, entity);
        Object resource = API.firstValue(API.modelResources, model, entity, state, renderer);
        if (resource == null) {
            throw new NoSuchMethodException("GeckoLib 模型资源为空");
        }
        Object baked = API.baked(model, resource);
        if (baked == null) {
            throw new NoSuchMethodException("GeckoLib 烘焙模型为空");
        }
        Identifier texture = API.texture(renderer, model, entity, state);
        if (texture == null) {
            throw new NoSuchMethodException("GeckoLib 主贴图为空");
        }
        int color = API.color(renderer, entity, state);
        pose.pushPose();
        try {
            if (API.scale != null) {
                API.scale.apply(renderer, pose);
            }
            return BlockEntityModelCapture.recordModel(texture, vertices ->
                    API.draw(renderer, pose, (List<?>) API.roots.invoke(baked), vertices, color));
        } finally {
            pose.popPose();
        }
    }

    /** 26.x 状态化渲染：先建状态并把实体字段提取进去；旧版没有这两个方法时返回 null。 */
    private Object state(Object renderer, Object entity) throws ReflectiveOperationException {
        if (createState == null || extractStates.isEmpty()) {
            return null;
        }
        Object state = createState.invoke(renderer);
        if (state == null) {
            return null;
        }
        for (Method method : extractStates) {
            Object[] args = buildArgs(method, entity, state, 1.0F);
            if (args == null) {
                continue;
            }
            method.invoke(renderer, args);
            return state;
        }
        return null;
    }

    private Object baked(Object model, Object resource) throws ReflectiveOperationException {
        for (Method method : bakedGetters) {
            Class<?>[] types = method.getParameterTypes();
            if (types.length == 1 && matches(types[0], resource)) {
                return method.invoke(model, resource);
            }
        }
        throw new NoSuchMethodException("getBakedModel 不接受模型资源 " + resource.getClass().getName());
    }

    private Identifier texture(Object renderer, Object model, Object entity, Object state)
            throws ReflectiveOperationException {
        Object value = firstValue(rendererTextures, renderer, entity, state, renderer);
        if (value == null) {
            value = firstValue(modelTextures, model, entity, state, renderer);
        }
        return value instanceof Identifier location ? location : null;
    }

    private int color(Object renderer, Object entity, Object state) {
        for (Method method : colors) {
            try {
                Object[] args = buildArgs(method, entity, state, 1.0F,
                        Integer.valueOf(BlockEntityModelCapture.LIGHT));
                if (args == null) {
                    continue;
                }
                Object value = method.invoke(renderer, args);
                if (value instanceof Number number) {
                    return number.intValue();
                }
                if (value != null) {
                    Method argb = value.getClass().getMethod("argbInt");
                    Object packed = argb.invoke(value);
                    if (packed instanceof Number number) {
                        return number.intValue();
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // 个别模组仅在完整渲染阶段计算颜色，取不到时按白色处理。
            }
        }
        return -1;
    }

    private Object firstValue(List<Method> methods, Object target, Object... pool)
            throws ReflectiveOperationException {
        for (Method method : methods) {
            Object[] args = buildArgs(method, pool);
            if (args == null) {
                continue;
            }
            Object value = method.invoke(target, args);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /** 按参数类型从候选池里取第一个可赋值的实参；有任一参数填不上就返回 null 跳过该方法。 */
    private static Object[] buildArgs(Method method, Object... pool) {
        Class<?>[] types = method.getParameterTypes();
        Object[] args = new Object[types.length];
        boolean[] used = new boolean[pool.length];
        for (int i = 0; i < types.length; i++) {
            Object chosen = null;
            for (int p = 0; p < pool.length; p++) {
                if (!used[p] && matches(types[i], pool[p])) {
                    chosen = pool[p];
                    used[p] = true;
                    break;
                }
            }
            if (chosen == null) {
                return null;
            }
            args[i] = chosen;
        }
        return args;
    }

    private static boolean matches(Class<?> type, Object value) {
        if (value == null) {
            return false;
        }
        if (type.isPrimitive()) {
            if (type == int.class) {
                return value instanceof Integer;
            }
            if (type == float.class) {
                return value instanceof Float;
            }
            if (type == boolean.class) {
                return value instanceof Boolean;
            }
            return false;
        }
        return type.isInstance(value);
    }

    private void draw(Object renderer, PoseStack pose, List<?> bones, VertexConsumer vertices, int color)
            throws ReflectiveOperationException {
        if (bones == null) {
            return;
        }
        for (Object part : bones) {
            pose.pushPose();
            try {
                invokePrepare(renderer, pose, part);
                invokeCubes(renderer, pose, part, vertices, color);
                if (!(boolean) hideChildren.invoke(part)) {
                    draw(renderer, pose, (List<?>) children.invoke(part), vertices, color);
                }
            } finally {
                pose.popPose();
            }
        }
    }

    private void invokePrepare(Object renderer, PoseStack pose, Object part) throws ReflectiveOperationException {
        for (Method method : prepares) {
            Object[] args = buildArgs(method, pose, part, 1.0F);
            if (args == null) {
                continue;
            }
            if (Modifier.isStatic(method.getModifiers())) {
                method.invoke(null, args);
                return;
            }
            if (method.getDeclaringClass().isInstance(renderer)) {
                method.invoke(renderer, args);
                return;
            }
        }
        throw new NoSuchMethodException("GeckoLib 骨骼矩阵方法无法调用");
    }

    private void invokeCubes(Object renderer, PoseStack pose, Object part, VertexConsumer vertices, int color)
            throws ReflectiveOperationException {
        Object[] pool = {pose, part, vertices, Integer.valueOf(BlockEntityModelCapture.LIGHT),
                Integer.valueOf(OverlayTexture.NO_OVERLAY), Integer.valueOf(color)};
        for (Method method : cubeDraws) {
            Object[] args = buildArgs(method, pool);
            if (args == null) {
                continue;
            }
            if (Modifier.isStatic(method.getModifiers())) {
                method.invoke(null, args);
                return;
            }
            if (method.getDeclaringClass().isInstance(renderer)) {
                method.invoke(renderer, args);
                return;
            }
        }
        throw new NoSuchMethodException("GeckoLib 骨骼绘制方法无法调用");
    }
}
