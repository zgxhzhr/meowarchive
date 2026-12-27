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
import java.util.ArrayList;
import java.util.List;

/**
 * GeckoLib 3（Minecraft 1.17.1 / 1.18.2）可选适配。只缓存 API，不跨实体或资源重载缓存模型、贴图和动画状态。
 *
 * <p>接口按 GeckoLib 上游 1.17 / 1.18 分支源码做候选反射：渲染器入口为
 * {@code software.bernie.geckolib3.renderers.geo.IGeoRenderer}（另兼容旧版 Fabric 的
 * {@code renderer.geo} 包名），实体需实现 {@code software.bernie.geckolib3.core.IAnimatable}。
 * 模型经 {@code getGeoModelProvider()} 取得，再由 {@code GeoModelProvider} 的
 * {@code getModelLocation} / {@code getModel} 取 {@code GeoModel}；骨骼是
 * {@code GeoModel.topLevelBones} 字段中的 {@code GeoBone}。
 *
 * <p>两个分支的骨骼绘制入口不同：1.18.2 分支提供 {@code RenderUtils.prepMatrixForBone}
 * 与 {@code IGeoRenderer.renderCubesOfBone}，按“隐藏本体”和“隐藏子树”分别处理；
 * 1.17.1 分支只有旧的 {@code RenderUtils} 平移/旋转辅助和 {@code IGeoRenderer.renderRecursively}。
 * 适配器按所需方法是否存在选择遍历方式，缺类或缺方法时 {@link #supports} 返回 false，
 * 由调用方安全退回普通模型或贴片。GeckoLib 类型不出现在公共必需签名或字段里。
 *
 * <p>依据为上游分支源码（1.17：Forge 3.0.15 / Fabric 3.0.32；1.18：Forge 3.0.57 / Fabric 3.0.80），
 * 未在安装 GeckoLib 3 的整合包中实测。
 */
final class GeckoEntityModel {
    private static final String ROOT = "software.bernie.geckolib3.";
    /** GeckoLib 3.0.x 各加载器的渲染器接口包名；1.17.1 起 Fabric 与 Forge 都用 renderers.geo。 */
    private static final String[] RENDERER_TYPES = {
            ROOT + "renderers.geo.IGeoRenderer",
            ROOT + "renderer.geo.IGeoRenderer",
    };
    private static final GeckoEntityModel API = load();

    private final Class<?>[] renderers;
    private final Class<?> animatable;
    private final Field roots;
    private final Field children;
    private final Method getProvider;
    private final Method getTexture;
    private final Method providerTexture;
    private final Method modelLocation;
    private final Method getModel;
    private final Method getColor;
    private final Method colorRed, colorGreen, colorBlue, colorAlpha;
    private final Method widthScale, heightScale;
    private final Method prepMatrix;
    private final Method renderCubes;
    private final Method hideChildren;
    private final Method renderRecursively;

