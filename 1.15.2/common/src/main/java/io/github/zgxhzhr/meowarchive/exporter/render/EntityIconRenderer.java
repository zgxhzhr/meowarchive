package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.math.Vector3f;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import org.lwjgl.opengl.GL11;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 实体图标：客户端离屏渲染。
 * 每张只做一次 GL 绘制：多次重绘时上一轮的几何体会串进下一张纹理，表现为图标里出现重影。
 * 因此先画在一张放大一倍的画布上（保证翅膀、披风等超出碰撞箱的部分不被裁掉），
 * 再在纯 Java 侧裁出实际内容、缩放居中成目标尺寸。
 */
public final class EntityIconRenderer {
    /** 最近一次离屏渲染吞掉的异常，供虚空拍照做「渲染器探针」。 */
    private static volatile Throwable lastError;

    private EntityIconRenderer() {
    }

    public static void clearLastError() {
        lastError = null;
    }

    public static Throwable getLastError() {
        return lastError;
    }

    /**
     * 渲染器中途抛异常时，共享的 Tesselator 可能停在「正在构建」状态，
     * 之后任何绘制都会抛 Already building。探测/渲染失败后必须复位。
     */
    public static void resetTessellator() {
        try {
            BufferBuilder builder = Tesselator.getInstance().getBuilder();
            if (builder != null && builder.building()) {
                builder.discard();
            }
        } catch (Throwable ignored) {
        }
    }

