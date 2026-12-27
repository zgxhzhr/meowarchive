package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

/**
 * GeckoLib 1.16（geckolib3）可选适配。只缓存反射接口，不跨实体或资源重载缓存模型、贴图和骨骼状态。
 *
 * <p>接口依据 GeckoLib 1.16 分支（提交 a79c94248a2793c75fb7a052f7c29cb2f9d66f89）的
 * {@code IGeoRenderer}/{@code GeoModelProvider}/{@code GeoModel}/{@code GeoBone} 源码，并按
 * 发布 JAR 核对：Forge 的入口在 {@code renderers.geo}，Fabric 在 {@code renderer.geo}，
 * 两端共用本节其余类路径。{@code getWidthScale}/{@code getHeightScale} 在 3.0.95 里还是
 * {@code GeoEntityRenderer} 的保护方法，在 3.0.106/3.0.107 提升为 {@code IGeoRenderer} 的公开默认方法，
 * 这里按可选处理，缺失时只跳过宽高缩放。该适配只用反射触达 GeckoLib，已用发布 JAR（Forge 3.0.95/3.0.106、Fabric 3.0.95/3.0.107）做反射签名核对，但未在真实 1.16 整合包或游戏内实测；
 * 未安装时 {@code supports} 返回 false，实体继续走普通主模型或贴片。
 */
final class GeckoEntityModel {
    private static final String ROOT = "software.bernie.geckolib3.";
    private static final GeckoEntityModel API = load();

    private final Class<?> renderer;
    private final Class<?> animatable;
    private final Class<?> model;
    private final Class<?> bone;
    private final Method getProvider;
    private final Method getModelLocation;
    private final Method getModel;
    private final Method rendererTexture;
    private final Method providerTexture;
    private final Method prepare;
    private final Method drawCubes;
    private final Method childHidden;
    private final Field children;
    private final Field roots;
    private final Method widthScale;
    private final Method heightScale;
    private final Method getColor;
    private final Method colorValue;

