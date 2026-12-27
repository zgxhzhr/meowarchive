package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.Polygon;
import net.minecraft.client.model.SheepFurModel;
import net.minecraft.client.model.SheepModel;
import net.minecraft.client.model.SlimeModel;
import net.minecraft.client.model.Vertex;
import net.minecraft.client.model.geom.Cube;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.monster.Slime;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 1.14 还没有可替换的顶点缓冲。读取渲染器实际选用的模型部件及其贴图，包含模组的子类。 */
final class LegacyEntityModels {
    private static final float[] WHITE = {1, 1, 1};

    private LegacyEntityModels() {}

    @SuppressWarnings("unchecked")
    static List<Quad> capture(Entity entity) throws ReflectiveOperationException {
        if (!(entity instanceof LivingEntity)) return Collections.emptyList();
        LivingEntity mob = (LivingEntity) entity;
        Object renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
        if (!(renderer instanceof LivingEntityRenderer)) return Collections.emptyList();
        EntityModel<LivingEntity> model = (EntityModel<LivingEntity>) ((LivingEntityRenderer<?, ?>) renderer).getModel();
        ResourceLocation texture = textureOf(renderer, entity);
        if (model == null || texture == null) return Collections.emptyList();

        List<Quad> out = new ArrayList<>();
        boolean slime = model.getClass() == SlimeModel.class && mob instanceof Slime;
        float scale = slime ? ((Slime) mob).getSize() : mob.isBaby() ? 0.5F : 1;
        poseAndAppend(out, model, mob, texture, scale, WHITE);
        if (out.isEmpty()) return out;
        // 原版的羊毛和史莱姆外壳是由额外图层绘制的，不在主模型中。
        if (mob instanceof Sheep && model.getClass() == SheepModel.class
                && !((Sheep) mob).isSheared()) {
            Sheep sheep = (Sheep) mob;
            poseAndAppend(out, new SheepFurModel<>(), sheep,
                    new ResourceLocation("minecraft", "textures/entity/sheep/sheep_fur.png"),
                    scale, Sheep.getColorArray(sheep.getColor()));
        } else if (slime) {
            append(out, new SlimeModel<>(0), texture, mob.yRot, scale, WHITE);
        }
        return out;
    }

    // 通过签名定位受保护的方法和私有字段，避免依赖开发环境的字段名。
    private static ResourceLocation textureOf(Object renderer, Entity entity) throws ReflectiveOperationException {
        for (Method method : EntityRenderer.class.getDeclaredMethods()) {
            if (method.getReturnType() == ResourceLocation.class && method.getParameterCount() == 1
                    && method.getParameterTypes()[0] == Entity.class && !Modifier.isStatic(method.getModifiers())) {
                method.setAccessible(true);
                return (ResourceLocation) method.invoke(renderer, entity);
            }
        }
        return null;
    }

    private static <T extends LivingEntity> void poseAndAppend(List<Quad> out, EntityModel<T> model, T mob,
                                                              ResourceLocation texture, float scale, float[] color)
            throws ReflectiveOperationException {
        // 渲染器会在多个实体之间复用模型，导出后还原共享的姿态。
        List<Pose> saved = new ArrayList<>();
        for (ModelPart part : model.cubes) saved.add(new Pose(part));
        boolean young = model.young, riding = model.riding;
        float attack = model.attackTime;
        try {
            model.young = mob.isBaby();
            model.riding = mob.isPassenger();
            model.attackTime = 0;
            model.prepareMobModel(mob, 0, 0, 0);
            model.setupAnim(mob, 0, 0, mob.tickCount, mob.yHeadRot - mob.yBodyRot, mob.xRot, 1 / 16F);
            append(out, model, texture, mob.yRot, scale, color);
        } finally {
            model.young = young;
            model.riding = riding;
            model.attackTime = attack;
            for (Pose pose : saved) pose.restore();
        }
    }