    public static BufferedImage render(EntityType<?> type, int size) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        Entity entity;
        clearLastError();
        try {
            entity = type.create(mc.level);
        } catch (Throwable t) {
            lastError = t;
            return null;
        }
        if (entity == null) {
            return null;
        }
        try {
            entity.setPos(0.0, 0.0, 0.0);
            applyYaw(entity, resolveYaw(mc, entity));
            entity.setDeltaMovement(0.0, 0.0, 0.0);
            entity.setNoGravity(true);
            entity.tickCount = 20;
            normalizeSpawnState(entity);
            normalizeGrowth(entity);

            // 只做一次 GL 绘制，画在放大一倍的画布上（翅膀、披风、尾巴超出碰撞箱也裁不到），
            // 再在纯 Java 侧裁出真实内容、缩放居中。多次重绘容易把上一轮内容带进下一张纹理。
            int canvas = size * 2;
            float bbH = Math.max(entity.getBbHeight(), 0.2F);
            float bbW = Math.max(entity.getBbWidth(), 0.2F);
            float fit = canvas * 0.9F;
            float scale = Math.min(fit / (bbH * 1.25F), fit / (bbW * 2.6F));

            // y 向上：把模型脚底放在画布底部附近，身体向上生长，保证整只实体都在画布内。
            BufferedImage raw = drawFit(entity, canvas, canvas * 0.06F, scale);
            if (raw == null) {
                return null;
            }
            if (isGeckoLib(entity)) {
                // GeckoLib 的渲染器有状态：再画一次会推进动画/姿态，几何与探针那次不一致，
                // 表现为最终图里模型被压扁或只剩一条。因此只保留探针那次真实绘制的像素，
                // 裁剪、等比缩放与居中都交给 Java2D 完成，不再做第二次 GL 绘制。
                int[] box = contentBox(raw);
                if (box == null) {
                    return null;
                }
                return composeShot(raw, box, size, 0.88F);
            }
            return frame(raw, size);
        } catch (Throwable t) {
            lastError = t;
            resetTessellator();
            ExporterLog.LOG.debug("实体渲染异常 {}: {}", type, t.toString());
            return null;
        }
    }

    /**
     * 模型朝向：原版（LivingEntityRenderer）模型按 +Z 建模，30° 得到三分之四正面；
     * GeckoLib 等自定义渲染器的模型按 -Z 建模，同一变换下 30° 正好转到正侧面，
     * 取 15° 才能让脸朝向镜头（此前对它们沿用 150°，导致整体背对镜头）。
     */
    private static float resolveYaw(Minecraft mc, Entity entity) {
        return mc.getEntityRenderDispatcher().getRenderer(entity) instanceof LivingEntityRenderer
                ? 30.0F : 15.0F;
    }

    /**
    /**
     * 该实体的渲染器是否来自 GeckoLib（3.x/4.x）。
     * 这类渲染器每绘制一次都会推进动画状态，探针与最终两次绘制的几何可能不一致，
     * 因此只做一次真实绘制，其余交给 Java 合成。用反射判断，避免编译期硬依赖。
     */
    private static boolean isGeckoLib(Entity entity) {
        try {
            Object renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
            Class<?> type = renderer.getClass();
            while (type != null) {
                if (type.getName().startsWith("software.bernie.geckolib")) {
                    return true;
                }
                for (Class<?> itf : type.getInterfaces()) {
                    if (itf.getName().startsWith("software.bernie.geckolib")) {
                        return true;
                    }
                }
                type = type.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 统一设置实体的朝向（身体、头、历史角度一起改，避免插值产生偏转）。 */
    private static void applyYaw(Entity entity, float yaw) {
        // 1.16.5 没有旋转 setter，直接写公开字段；历史角度一起改，避免插值产生偏转。
        entity.yRot = yaw;
        entity.yRotO = yaw;
        entity.xRot = 0.0F;
        entity.xRotO = 0.0F;
        if (entity instanceof net.minecraft.world.entity.LivingEntity) {
            net.minecraft.world.entity.LivingEntity living =
                    (net.minecraft.world.entity.LivingEntity) entity;
            living.yBodyRot = yaw;
            living.yBodyRotO = yaw;
            living.yHeadRot = yaw;
            living.yHeadRotO = yaw;
        }
    }

    /** 裁出实际内容并缩放到目标尺寸：水平居中、底边对齐。 */
    /**
     * 反复缩小比例重绘，直到模型完整落进画布。
     * 碰撞箱远小于实际模型的实体（泰坦类）在初始比例下可能整块落在画布外，
     * draw 返回空不代表没有模型，必须继续缩小再测，否则会被误判成无模型。
     */
    private static BufferedImage drawFit(Entity entity, int canvas, float anchorY, float scale) {
        BufferedImage raw = null;
        boolean clipped = false;
        for (int attempt = 0; attempt < 18; attempt++) {
            clearLastError();
            raw = draw(entity, canvas, canvas / 2.0F, anchorY, scale);
            if (lastError != null) {
                return null;
            }
            int[] probe = raw == null ? null : contentBox(raw);
            if (probe == null) {
                scale *= 0.5F;
                continue;
            }
            clipped = probe[0] <= 0 || probe[1] <= 0
                    || probe[2] >= canvas - 1 || probe[3] >= canvas - 1;
            if (!clipped) {
                return raw;
            }
            scale *= 0.5F;
        }
        if (raw == null) {
            return null;
        }
        // 兜底：仍贴边时继续收缩，直到内容完整落入画布。
        for (int guard = 0; guard < 6 && clipped; guard++) {
            int[] probe = contentBox(raw);
            if (probe == null) {
                break;
            }
            clipped = probe[0] <= 0 || probe[1] <= 0
                    || probe[2] >= canvas - 1 || probe[3] >= canvas - 1;
            if (!clipped) {
                break;
            }
            scale *= 0.7F;
            BufferedImage retry = draw(entity, canvas, canvas / 2.0F, anchorY, scale);
            if (retry == null) {
                break;
            }
            raw = retry;
        }
        return raw;
    }

    private static BufferedImage frame(BufferedImage raw, int size) {
        int[] box = contentBox(raw);
        if (box == null) {
            return null;
        }
        int x0 = box[0];
        int y0 = box[1];
        int w = box[2] - box[0] + 1;
        int h = box[3] - box[1] + 1;
        float k = Math.min(size * 0.88F / w, size * 0.88F / h);
        float dw = w * k;
        float dh = h * k;
        float dx = (size - dw) / 2.0F;
        float dy = size * 0.94F - dh;

        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        // 放大小图用最近邻保持像素风，缩小时用双线性避免锯齿
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                k >= 1.0F ? java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
                        : java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(raw, Math.round(dx), Math.round(dy), Math.round(dx + dw), Math.round(dy + dh),
                x0, y0, x0 + w, y0 + h, null);
        g.dispose();
        return out;
    }

    /**
     * 把探针那次真实绘制的整张图按内容边界裁剪后等比缩放合成到目标画布：
     * 水平居中、底边对齐 0.94*size。用于 GeckoLib 等二次 GL 绘制会漂移的实体。
     */
    private static BufferedImage composeShot(BufferedImage shot, int[] box, int size, float margin) {
        int contentW = box[2] - box[0] + 1;
        int contentH = box[3] - box[1] + 1;
        float area = size * margin;
        float ratio = Math.min(area / contentW, area / contentH);
        int drawW = Math.max(1, Math.round(contentW * ratio));
        int drawH = Math.max(1, Math.round(contentH * ratio));
        int drawX = Math.round((size - drawW) / 2.0F);
        int drawY = Math.round(size * 0.94F - drawH);
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(shot, drawX, drawY, drawX + drawW, drawY + drawH,
                box[0], box[1], box[0] + contentW, box[1] + contentH, null);
        g.dispose();
        return out;
    }

    /**
     * 内容边界：以最大连通块为主体，并入与主体包围盒相接的其它块（翅膀分段、天线等），
     * 排除画面里与主体无关的孤立碎片（例如一起被冲进来的 HUD 元素）。
     */
    private static int[] contentBox(BufferedImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        boolean[] mask = new boolean[w * h];
        boolean anyMask = false;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((image.getRGB(x, y) >>> 24) > 8) {
                    mask[y * w + x] = true;
                    anyMask = true;
                }
            }
        }
        if (!anyMask) {
            return null;
        }
        int[] label = new int[w * h];
        int[][] boxes = new int[4096][];
        int count = 0;
        int[] stack = new int[w * h];
        for (int i = 0; i < w * h; i++) {
            if (!mask[i] || label[i] != 0) {
                continue;
            }
            int id = ++count;
            if (id >= boxes.length) {
                break;
            }
            int top = 0;
            stack[top++] = i;
            label[i] = id;
            int x0 = w;
            int y0 = h;
            int x1 = -1;
            int y1 = -1;
            while (top > 0) {
                int p = stack[--top];
                int px = p % w;
                int py = p / w;
                if (px < x0) {
                    x0 = px;
                }
                if (px > x1) {
                    x1 = px;
                }
                if (py < y0) {
                    y0 = py;
                }
                if (py > y1) {
                    y1 = py;
                }
                if (px > 0) {
                    top = push(mask, label, stack, top, p - 1, id);
                }
                if (px + 1 < w) {
                    top = push(mask, label, stack, top, p + 1, id);
                }
                if (py > 0) {
                    top = push(mask, label, stack, top, p - w, id);
                }
                if (py + 1 < h) {
                    top = push(mask, label, stack, top, p + w, id);
                }
            }
            // 包围盒 + 面积权重：用包围盒面积近似排序
            boxes[id] = new int[]{x0, y0, x1, y1, (x1 - x0 + 1) * (y1 - y0 + 1)};
        }
        if (count == 0) {
            return null;
        }
        int main = 1;
        for (int id = 2; id <= count && id < boxes.length && boxes[id] != null; id++) {
            if (boxes[id][4] > boxes[main][4]) {
                main = id;
            }
        }
        int[] result = {boxes[main][0], boxes[main][1], boxes[main][2], boxes[main][3]};
        // 并入与主体包围盒相接（含 4px 容差）的其它块
        for (int id = 1; id <= count && id < boxes.length; id++) {
            int[] b = boxes[id];
            if (b == null || id == main) {
                continue;
            }
            boolean near = b[0] <= result[2] + 4 && b[2] >= result[0] - 4
                    && b[1] <= result[3] + 4 && b[3] >= result[1] - 4;
            if (near) {
                result[0] = Math.min(result[0], b[0]);
                result[1] = Math.min(result[1], b[1]);
                result[2] = Math.max(result[2], b[2]);
                result[3] = Math.max(result[3], b[3]);
            }
        }
        return result;
    }

    private static int push(boolean[] mask, int[] label, int[] stack, int top, int p, int id) {
        if (mask[p] && label[p] == 0) {
            label[p] = id;
            stack[top++] = p;
        }
        return top;
    }

    /**
     * 裸建实体（未经 spawn）时，部分模组的生物会停留在 spawn 动画首帧（模型埋在地下或被隐藏），
     * 截出来是全透明。这里把常见的“已生成”开关置为 true，让模型回到待机姿态。
     * 只调用模组自带的公开 setter，不做 Minecraft 内部字段反射。
     */
    private static void normalizeSpawnState(Entity entity) {
        for (String name : new String[]{"setHasSpawned", "setSpawned"}) {
            try {
                Method setter = entity.getClass().getMethod(name, boolean.class);
                setter.invoke(entity, true);
                return;
            } catch (NoSuchMethodException ignored) {
                // 该实体没有这个开关，继续试下一个
            } catch (Throwable ignored) {
                // 调用失败不影响正常渲染
            }
        }
    }

    /**
     * MCreator 的"成长型"实体把模型缩放存在同步数据 growTick 里：
     * 未生成时默认是负值（本模组 -600 / -1100），渲染时缩放 = 基础值 + growTick * 0.02，
     * 在默认值下恰好为 0，模型被整体缩成零，离屏截出来就是全透明。
     * 这里把 growTick 置 0，让模型以基础体型出现；找不到该字段的实体直接跳过。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void normalizeGrowth(Entity entity) {
        try {
            Field accessorField = null;
            Class<?> type = entity.getClass();
            while (type != null && accessorField == null) {
                for (Field field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())
                            && "DATA_growTick".equalsIgnoreCase(field.getName())
                            && EntityDataAccessor.class.isAssignableFrom(field.getType())) {
                        accessorField = field;
                        break;
                    }
                }
                type = type.getSuperclass();
            }
            if (accessorField == null) {
                return;
            }
            EntityDataAccessor<?> accessor = (EntityDataAccessor<?>) accessorField.get(null);
            if (accessor != null) {
                SynchedEntityData data = entity.getEntityData();
                data.set((EntityDataAccessor) accessor, Integer.valueOf(0));
            }
        } catch (Throwable ignored) {
            // 非成长型实体或同步数据不可写时忽略
        }
    }

    /**
     * 用指定参数渲染实体。传入世界实体时不会改变其可见状态（内部做快照还原）。
     * 批量导出仍走 {@link #render(EntityType, int)}，行为保持不变。
     */
    public static BufferedImage render(Entity entity, int size, EntityRenderOptions options) {
        if (entity == null || options == null || size <= 0) {
            return null;
        }
        Snapshot snapshot = Snapshot.of(entity);
        try {
            float yaw = options.yaw == null ? resolveYaw(entity) : options.yaw;
            prepare(entity, yaw, options);

            float bbH = Math.max(entity.getBbHeight(), 0.2F);
            float bbW = Math.max(entity.getBbWidth(), 0.2F);
            float margin = clamp(options.margin, 0.4F, 1.0F);
            float fit = size * margin;
            float scale = Math.min(fit / bbH, fit / (bbW * 2.2F));
            float maxScale = size * 1.2F;

            float tx = size / 2.0F;
            // 1.15.2 的离屏投影是 y 向上，ty 表示脚底离画布底边的距离（6%）；读像素时会上下翻转。
            float ty = size * 0.06F;
            BufferedImage image;
            if (options.autoFit) {
                // 先在更大的画布上测出模型实际占据的像素范围，再一次性换算比例与位置。
                // 不依赖碰撞箱宽度估比例，也不假设“模型底边=原点”：部分渲染器会把模型画在原点下方。
                float target = size * margin;
                int probeSize = Math.max(size * 2, 256);
                float probeScale = probeSize * 0.7F / Math.max(Math.max(bbH, bbW), 0.2F);
                int[] box = null;
                boolean clipped = false;
                for (int attempt = 0; attempt < 18; attempt++) {
                    clearLastError();
                    BufferedImage probe = draw(entity, probeSize, yaw, options.pitch,
                            probeSize / 2.0F, probeSize / 2.0F, probeScale);
                    if (lastError != null) {
                        return null;
                    }
                    int[] candidate = probe == null ? null : robustBounds(probe);
                    if (candidate == null) {
                        probeScale *= 0.5F;
                        continue;
                    }
                    box = candidate;
                    clipped = box[0] <= 0 || box[1] <= 0
                            || box[2] >= probeSize - 1 || box[3] >= probeSize - 1;
                    if (!clipped) {
                        break;
                    }
                    probeScale *= 0.5F;
                }
                if (box == null) {
                    return null;
                }
                float contentW = box[2] - box[0] + 1;
                float contentH = box[3] - box[1] + 1;
                float scaleRatio = Math.min(Math.min(target / contentW, target / contentH),
                        maxScale / probeScale);
                scale = probeScale * scaleRatio;
                tx = size / 2.0F - ((box[0] + box[2]) / 2.0F - probeSize / 2.0F) * scaleRatio;
                // probe 边界是翻转后的图像坐标（y 向下）；换算成 y 向上的 ty，使底边落在 94% 处。
                ty = size * 0.06F + (box[3] - probeSize / 2.0F) * scaleRatio;
                image = draw(entity, size, yaw, options.pitch, tx, ty, scale);
                // 若最终换算仍全部落在画布外（比例估偏），继续缩小再画。
                for (int guard = 0; guard < 6 && image == null; guard++) {
                    scale *= 0.5F;
                    image = draw(entity, size, yaw, options.pitch, tx, ty, scale);
                }
                if (image == null) {
                    return null;
                }
                // 兜底：probe 用尽仍贴边时，以脚底为锚点继续收缩，直到内容完整落入画布。
                for (int guard = 0; guard < 6 && clipped && touchesEdge(image); guard++) {
                    scale *= 0.7F;
                    image = draw(entity, size, yaw, options.pitch, tx, ty, scale);
                    if (image == null) {
                        return null;
                    }
                }
                if (clipped) {
                    ExporterLog.LOG.warn("自动构图仍触边 type={} size={} probe={} box={} scale={}",
                            entity.getType(), size, probeSize, java.util.Arrays.toString(box), scale);
                }
            } else {
                image = draw(entity, size, yaw, options.pitch, tx, ty, scale);
                if (image == null) {
                    return null;
                }
            }

            // 用户缩放/偏移：绕画布中心缩放，再整体平移
            if (options.zoom != 1.0F || options.offsetX != 0.0F || options.offsetY != 0.0F) {
                float zx = size / 2.0F + (tx - size / 2.0F) * options.zoom + options.offsetX * size;
                // y 向上：正 offsetY 表示向上，直接加在 ty 上
                float zy = size / 2.0F + (ty - size / 2.0F) * options.zoom + options.offsetY * size;
                float zs = scale * options.zoom;
                BufferedImage zoomed = draw(entity, size, yaw, options.pitch, zx, zy, zs);
                if (zoomed != null) {
                    image = zoomed;
                    tx = zx;
                    ty = zy;
                }
            }

            image = applyBrightness(image, options.brightness);
            return finish(image, size, options, tx, ty);
        } catch (Throwable t) {
            lastError = t;
            resetTessellator();
            ExporterLog.LOG.debug("实体渲染异常 {}: {}", entity.getType(), t.toString());
            return null;
        } finally {
            snapshot.restore(entity);
        }
    }

    /** 模型朝向：原版（LivingEntityRenderer）模型按 +Z 建模，30° 得到三分之四正面；其余 15°。 */
    private static float resolveYaw(Entity entity) {
        try {
            if (Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity)
                    instanceof LivingEntityRenderer) {
                return 30.0F;
            }
        } catch (Throwable ignored) {
        }
        return 15.0F;
    }

    private static void prepare(Entity entity, float yaw, EntityRenderOptions options) {
        entity.setPos(0.0, 0.0, 0.0);
        // 1.15.2 没有旋转 setter，直接写公开字段；历史角度一起改，避免插值产生偏转。
        entity.yRot = yaw;
        entity.yRotO = yaw;
        entity.xRot = 0.0F;
        entity.xRotO = 0.0F;
        float headYaw = options.headYaw == null ? yaw : options.headYaw;
        entity.setYHeadRot(headYaw);
        if (entity instanceof LivingEntity) {
            LivingEntity living = (LivingEntity) entity;
            living.yBodyRot = yaw;
            living.yBodyRotO = yaw;
            living.yHeadRot = headYaw;
            living.yHeadRotO = headYaw;
        }
        entity.setDeltaMovement(0.0, 0.0, 0.0);
        entity.setNoGravity(true);
        entity.tickCount = Math.max(0, options.tick);
        normalizeSpawnState(entity);
        normalizeGrowth(entity);
    }

    /** 亮度在 Java2D 侧按乘法处理，避免实体渲染器重置 GL 颜色。 */
    private static BufferedImage applyBrightness(BufferedImage image, float brightness) {
        if (image == null) {
            return null;
        }
        float b = clamp(brightness, 0.1F, 2.0F);
        if (b == 1.0F) {
            return image;
        }
        BufferedImage out = new BufferedImage(image.getWidth(), image.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int p = image.getRGB(x, y);
                int a = (p >>> 24) & 0xFF;
                int r = Math.min(255, (int) (((p >> 16) & 0xFF) * b));
                int g = Math.min(255, (int) (((p >> 8) & 0xFF) * b));
                int bl = Math.min(255, (int) ((p & 0xFF) * b));
                out.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | bl);
            }
        }
        return out;
    }

    /** 背景与阴影在 Java2D 侧合成，避免在 3D 离屏里再搭一套 GUI 渲染。 */
    private static BufferedImage finish(BufferedImage image, int size, EntityRenderOptions options,
                                        float tx, float ty) {
        if (image == null) {
            return null;
        }
        if (options.transparent && !options.shadow) {
            return image;
        }
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            if (!options.transparent) {
                g.setColor(new Color(options.background, true));
                g.fillRect(0, 0, size, size);
            }
            if (options.shadow) {
                int[] box = bounds(image);
                int contentW = box == null ? (int) (size * 0.4F) : box[2] - box[0] + 1;
                int w = Math.max(6, (int) (contentW * 0.9F));
                int h = Math.max(3, (int) (w * 0.22F));
                int cx = box == null ? (int) tx : (box[0] + box[2]) / 2;
                // ty 是 y 向上坐标，换成图像坐标（y 向下）后脚底在 size - ty
                int cy = size - (int) ty - h / 2;
                g.setColor(new Color(0, 0, 0, 72));
                g.fillOval(cx - w / 2, cy - h / 2, w, h);
            }
            g.drawImage(image, 0, 0, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** 返回内容边界 {x0, y0, x1, y1}，无内容返回 null。 */
    private static int[] bounds(BufferedImage image) {
        int x0 = Integer.MAX_VALUE;
        int y0 = Integer.MAX_VALUE;
        int x1 = -1;
        int y1 = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) >>> 24) > 8) {
                    if (x < x0) {
                        x0 = x;
                    }
                    if (x > x1) {
                        x1 = x;
                    }
                    if (y < y0) {
                        y0 = y;
                    }
                    if (y > y1) {
                        y1 = y;
                    }
                }
            }
        }
        return x1 < 0 ? null : new int[]{x0, y0, x1, y1};
    }

    /**
     * 自动构图用的稳健边界：忽略过淡的像素，以及只占极少像素的行/列。
     * 部分模组渲染器会在画布边缘画很淡的光晕/特效面片，普通 bounds 会把它当成主体。
     */
    private static int[] robustBounds(BufferedImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        int[] cols = new int[w];
        int[] rows = new int[h];
        int maxCol = 0;
        int maxRow = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((image.getRGB(x, y) >>> 24) > 24) {
                    cols[x]++;
                    rows[y]++;
                }
            }
        }
        for (int v : cols) {
            maxCol = Math.max(maxCol, v);
        }
        for (int v : rows) {
            maxRow = Math.max(maxRow, v);
        }
        if (maxCol == 0 || maxRow == 0) {
            return bounds(image);
        }
        int colMin = Math.max(2, (int) (maxCol * 0.02F));
        int rowMin = Math.max(2, (int) (maxRow * 0.02F));
        int x0 = w;
        int y0 = h;
        int x1 = -1;
        int y1 = -1;
        for (int x = 0; x < w; x++) {
            if (cols[x] >= colMin) {
                x0 = Math.min(x0, x);
                x1 = Math.max(x1, x);
            }
        }
        for (int y = 0; y < h; y++) {
            if (rows[y] >= rowMin) {
                y0 = Math.min(y0, y);
                y1 = Math.max(y1, y);
            }
        }
        return x1 < 0 || y1 < 0 ? bounds(image) : new int[]{x0, y0, x1, y1};
    }

    /** 内容是否贴到画布边缘（自动构图后仍贴边说明模型被裁掉了）。 */
    private static boolean touchesEdge(BufferedImage image) {
        int[] box = bounds(image);
        return box != null && (box[0] <= 0 || box[1] <= 0
                || box[2] >= image.getWidth() - 1 || box[3] >= image.getHeight() - 1);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 渲染前的实体状态快照，渲染后还原，避免影响世界里正在展示的实体。 */
    private static final class Snapshot {
        private final double x;
        private final double y;
        private final double z;
        private final float yRot;
        private final float xRot;
        private final float yRotO;
        private final float xRotO;
        private final float yHeadRot;
        private final float yHeadRotO;
        private final float yBodyRot;
        private final float yBodyRotO;
        private final boolean noGravity;
        private final int tickCount;
        private final double dx;
        private final double dy;
        private final double dz;
        private final boolean living;

        private Snapshot(Entity entity) {
            this.x = entity.getX();
            this.y = entity.getY();
            this.z = entity.getZ();
            this.yRot = entity.yRot;
            this.xRot = entity.xRot;
            this.yRotO = entity.yRotO;
            this.xRotO = entity.xRotO;
            this.yHeadRot = entity.getYHeadRot();
            this.noGravity = entity.isNoGravity();
            this.tickCount = entity.tickCount;
            this.dx = entity.getDeltaMovement().x;
            this.dy = entity.getDeltaMovement().y;
            this.dz = entity.getDeltaMovement().z;
            this.living = entity instanceof LivingEntity;
            if (entity instanceof LivingEntity) {
                LivingEntity livingEntity = (LivingEntity) entity;
                this.yHeadRotO = livingEntity.yHeadRotO;
                this.yBodyRot = livingEntity.yBodyRot;
                this.yBodyRotO = livingEntity.yBodyRotO;
            } else {
                this.yHeadRotO = 0.0F;
                this.yBodyRot = 0.0F;
                this.yBodyRotO = 0.0F;
            }
        }

        private static Snapshot of(Entity entity) {
            return new Snapshot(entity);
        }

        private void restore(Entity entity) {
            entity.setPos(x, y, z);
            entity.yRot = yRot;
            entity.xRot = xRot;
            entity.yRotO = yRotO;
            entity.xRotO = xRotO;
            entity.setYHeadRot(yHeadRot);
            entity.setDeltaMovement(dx, dy, dz);
            entity.setNoGravity(noGravity);
            entity.tickCount = tickCount;
            if (living && entity instanceof LivingEntity) {
                LivingEntity livingEntity = (LivingEntity) entity;
                livingEntity.yHeadRotO = yHeadRotO;
                livingEntity.yBodyRot = yBodyRot;
                livingEntity.yBodyRotO = yBodyRotO;
            }
        }
    }

    /** 单实体预览专用绘制：额外支持俯仰，其余与批量导出保持一致。 */
    private static BufferedImage draw(Entity entity, int size, float yaw, float pitch,
                                      float tx, float ty, float scale) {
        Minecraft mc = Minecraft.getInstance();
        OffscreenTarget target = null;
        OrderedBufferSource buffers = null;
        Boolean wasPanoramic = null;
        boolean pushedModelView = false;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.enableDepthTest();
            RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            // 实体渲染按左下原点建模，这里用 y 向上的投影，读取像素时再做上下翻转。
            ItemIconRenderer.setProjection(size, false);
            // 部分自定义渲染器（如 GeckoLib）会改动全局 modelview 却不还原，用矩阵栈包起来。
            RenderSystem.matrixMode(GL11.GL_MODELVIEW);
            RenderSystem.pushMatrix();
            pushedModelView = true;

            // 独立缓冲区，避免共享 HUD 缓冲里的待提交顶点混进图标；
            // 先画不透明层、再逆序画半透明层，玻璃外壳才不会把内容物按深度剔除。
            wasPanoramic = ItemIconRenderer.setPanoramic(true);
            buffers = new OrderedBufferSource();
            PoseStack pose = new PoseStack();
            pose.pushPose();
            pose.translate(tx, ty, 0.0F);
            pose.scale(scale, scale, scale);
            // 末影龙的渲染器完全无视传入的 yaw，而是按自身的飞行轨迹数组决定朝向，
            // 裸建实体没有轨迹数据，这里自己绕 Y 轴转。
            if (entity instanceof EnderDragon) {
                pose.mulPose(Vector3f.YP.rotationDegrees(yaw));
            }
            if (pitch != 0.0F) {
                pose.mulPose(Vector3f.XP.rotationDegrees(pitch));
            }
            mc.getEntityRenderDispatcher().render(entity, 0.0, 0.0, 0.0, yaw, 0.0F, pose,
                    buffers, 0xF000F0);
            buffers.endBatch();
            // 部分模组渲染器（例如 GeckoLib 的护甲层）只写全局 level 缓冲，不理会传入的
            // MultiBufferSource；在离屏画布仍绑定时把全局缓冲冲进来，避免护甲层丢到主画面。
            try {
                mc.renderBuffers().bufferSource().endBatch();
            } catch (Throwable ignored) {
            }
            pose.popPose();

            RenderSystem.popMatrix();
            pushedModelView = false;

            return target.read();
        } catch (Throwable t) {
            lastError = t;
            ExporterLog.LOG.debug("实体离屏绘制失败: {}", t.toString());
            return null;
        } finally {
            if (buffers != null) {
                try {
                    buffers.discardBatch();
                } catch (Throwable ignored) {
                }
            }
            if (target != null) {
                target.close();
            }
            if (wasPanoramic != null) {
                ItemIconRenderer.setPanoramic(wasPanoramic);
            }
            RenderSystem.matrixMode(GL11.GL_MODELVIEW);
            if (pushedModelView) {
                RenderSystem.popMatrix();
            }
            Minecraft main = Minecraft.getInstance();
            main.getMainRenderTarget().bindWrite(true);
            ItemIconRenderer.restoreProjection(main);
            RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    private static BufferedImage draw(Entity entity, int size, float tx, float ty, float scale) {
        Minecraft mc = Minecraft.getInstance();
        OffscreenTarget target = null;
        OrderedBufferSource buffers = null;
        Boolean wasPanoramic = null;
        boolean pushedModelView = false;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.enableDepthTest();
            RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            // 实体渲染按左下原点建模，这里用 y 向上的投影，读取像素时再做上下翻转。
            ItemIconRenderer.setProjection(size, false);
            // 部分自定义渲染器（如 GeckoLib）会改动全局 modelview 却不还原，
            // 用固定管线的矩阵栈把本次绘制包起来，结束时恢复，避免污染同一目标的后续绘制。
            RenderSystem.matrixMode(GL11.GL_MODELVIEW);
            RenderSystem.pushMatrix();
            pushedModelView = true;

            // 独立缓冲区：共享的 GUI 缓冲区里还有待提交的 HUD 顶点，
            // 一起冲进来会在图标边角留下碎片。同时先画不透明层、再逆序画半透明层，
            // 玻璃外壳才不会把内容物按深度剔除。
            wasPanoramic = ItemIconRenderer.setPanoramic(true);
            buffers = new OrderedBufferSource();
            PoseStack pose = new PoseStack();
            pose.pushPose();
            pose.translate(tx, ty, 0.0F);
            // 投影已经是 y 向上，读取像素时又做了一次行翻转；原版 LivingEntityRenderer
            // 内部自带 scale(-1,-1,1)，与这里外层的 +scale 相抵后模型才正立；
            // GeckoLib 的 GeoEntityRenderer 继承 EntityRenderer、不做内部翻转，
            // 必须由外层翻一次 y，故改用 -scale，否则图标上下颠倒。
            pose.scale(scale, scale, scale);
            mc.getEntityRenderDispatcher().render(entity, 0.0, 0.0, 0.0, entity.yRot, 0.0F, pose,
                    buffers, 0xF000F0);
            buffers.endBatch();
            // 同上：把只写全局 level 缓冲的渲染层（GeckoLib 护甲等）冲进离屏画布。
            try {
                mc.renderBuffers().bufferSource().endBatch();
            } catch (Throwable ignored) {
            }
            pose.popPose();

            RenderSystem.popMatrix();
            pushedModelView = false;

            return target.read();
        } catch (Throwable t) {
            lastError = t;
            ExporterLog.LOG.debug("实体离屏绘制失败: {}", t.toString());
            return null;
        } finally {
            if (buffers != null) {
                try {
                    buffers.discardBatch();
                } catch (Throwable ignored) {
                }
            }
            if (target != null) {
                target.close();
            }
            if (wasPanoramic != null) {
                ItemIconRenderer.setPanoramic(wasPanoramic);
            }
            RenderSystem.matrixMode(GL11.GL_MODELVIEW);
            if (pushedModelView) {
                RenderSystem.popMatrix();
            }
            Minecraft main = Minecraft.getInstance();
            main.getMainRenderTarget().bindWrite(true);
            ItemIconRenderer.restoreProjection(main);
            RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }
}