    private GeckoEntityModel(String rendererName, String entityRendererName) throws ReflectiveOperationException {
        renderer = type(rendererName);
        animatable = type("core.IAnimatable");
        Class<?> provider = type("model.provider.GeoModelProvider");
        model = type("geo.render.built.GeoModel");
        bone = type("geo.render.built.GeoBone");
        getProvider = renderer.getMethod("getGeoModelProvider");
        getModelLocation = provider.getMethod("getModelLocation", Object.class);
        getModel = provider.getMethod("getModel", ResourceLocation.class);
        rendererTexture = renderer.getMethod("getTextureLocation", Object.class);
        providerTexture = provider.getMethod("getTextureLocation", Object.class);
        // 1.16 的 IGeoRenderer 默认方法叫 preparePositionRotationScale，GeoEntityRenderer 覆盖了它。
        prepare = renderer.getMethod("preparePositionRotationScale", bone, PoseStack.class);
        drawCubes = renderer.getMethod("renderCubesOfBone", bone, PoseStack.class, VertexConsumer.class,
                int.class, int.class, float.class, float.class, float.class, float.class);
        childHidden = bone.getMethod("childBonesAreHiddenToo");
        children = bone.getField("childBones");
        roots = model.getField("topLevelBones");
        // renderEarly 按这两个值缩放；3.0.95 只在 GeoEntityRenderer 上以 protected 提供，3.0.106+ 才进接口。
        Class<?> entityRenderer = null;
        try {
            entityRenderer = type(entityRendererName);
        } catch (ClassNotFoundException ignored) {
            // 没有具体渲染器基类时只尝试接口方法。
        }
        widthScale = optionalScale(renderer, entityRenderer, "getWidthScale");
        heightScale = optionalScale(renderer, entityRenderer, "getHeightScale");
        Method color = null;
        Method accessor = null;
        try {
            color = renderer.getMethod("getRenderColor", Object.class, float.class, PoseStack.class,
                    MultiBufferSource.class, VertexConsumer.class, int.class);
            // 3.0.95+ 返回 geckolib 的 Color（getColor），更早的 3.0.x 返回 java.awt.Color（getRGB）。
            Class<?> colorType = color.getReturnType();
            try {
                accessor = colorType.getMethod("getColor");
            } catch (NoSuchMethodException older) {
                accessor = colorType.getMethod("getRGB");
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // 个别 1.16 补丁版可能调整颜色接口，缺失时按白色绘制。
        }
        getColor = color;
        colorValue = accessor;
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(ROOT + name, false, GeckoEntityModel.class.getClassLoader());
    }

    /** 公开方法优先；否则沿具体渲染器基类查找 protected 方法（3.0.95 的宽高缩放）。 */
    private static Method optionalMethod(Class<?> iface, Class<?> base, String name, Class<?>... params) {
        try {
            return iface.getMethod(name, params);
        } catch (NoSuchMethodException ignored) {
        }
        if (base != null) {
            for (Class<?> current = base; current != null && current != Object.class;
                 current = current.getSuperclass()) {
                try {
                    Method method = current.getDeclaredMethod(name, params);
                    method.setAccessible(true);
                    return method;
                } catch (NoSuchMethodException ignored) {
                } catch (RuntimeException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * 3.0.95 的宽高缩放不在接口上：Forge 包以 {@code (Object)} 桥接方法提供，
     * Fabric 包则直接是擦除到 {@code LivingEntity} 的 protected 方法。
     */
    private static Method optionalScale(Class<?> iface, Class<?> base, String name) {
        Method method = optionalMethod(iface, base, name, Object.class);
        if (method == null) {
            method = optionalMethod(iface, base, name, LivingEntity.class);
        }
        return method;
    }

    private static GeckoEntityModel load() {
        try {
            return new GeckoEntityModel("renderers.geo.IGeoRenderer", "renderers.geo.GeoEntityRenderer");
        } catch (ClassNotFoundException absent) {
            // 不是 Forge 版 GeckoLib，继续尝试 Fabric 版入口。
        } catch (ReflectiveOperationException | LinkageError | RuntimeException incompatible) {
            ExporterLog.LOG.debug("GeckoLib 1.16 Forge 模型接口不可用", incompatible);
        }
        try {
            return new GeckoEntityModel("renderer.geo.IGeoRenderer", "renderer.geo.GeoEntityRenderer");
        } catch (ClassNotFoundException absent) {
            // 两端入口都不存在：未安装 GeckoLib，静默关闭适配。
            return null;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException incompatible) {
            ExporterLog.LOG.debug("GeckoLib 1.16 Fabric 模型接口不可用", incompatible);
            return null;
        }
    }

    static boolean supports(Object renderer, Object entity) {
        return API != null && API.renderer.isInstance(renderer) && API.animatable.isInstance(entity);
    }

    static List<Quad> capture(Object renderer, Object entity, PoseStack pose) throws ReflectiveOperationException {
        Object provider = API.getProvider.invoke(renderer);
        ResourceLocation location = (ResourceLocation) API.getModelLocation.invoke(provider, entity);
        Object baked = API.getModel.invoke(provider, location);
        if (baked == null) {
            return Collections.emptyList();
        }
        ResourceLocation texture;
        try {
            texture = (ResourceLocation) API.rendererTexture.invoke(renderer, entity);
        } catch (ReflectiveOperationException failed) {
            texture = null;
        }
        if (texture == null) {
            texture = (ResourceLocation) API.providerTexture.invoke(provider, entity);
        }
        float red = 1.0F, green = 1.0F, blue = 1.0F, alpha = 1.0F;
        try {
            if (API.getColor != null && API.colorValue != null) {
                int tint = (int) API.colorValue.invoke(API.getColor.invoke(renderer, entity, 1.0F, pose,
                        null, null, BlockEntityModelCapture.LIGHT));
                red = ((tint >> 16) & 0xFF) / 255.0F;
                green = ((tint >> 8) & 0xFF) / 255.0F;
                blue = (tint & 0xFF) / 255.0F;
                alpha = ((tint >>> 24) & 0xFF) / 255.0F;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // 个别模组仅在完整渲染阶段计算颜色，取不到时按白色。
        }
        final float r = red, g = green, b = blue, a = alpha;
        pose.pushPose();
        try {
            // 1.16 的 GeoEntityRenderer 在 renderEarly 里按 getWidthScale/getHeightScale 缩放，
            // 不会乘 LivingEntity.getScale()；缺失这两个方法时保持 1。
            if (API.widthScale != null && API.heightScale != null) {
                float width = (float) API.widthScale.invoke(renderer, entity);
                float height = (float) API.heightScale.invoke(renderer, entity);
                pose.scale(width, height, width);
            }
            return BlockEntityModelCapture.recordModel(texture, vertices ->
                    API.draw(renderer, pose, roots(baked), vertices, r, g, b, a));
        } finally {
            pose.popPose();
        }
    }

    private static List<?> roots(Object baked) throws IllegalAccessException {
        Object value = API.roots.get(baked);
        return value instanceof List<?> ? (List<?>) value : Collections.emptyList();
    }

    private void draw(Object renderer, PoseStack pose, List<?> bones, VertexConsumer vertices,
                      float red, float green, float blue, float alpha) throws ReflectiveOperationException {
        for (Object part : bones) {
            if (part == null || !bone.isInstance(part)) {
                continue;
            }
            pose.pushPose();
            try {
                prepare.invoke(renderer, pose, part);
                // 交给 GeckoLib 处理隐藏骨骼、立方体枢轴、旋转、镜像和 UV，绕开全局缓冲及附加层。
                drawCubes.invoke(renderer, pose, part, vertices, BlockEntityModelCapture.LIGHT,
                        OverlayTexture.NO_OVERLAY, red, green, blue, alpha);
                if (!(boolean) childHidden.invoke(part)) {
                    Object next = children.get(part);
                    if (next instanceof List<?>) {
                        draw(renderer, pose, (List<?>) next, vertices, red, green, blue, alpha);
                    }
                }
            } finally {
                pose.popPose();
            }
        }
    }
}