    private static Set<ModelPart> roots(EntityModel<?> model) throws IllegalAccessException {
        // 子类替换掉的旧部件仍留在 model.cubes 中，例如牛的头和身体。优先遍历当前引用。
        Set<ModelPart> parts = new LinkedHashSet<>();
        for (Class<?> c = model.getClass(); c != EntityModel.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                Class<?> type = field.getType();
                if (!ModelPart.class.isAssignableFrom(type) && !ModelPart[].class.isAssignableFrom(type)
                        && !List.class.isAssignableFrom(type)) continue;
                field.setAccessible(true);
                Object value = field.get(model);
                if (value instanceof ModelPart) parts.add((ModelPart) value);
                if (value instanceof ModelPart[]) Collections.addAll(parts, (ModelPart[]) value);
                if (value instanceof List) {
                    for (Object part : (List<?>) value) if (part instanceof ModelPart) parts.add((ModelPart) part);
                }
            }
        }
        parts.remove(null);
        if (parts.isEmpty()) parts.addAll(model.cubes);
        for (ModelPart part : model.cubes) {
            if (part.children != null) parts.removeAll(part.children);
        }
        return parts;
    }

    static void append(List<Quad> out, EntityModel<?> model, ResourceLocation texture, float yaw,
                       float scale, float[] color) throws ReflectiveOperationException {
        for (Field field : Cube.class.getDeclaredFields()) {
            if (field.getType() != Polygon[].class || Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            Set<ModelPart> visited = new LinkedHashSet<>();
            Transform base = Transform.body(yaw, scale);
            for (ModelPart part : roots(model)) {
                visit(part, base, visited, field, out, texture, color);
            }
            return;
        }
    }

    private static void visit(ModelPart part, Transform parent, Set<ModelPart> visited, Field faces,
                              List<Quad> out, ResourceLocation texture, float[] color) throws IllegalAccessException {
        if (part == null || !part.visible || part.neverRender || !visited.add(part)) return;
        Transform pose = parent.child(part);
        for (Cube cube : part.cubes) {
            for (Polygon face : (Polygon[]) faces.get(cube)) {
                if (face == null || face.vertices.length != 4) continue;
                Quad q = new Quad();
                q.texture = texture;
                for (int i = 0; i < 4; i++) {
                    Vertex v = face.vertices[i];
                    pose.put(q.xyz, i * 3, v.pos.x, v.pos.y, v.pos.z);
                    q.uv[i * 2] = v.u;
                    q.uv[i * 2 + 1] = v.v;
                }
                float shade = shade(q.xyz);
                q.r = color[0] * shade;
                q.g = color[1] * shade;
                q.b = color[2] * shade;
                out.add(q);
            }
        }
        if (part.children != null) {
            for (ModelPart child : part.children) visit(child, pose, visited, faces, out, texture, color);
        }
    }

    private static float shade(float[] p) {
        float ax = p[3] - p[0], ay = p[4] - p[1], az = p[5] - p[2];
        float bx = p[6] - p[0], by = p[7] - p[1], bz = p[8] - p[2];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        double length = Math.sqrt(nx * nx + ny * ny + nz * nz);
        return length == 0 ? 1 : (float) (0.83 + 0.17 * ny / length);
    }

    private static final class Pose {
        final ModelPart part;
        final float x, y, z, rx, ry, rz, tx, ty, tz;
        final boolean visible, hidden;

        Pose(ModelPart part) {
            this.part = part;
            x = part.x; y = part.y; z = part.z;
            rx = part.xRot; ry = part.yRot; rz = part.zRot;
            tx = part.translateX; ty = part.translateY; tz = part.translateZ;
            visible = part.visible;
            hidden = part.neverRender;
        }

        void restore() {
            part.x = x; part.y = y; part.z = z;
            part.xRot = rx; part.yRot = ry; part.zRot = rz;
            part.translateX = tx; part.translateY = ty; part.translateZ = tz;
            part.visible = visible;
            part.neverRender = hidden;
        }
    }

    /** 部件使用像素坐标，先旋转再平移到父节点，最后以脚底为原点转成方块坐标。 */
    private interface Transform {
        void put(float[] xyz, int i, double x, double y, double z);

        static Transform body(float yaw, float scale) {
            double cos = Math.cos(Math.toRadians(yaw)), sin = Math.sin(Math.toRadians(yaw));
            double unit = scale / 16.0;
            return (xyz, i, x, y, z) -> {
                xyz[i] = (float) ((cos * x + sin * z) * unit);
                xyz[i + 1] = (float) ((24 - y) * unit);
                xyz[i + 2] = (float) ((sin * x - cos * z) * unit);
            };
        }

        default Transform child(ModelPart p) {
            double cx = Math.cos(p.xRot), sx = Math.sin(p.xRot);
            double cy = Math.cos(p.yRot), sy = Math.sin(p.yRot);
            double cz = Math.cos(p.zRot), sz = Math.sin(p.zRot);
            double tx = p.x + 16 * p.translateX, ty = p.y + 16 * p.translateY, tz = p.z + 16 * p.translateZ;
            return (xyz, i, x, y, z) -> {
                double y1 = cx * y - sx * z, z1 = sx * y + cx * z;
                double x2 = cy * x + sy * z1, z2 = cy * z1 - sy * x;
                put(xyz, i, cz * x2 - sz * y1 + tx, sz * x2 + cz * y1 + ty, z2 + tz);
            };
        }
    }
}