    private GeckoEntityModel() throws ReflectiveOperationException {
        List<Class<?>> found = new ArrayList<>();
        for (String name : RENDERER_TYPES) {
            try {
                found.add(Class.forName(name, false, GeckoEntityModel.class.getClassLoader()));
            } catch (ClassNotFoundException ignored) {
                // 只装了其中一种包名时跳过另一种候选。
            }
        }
        if (found.isEmpty()) throw new ClassNotFoundException(RENDERER_TYPES[0]);
        renderers = found.toArray(new Class<?>[0]);
        Class<?> renderer = renderers[0];
        animatable = type("core.IAnimatable");
        Class<?> provider = type("model.provider.GeoModelProvider");
        Class<?> bone = type("geo.render.built.GeoBone");
        roots = type("geo.render.built.GeoModel").getField("topLevelBones");
        children = bone.getField("childBones");
        getProvider = renderer.getMethod("getGeoModelProvider");
        // IGeoRenderer<T> 的 T 无界，擦除后参数是 Object；不能按 IAnimatable 查找。
        getTexture = renderer.getMethod("getTextureLocation", Object.class);
        getColor = renderer.getMethod("getRenderColor", Object.class, float.class, PoseStack.class,
                MultiBufferSource.class, VertexConsumer.class, int.class);
        Class<?> color = getColor.getReturnType();
        colorRed = color.getMethod("getRed");
        colorGreen = color.getMethod("getGreen");
        colorBlue = color.getMethod("getBlue");
        colorAlpha = color.getMethod("getAlpha");
        modelLocation = provider.getMethod("getModelLocation", Object.class);
        providerTexture = provider.getMethod("getTextureLocation", Object.class);
        getModel = provider.getMethod("getModel", ResourceLocation.class);

        Method prep = null;
        Method cubes = null;
        Method hidden = null;
        try {
            // 1.18.2 分支：每层骨骼独立压入矩阵，再让渲染器只画该骨骼的立方体。
            prep = type("util.RenderUtils").getMethod("prepMatrixForBone", PoseStack.class, bone);
            cubes = renderer.getMethod("renderCubesOfBone", bone, PoseStack.class, VertexConsumer.class,
                    int.class, int.class, float.class, float.class, float.class, float.class);
            hidden = bone.getMethod("childBonesAreHiddenToo");
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // 1.17.1 分支没有这些入口，改用 renderRecursively。
            prep = null;
            cubes = null;
            hidden = null;
        }
        Method recursive = null;
        if (prep == null || cubes == null || hidden == null) {
            recursive = renderer.getMethod("renderRecursively", bone, PoseStack.class, VertexConsumer.class,
                    int.class, int.class, float.class, float.class, float.class, float.class);
        }
        prepMatrix = prep;
        renderCubes = cubes;
        hideChildren = hidden;
        renderRecursively = recursive;

        Method width = null;
        Method height = null;
        try {
            width = renderer.getMethod("getWidthScale", Object.class);
            height = renderer.getMethod("getHeightScale", Object.class);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // 1.17.1 分支没有模型宽高缩放；GeoEntityRenderer 默认值也是 1。
            width = null;
            height = null;
        }
        widthScale = width;
        heightScale = height;
    }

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
        if (API == null || !API.animatable.isInstance(entity)) return false;
        for (Class<?> type : API.renderers) {
            if (type.isInstance(renderer)) return true;
        }
        return false;
    }

    static List<Quad> capture(Object renderer, Object entity, PoseStack pose) throws ReflectiveOperationException {
        Object provider = API.getProvider.invoke(renderer);
        if (provider == null) return List.of();
        ResourceLocation location = (ResourceLocation) API.modelLocation.invoke(provider, entity);
        if (location == null) return List.of();
        Object model = API.getModel.invoke(provider, location);
        if (model == null) return List.of();
        ResourceLocation texture;
        try {
            texture = (ResourceLocation) API.getTexture.invoke(renderer, entity);
        } catch (ReflectiveOperationException failed) {
            texture = null;
        }
        if (texture == null) texture = (ResourceLocation) API.providerTexture.invoke(provider, entity);
        // 颜色默认不透明白；个别模组只在完整渲染阶段计算颜色，取不到就按白色绘制。
        float red = 1F, green = 1F, blue = 1F, alpha = 1F;
        try {
            Object color = API.getColor.invoke(renderer, entity, 1F, pose, null, null,
                    BlockEntityModelCapture.LIGHT);
            if (color != null) {
                red = (int) API.colorRed.invoke(color) / 255F;
                green = (int) API.colorGreen.invoke(color) / 255F;
                blue = (int) API.colorBlue.invoke(color) / 255F;
                alpha = (int) API.colorAlpha.invoke(color) / 255F;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // 个别模组读取渲染缓冲时可能抛空指针，退回白色。
        }
        float r = red, g = green, b = blue, a = alpha;
        pose.pushPose();
        try {
            // 与 GeoEntityRenderer.render 一致：旋转之后抬升 0.01 格，再由 renderEarly 乘模型宽高缩放。
            pose.translate(0, 0.01F, 0);
            if (API.widthScale != null && API.heightScale != null) {
                float w = (float) API.widthScale.invoke(renderer, entity);
                float h = (float) API.heightScale.invoke(renderer, entity);
                if (w != 1F || h != 1F) pose.scale(w, h, w);
            }
            return BlockEntityModelCapture.recordModel(texture, vertices ->
                    API.draw(renderer, pose, (List<?>) API.roots.get(model), vertices, r, g, b, a));
        } finally {
            pose.popPose();
        }
    }

    private void draw(Object renderer, PoseStack pose, List<?> bones, VertexConsumer vertices,
                      float r, float g, float b, float a) throws ReflectiveOperationException {
        for (Object part : bones) {
            if (part == null) continue;
            pose.pushPose();
            try {
                if (renderCubes != null) {
                    // 1.18.2：按图层默认实现逐骨绘制，绕开 GeoEntityRenderer 的层渲染和
                    // 依赖完整渲染流程（dispatchedMat）的追踪变换。
                    prepMatrix.invoke(null, pose, part);
                    renderCubes.invoke(renderer, part, pose, vertices, BlockEntityModelCapture.LIGHT,
                            OverlayTexture.NO_OVERLAY, r, g, b, a);
                    if (!(boolean) hideChildren.invoke(part)) {
                        draw(renderer, pose, (List<?>) children.get(part), vertices, r, g, b, a);
                    }
                } else {
                    // 1.17.1：renderRecursively 自带隐藏骨骼、子骨骼与立方体枢轴处理。
                    renderRecursively.invoke(renderer, part, pose, vertices, BlockEntityModelCapture.LIGHT,
                            OverlayTexture.NO_OVERLAY, r, g, b, a);
                }
            } finally {
                pose.popPose();
            }
        }
    }
}
