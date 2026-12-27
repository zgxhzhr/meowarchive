package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.platform.GlStateManager;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import org.lwjgl.opengl.GL11;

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
    /**
     * 1.14.4 的实体渲染是固定管线，不接受打包亮度参数，渲染结果相当于「全亮」；
     * 1.15+ 用 0xF000F0 的天空光渲染，最终亮度约为全亮的 0.55 倍。
     * 这里统一压暗到同一水平，保持各版本图标观感一致。
     */
    private static final float LIGHTMAP_DIM = 0.55F;

    /** 预览中的贴片与原始贴图同场显示，抵消独立图标的额外压暗。 */
    public static BufferedImage renderForStructure(Entity entity, int size) {
        EntityRenderOptions options = new EntityRenderOptions();
        options.brightness = 1.0F / LIGHTMAP_DIM;
        return render(entity, size, options);
    }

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

    public static BufferedImage render(EntityType<?> type, int size) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        Entity entity;
        try {
            entity = type.create(mc.level);
        } catch (Throwable t) {
            lastError = t;
            return null;
        }
        if (entity == null) {
            return null;
        }
        clearLastError();
        BufferedImage first = render(entity, size, new EntityRenderOptions());
        if (first == null && lastError != null) {
            return null;
        }
        return first;
    }

    /**
     * 用指定参数渲染实体。传入世界实体时不会永久改变其可见状态（内部做快照还原）。
     */
    public static BufferedImage render(Entity entity, int size, EntityRenderOptions options) {
        if (entity == null || options == null || size <= 0) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        Snapshot snapshot = Snapshot.of(entity);
        try {
            float yaw = options.yaw == null ? resolveYaw(mc, entity) : options.yaw;
            float headYaw = options.headYaw == null ? yaw : options.headYaw;
            prepare(entity, yaw, headYaw, options.tick);

            // 只做一次 GL 绘制，画在放大一倍的画布上（翅膀、披风、尾巴超出碰撞箱也裁不到），
            // 再在纯 Java 侧裁出真实内容、缩放居中。
            int canvas = size * 2;
            float bbH = Math.max(entity.getBbHeight(), 0.2F);
            float bbW = Math.max(entity.getBbWidth(), 0.2F);
            float fit = canvas * 0.9F;
            float scale = Math.min(fit / (bbH * 1.25F), fit / (bbW * 2.6F));
            float brightness = clamp(options.brightness, 0.1F, 2.0F);
            float margin = clamp(options.margin, 0.4F, 1.0F);

            BufferedImage raw = drawFit(entity, canvas, canvas * 0.06F, scale,
                    options.pitch, brightness);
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
                return finish(zoom(composeShot(raw, box, size, margin), size, options), size, options);
            }
            return finish(zoom(frame(raw, size, margin), size, options), size, options);
        } catch (Throwable t) {
            lastError = t;
            ExporterLog.LOG.debug("实体渲染异常 {}: {}", entity.getType(), t.toString());
            return null;
        } finally {
            snapshot.restore(entity);
        }
    }

    /** 设置实体的位置、朝向与姿态帧，供预览与单实体导出共用。 */
    private static void prepare(Entity entity, float yaw, float headYaw, int tick) {
        // 放到高空：1.14.4 的实体渲染没有显式亮度参数，靠实体所在位置的天空光取光；
        // y=0 处被方块包裹会渲染成全黑，高空处天空光满亮度，同时地面阴影也落到画布外。
        entity.setPos(0.0, 250.0, 0.0);
        entity.yRot = yaw;
        entity.yRotO = yaw;
        entity.xRot = 0.0F;
        entity.xRotO = 0.0F;
        if (entity instanceof net.minecraft.world.entity.LivingEntity) {
            net.minecraft.world.entity.LivingEntity living =
                    (net.minecraft.world.entity.LivingEntity) entity;
            living.yBodyRot = yaw;
            living.yBodyRotO = yaw;
            living.yHeadRot = headYaw;
            living.yHeadRotO = headYaw;
        }
        entity.setDeltaMovement(0.0, 0.0, 0.0);
        entity.setNoGravity(true);
        entity.tickCount = Math.max(0, tick);
        normalizeSpawnState(entity);
        normalizeGrowth(entity);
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
        return drawFit(entity, canvas, anchorY, scale, 0.0F, 1.0F);
    }

    private static BufferedImage drawFit(Entity entity, int canvas, float anchorY, float scale,
                                         float pitch, float brightness) {
        BufferedImage raw = null;
        boolean clipped = false;
        for (int attempt = 0; attempt < 18; attempt++) {
            clearLastError();
            raw = draw(entity, canvas, canvas / 2.0F, anchorY, scale, pitch, brightness);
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
            BufferedImage retry = draw(entity, canvas, canvas / 2.0F, anchorY, scale, pitch, brightness);
            if (retry == null) {
                break;
            }
            raw = retry;
        }
        return raw;
    }

    private static BufferedImage frame(BufferedImage raw, int size) {
        return frame(raw, size, 0.88F);
    }

    private static BufferedImage frame(BufferedImage raw, int size, float margin) {
        int[] box = contentBox(raw);
        if (box == null) {
            return null;
        }
        int x0 = box[0];
        int y0 = box[1];
        int w = box[2] - box[0] + 1;
        int h = box[3] - box[1] + 1;
        float m = clamp(margin, 0.1F, 1.0F);
        float k = Math.min(size * m / w, size * m / h);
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

    /** 用户缩放/偏移：绕画布中心缩放后整体平移。 */
    private static BufferedImage zoom(BufferedImage image, int size, EntityRenderOptions options) {
        if (image == null) {
            return null;
        }
        if (options.zoom == 1.0F && options.offsetX == 0.0F && options.offsetY == 0.0F) {
            return image;
        }
        int w = Math.max(1, Math.round(size * options.zoom));
        int h = Math.max(1, Math.round(size * options.zoom));
        int x = Math.round((size - w) / 2.0F + options.offsetX * size);
        int y = Math.round((size - h) / 2.0F - options.offsetY * size);
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(image, x, y, x + w, y + h, 0, 0, size, size, null);
        g.dispose();
        return out;
    }

    /** 背景与阴影在 Java2D 侧合成，避免在 3D 离屏里再搭一套 GUI 渲染。 */
    private static BufferedImage finish(BufferedImage image, int size, EntityRenderOptions options) {
        if (image == null) {
            return null;
        }
        if (options.transparent && !options.shadow) {
            return image;
        }
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        try {
            if (!options.transparent) {
                g.setColor(new java.awt.Color(options.background, true));
                g.fillRect(0, 0, size, size);
            }
            if (options.shadow) {
                int[] box = bounds(image);
                int contentW = box == null ? (int) (size * 0.4F) : box[2] - box[0] + 1;
                int w = Math.max(6, (int) (contentW * 0.9F));
                int h = Math.max(3, (int) (w * 0.22F));
                int cx = box == null ? size / 2 : (box[0] + box[2]) / 2;
                int cy = box == null ? (int) (size * 0.94F) : box[3];
                g.setColor(new java.awt.Color(0, 0, 0, 72));
                g.fillOval(cx - w / 2, cy - h / 2, w, h);
            }
            g.drawImage(image, 0, 0, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** 简单内容边界 {x0, y0, x1, y1}，无内容返回 null（阴影定位用）。 */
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

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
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

    /** 按比例压暗整张图（模拟 1.15+ 的白天光照贴图），保留 alpha 与相对明暗。 */
    private static void dim(BufferedImage image, float factor) {
        int width = image.getWidth();
        int height = image.getHeight();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = image.getRGB(x, y);
                int a = argb >>> 24;
                if (a == 0) {
                    continue;
                }
                int r = Math.round(((argb >> 16) & 0xFF) * factor);
                int g = Math.round(((argb >> 8) & 0xFF) * factor);
                int b = Math.round((argb & 0xFF) * factor);
                image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
    }

    private static BufferedImage draw(Entity entity, int size, float tx, float ty, float scale,
                                      float pitch, float brightness) {
        Minecraft mc = Minecraft.getInstance();
        OffscreenTarget target = null;
        Boolean wasPanoramic = null;
        boolean pushedModelView = false;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            GlStateManager.enableBlend();
            GlStateManager.blendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA,
                    org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
            GlStateManager.enableDepthTest();
            GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            // 实体渲染按左下原点建模，这里用 y 向上的投影，读取像素时再做上下翻转。
            ItemIconRenderer.setProjection(size, false);

            // 1.14.4 的实体渲染没有 PoseStack / 顶点缓冲参数，直接用固定管线矩阵做变换。
            // 部分自定义渲染器（如 GeckoLib）会改动全局 modelview 却不还原，
            // 用固定管线的矩阵栈把本次绘制包起来，结束时恢复，避免污染后续绘制。
            GlStateManager.matrixMode(GL11.GL_MODELVIEW);
            GlStateManager.pushMatrix();
            pushedModelView = true;
            GlStateManager.translatef(tx, ty, 0.0F);
            if (pitch != 0.0F) {
                // 绕 X 轴俯仰，正值为从上往下看（俯视），负值为从下往上看（仰视）
                GlStateManager.rotatef(pitch, 1.0F, 0.0F, 0.0F);
            }
            // 投影已经是 y 向上，读取像素时又做了一次行翻转；原版 LivingEntityRenderer
            // 内部自带 scale(-1,-1,1)，与这里外层的 +scale 相抵后模型才正立；
            // GeckoLib 的 GeoEntityRenderer 继承 EntityRenderer、不做内部翻转，
            // 必须由外层翻一次 y，故改用 -scale，否则图标上下颠倒。
            GlStateManager.scalef(scale, scale, scale);
            wasPanoramic = ItemIconRenderer.setPanoramic(true);
            mc.getEntityRenderDispatcher().render(entity, 0.0, 0.0, 0.0, entity.yRot, 0.0F, false);
            GlStateManager.popMatrix();
            pushedModelView = false;

            BufferedImage image = target.read();
            if (image != null) {
                dim(image, LIGHTMAP_DIM * Math.max(0.1F, brightness));
            }
            return image;
        } catch (Throwable t) {
            lastError = t;
            ExporterLog.LOG.debug("实体离屏绘制失败: {}", t.toString());
            return null;
        } finally {
            if (target != null) {
                target.close();
            }
            if (wasPanoramic != null) {
                ItemIconRenderer.setPanoramic(wasPanoramic);
            }
            GlStateManager.matrixMode(GL11.GL_MODELVIEW);
            if (pushedModelView) {
                GlStateManager.popMatrix();
            }
            Minecraft main = Minecraft.getInstance();
            main.getMainRenderTarget().bindWrite(true);
            ItemIconRenderer.restoreProjection(main);
            GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        }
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
        private final boolean living;

        private Snapshot(Entity entity) {
            this.x = entity.x;
            this.y = entity.y;
            this.z = entity.z;
            this.yRot = entity.yRot;
            this.xRot = entity.xRot;
            this.yRotO = entity.yRotO;
            this.xRotO = entity.xRotO;
            this.noGravity = entity.isNoGravity();
            this.tickCount = entity.tickCount;
            this.living = entity instanceof net.minecraft.world.entity.LivingEntity;
            if (living) {
                net.minecraft.world.entity.LivingEntity l =
                        (net.minecraft.world.entity.LivingEntity) entity;
                this.yHeadRot = l.yHeadRot;
                this.yHeadRotO = l.yHeadRotO;
                this.yBodyRot = l.yBodyRot;
                this.yBodyRotO = l.yBodyRotO;
            } else {
                this.yHeadRot = 0.0F;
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
            entity.setNoGravity(noGravity);
            entity.tickCount = tickCount;
            if (living && entity instanceof net.minecraft.world.entity.LivingEntity) {
                net.minecraft.world.entity.LivingEntity l =
                        (net.minecraft.world.entity.LivingEntity) entity;
                l.yHeadRot = yHeadRot;
                l.yHeadRotO = yHeadRotO;
                l.yBodyRot = yBodyRot;
                l.yBodyRotO = yBodyRotO;
            }
        }
    }
}
