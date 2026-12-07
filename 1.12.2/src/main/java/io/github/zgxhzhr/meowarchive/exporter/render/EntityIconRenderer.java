package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderLivingBase;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import org.lwjgl.opengl.GL11;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * 实体图标：客户端离屏渲染，默认 128×128。
 * 先按碰撞箱估一个比例渲染，再按实际像素范围重新缩放并居中，避免大体型实体被裁切。
 */
public final class EntityIconRenderer {
    private EntityIconRenderer() {
    }

    /** 复位共享的 Tessellator/BufferBuilder，供离屏绘制与虚空拍照前后调用。 */
    public static void resetTessellator() {
        RenderUtil.resetTessellator();
    }

    public static BufferedImage render(Class<? extends Entity> entityClass, int size) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || entityClass == null) {
            return null;
        }
        Entity entity = create(entityClass, mc);
        if (entity == null) {
            return null;
        }
        // 清掉上一次渲染可能留在共享 Tessellator 里的几何，避免串进本张图标
        resetTessellator();
        try {
            entity.setPosition(0.0D, 0.0D, 0.0D);
            float yaw = resolveYaw(entity);
            applyYaw(entity, yaw);
            entity.motionX = 0.0D;
            entity.motionY = 0.0D;
            entity.motionZ = 0.0D;
            entity.ticksExisted = 20;
            normalizeSpawnState(entity);

            float bbH = Math.max(entity.height, 0.2F);
            float bbW = Math.max(entity.width, 0.2F);
            float fit = size * 0.86F;
            float scale = Math.min(fit / bbH, fit / (bbW * 2.2F));
            float maxScale = size * 1.2F;
            scale = Math.min(scale, maxScale);

            float tx = size / 2.0F;
            float ty = size * 0.94F;
            if (isGeckoLib(entity)) {
                // GeckoLib 渲染器有状态：每绘制一次都会推进动画/姿态，第二次绘制得到的几何
                // 会与探针不一致（表现为最终图里模型被压扁或只剩一条）。因此只保留探针这一次
                // 真实绘制，再用 Java2D 裁剪等比合成到目标画布，不再做第二次 GL 绘制。
                int probeSize = Math.max(size * 2, 256);
                float probeScale = probeSize * 0.7F / Math.max(Math.max(bbH, bbW), 0.2F);
                BufferedImage probeShot = null;
                int[] probeBox = null;
                // 持续缩小 probe 比例，直到模型完整落进画布。probe 为空不等于没有模型：
                // 碰撞箱远小于实际模型的实体在初始比例下可能整块落在画布外。
                for (int attempt = 0; attempt < 18; attempt++) {
                    BufferedImage probe = draw(entity, probeSize, yaw,
                            probeSize / 2.0F, probeSize / 2.0F, probeScale);
                    int[] candidate = probe == null ? null : bounds(probe);
                    if (candidate == null) {
                        probeScale *= 0.5F;
                        continue;
                    }
                    probeShot = probe;
                    probeBox = candidate;
                    boolean clipped = candidate[0] <= 0 || candidate[1] <= 0
                            || candidate[2] >= probeSize - 1 || candidate[3] >= probeSize - 1;
                    if (!clipped) {
                        break;
                    }
                    probeScale *= 0.5F;
                }
                if (probeBox == null) {
                    return null;
                }
                return composeShot(probeShot, probeBox, size, maxScale / probeScale);
            }
            BufferedImage image = draw(entity, size, yaw, tx, ty, scale);
            // 碰撞箱远小于实际模型的实体（泰坦类）在初始比例下可能整块落在画布外，
            // draw 返回空不代表没有模型，继续缩小重试。
            for (int guard = 0; guard < 18 && image == null; guard++) {
                scale *= 0.5F;
                image = draw(entity, size, yaw, tx, ty, scale);
            }
            if (image == null) {
                return null;
            }
            // 迭代校正：内容触边说明已溢出，先缩小；不再触边后按实际像素范围缩放并居中
            float target = size * 0.88F;
            for (int i = 0; i < 6; i++) {
                int[] box = bounds(image);
                if (box == null) {
                    return null;
                }
                boolean clipped = box[0] <= 0 || box[1] <= 0 || box[2] >= size - 1;
                float contentW = box[2] - box[0] + 1;
                float contentH = box[3] - box[1] + 1;
                float newScale;
                if (clipped) {
                    newScale = scale * 0.6F;
                } else {
                    float k = Math.min(target / contentW, target / contentH);
                    newScale = Math.min(scale * k, maxScale);
                    if (Math.abs(newScale / scale - 1.0F) < 0.03F) {
                        break;
                    }
                }
                float k = newScale / scale;
                float centerX = (box[0] + box[2]) / 2.0F;
                tx = size / 2.0F - k * (centerX - tx);
                ty = ty + k * (ty - box[3]);
                scale = newScale;
                BufferedImage next = draw(entity, size, yaw, tx, ty, scale);
                if (next == null) {
                    break;
                }
                image = next;
            }
            // 收尾对齐：把内容底边落到基线、水平居中，避免最后一像素贴边
            int[] finalBox = bounds(image);
            if (finalBox != null) {
                float centerX = (finalBox[0] + finalBox[2]) / 2.0F;
                float alignTx = size / 2.0F - (centerX - tx);
                float alignTy = ty + (ty - finalBox[3]);
                if (Math.abs(alignTx - tx) > 0.5F || Math.abs(alignTy - ty) > 0.5F) {
                    BufferedImage aligned = draw(entity, size, yaw, alignTx, alignTy, scale);
                    if (aligned != null) {
                        image = aligned;
                    }
                }
            }
            return image;
        } catch (Throwable t) {
            resetTessellator();
            ExporterLog.LOG.debug("实体渲染异常 {}: {}", entityClass.getName(), t.toString());
            return null;
        }
    }

    private static Entity create(Class<? extends Entity> entityClass, Minecraft mc) {
        try {
            Constructor<? extends Entity> ctor = entityClass.getConstructor(net.minecraft.world.World.class);
            return ctor.newInstance(mc.world);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("实体创建失败 {}: {}", entityClass.getName(), t.toString());
            return null;
        }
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
     * 模型朝向：原版活体渲染器（RenderLivingBase）模型正面朝 +Z，30° 得到三分之四正面；
     * 其它自定义渲染器按 -Z 建模，同一变换下 30° 会转到侧面，取 15°。
     */
    private static float resolveYaw(Entity entity) {
        try {
            Object renderer = Minecraft.getMinecraft().getRenderManager().getEntityRenderObject(entity);
            if (renderer instanceof RenderLivingBase) {
                return 30.0F;
            }
        } catch (Throwable ignored) {
        }
        return 15.0F;
    }

    /**
     * 该实体的渲染器是否来自 GeckoLib（3.x/4.x）。
     * 这类渲染器每绘制一次都会推进动画状态，探针与最终两次绘制的几何可能不一致，
     * 因此只做一次真实绘制，其余交给 Java 合成。用反射判断，避免编译期硬依赖。
     */
    private static boolean isGeckoLib(Entity entity) {
        try {
            Object renderer = Minecraft.getMinecraft().getRenderManager().getEntityRenderObject(entity);
            if (renderer == null) {
                return false;
            }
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

    private static void applyYaw(Entity entity, float yaw) {
        entity.rotationYaw = yaw;
        entity.rotationPitch = 0.0F;
        entity.prevRotationYaw = yaw;
        entity.prevRotationPitch = 0.0F;
        entity.setRotationYawHead(yaw);
        if (entity instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) entity;
            living.renderYawOffset = yaw;
            living.prevRenderYawOffset = yaw;
            living.prevRotationYawHead = yaw;
        }
    }

    private static BufferedImage draw(Entity entity, int size, float yaw, float tx, float ty, float scale) {
        Minecraft mc = Minecraft.getMinecraft();
        OffscreenTarget target = null;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            GlStateManager.enableRescaleNormal();
            GlStateManager.enableDepth();
            GlStateManager.depthFunc(GL11.GL_LEQUAL);
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ZERO);

            GlStateManager.pushMatrix();
            GlStateManager.translate(tx, ty, 0.0F);
            // 原版 RenderLivingBase 内部自带 scale(-1,-1,1)，与外层 -Y 翻转相抵后才是正立；
            // GeckoLib 的 GeoEntityRenderer 不做内部翻转，若仍套用外层 -Y 会整体上下颠倒，
            // 因此对这类渲染器改用正向 Y 缩放。
            GlStateManager.scale(scale, -scale, scale);
            RenderHelper.enableStandardItemLighting();
            mc.getRenderManager().renderEntity(entity, 0.0D, 0.0D, 0.0D, yaw, 0.0F, false);
            RenderHelper.disableStandardItemLighting();
            GlStateManager.popMatrix();

            GlStateManager.disableRescaleNormal();
            GlStateManager.disableDepth();
            return target.read();
        } catch (Throwable t) {
            ExporterLog.LOG.debug("实体离屏绘制失败: {}", t.toString());
            return null;
        } finally {
            if (target != null) {
                target.close();
            }
            resetTessellator();
            RenderUtil.restoreGuiState();
        }
    }

    /**
     * 把探针渲染出的一整张图按内容边界裁剪后，等比缩放合成到目标画布，
     * 底边对齐 0.94*size，水平居中；用于 GeckoLib 等二次绘制会漂移的实体。
     */
    private static BufferedImage composeShot(BufferedImage shot, int[] box, int size, float maxRatio) {
        int contentW = box[2] - box[0] + 1;
        int contentH = box[3] - box[1] + 1;
        float area = size * 0.88F;
        float ratio = Math.min(Math.min(area / contentW, area / contentH), maxRatio);
        int drawW = Math.max(1, Math.round(contentW * ratio));
        int drawH = Math.max(1, Math.round(contentH * ratio));
        int drawX = Math.round((size - drawW) / 2.0F);
        int drawY = Math.round(size * 0.94F - drawH);
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = out.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(shot, drawX, drawY, drawX + drawW, drawY + drawH,
                box[0], box[1], box[0] + contentW, box[1] + contentH, null);
        graphics.dispose();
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
     * 用指定参数渲染实体，供单实体预览与多尺寸导出使用。
     * 传入世界实体时不会永久改变其可见状态（内部做快照还原），批量导出行为不变。
     */
    public static BufferedImage render(Entity entity, int size, EntityRenderOptions options) {
        if (entity == null || options == null || size <= 0) {
            return null;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null) {
            return null;
        }
        Snapshot snapshot = new Snapshot(entity);
        try {
            float yaw = options.yaw == null ? resolveYaw(entity) : options.yaw;
            float headYaw = options.headYaw == null ? yaw : options.headYaw;
            prepare(entity, yaw, headYaw, options.tick);

            int canvas = size * 2;
            float bbH = Math.max(entity.height, 0.2F);
            float bbW = Math.max(entity.width, 0.2F);
            float fit = canvas * 0.9F;
            float scale = Math.min(fit / (bbH * 1.25F), fit / (bbW * 2.6F));
            float brightness = clamp(options.brightness, 0.1F, 2.0F);
            float margin = clamp(options.margin, 0.4F, 1.0F);

            if (!options.autoFit) {
                scale = size * 0.7F / Math.max(Math.max(bbH, bbW), 0.2F);
            }
            BufferedImage raw = options.autoFit
                    ? drawFit(entity, canvas, canvas * 0.06F, scale, options.pitch, brightness)
                    : draw(entity, canvas, canvas / 2.0F, canvas * 0.5F, scale, options.pitch, brightness);
            if (raw == null) {
                return null;
            }
            BufferedImage framed;
            if (isGeckoLib(entity)) {
                // GeckoLib 的渲染器有状态：再画一次会推进动画/姿态，几何与探针那次不一致，
                // 表现为最终图里模型被压扁或只剩一条。只保留探针那次的像素，交给 Java2D 合成。
                int[] box = contentBox(raw);
                if (box == null) {
                    return null;
                }
                framed = composeShotFramed(raw, box, size, margin);
            } else {
                framed = frame(raw, size, margin);
            }
            if (framed == null) {
                return null;
            }
            return finish(zoom(framed, size, options), size, options);
        } catch (Throwable t) {
            resetTessellator();
            ExporterLog.LOG.debug("单实体渲染异常 {}: {}", entity.getClass().getName(), t.toString());
            return null;
        } finally {
            snapshot.restore(entity);
        }
    }

    /** 设置实体的位置、朝向与姿态帧，供预览与单实体导出共用。 */
    private static void prepare(Entity entity, float yaw, float headYaw, int tick) {
        entity.setPosition(0.0D, 0.0D, 0.0D);
        entity.rotationYaw = yaw;
        entity.prevRotationYaw = yaw;
        entity.rotationPitch = 0.0F;
        entity.prevRotationPitch = 0.0F;
        entity.setRotationYawHead(headYaw);
        if (entity instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) entity;
            living.renderYawOffset = yaw;
            living.prevRenderYawOffset = yaw;
            living.prevRotationYawHead = headYaw;
        }
        entity.motionX = 0.0D;
        entity.motionY = 0.0D;
        entity.motionZ = 0.0D;
        entity.ticksExisted = Math.max(0, tick);
        normalizeSpawnState(entity);
    }

    /** 反复缩小比例重绘，直到模型完整落进画布。 */
    private static BufferedImage drawFit(Entity entity, int canvas, float anchorY, float scale,
                                         float pitch, float brightness) {
        BufferedImage raw = null;
        boolean clipped = false;
        for (int attempt = 0; attempt < 18; attempt++) {
            raw = draw(entity, canvas, canvas / 2.0F, anchorY, scale, pitch, brightness);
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

    /** 裁出实际内容并缩放到目标尺寸：水平居中、底边对齐。 */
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

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 按倍率调整整张图像素亮度，保留 alpha。 */
    private static void dim(BufferedImage image, float factor) {
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                int a = argb >>> 24;
                if (a == 0) {
                    continue;
                }
                int r = Math.min(255, Math.round(((argb >> 16) & 0xFF) * factor));
                int g = Math.min(255, Math.round(((argb >> 8) & 0xFF) * factor));
                int b = Math.min(255, Math.round((argb & 0xFF) * factor));
                image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
    }

    /** 把探针那次真实绘制的整张图按内容边界裁剪后等比缩放合成到目标画布。 */
    private static BufferedImage composeShotFramed(BufferedImage shot, int[] box, int size, float margin) {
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
     * 排除画面里与主体无关的孤立碎片。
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

    /** 显式参数绘制一次：离屏帧缓冲 → 固定管线变换 → 渲染管理器绘制。 */
    private static BufferedImage draw(Entity entity, int size, float tx, float ty, float scale,
                                      float pitch, float brightness) {
        Minecraft mc = Minecraft.getMinecraft();
        OffscreenTarget target = null;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            GlStateManager.enableRescaleNormal();
            GlStateManager.enableDepth();
            GlStateManager.depthFunc(GL11.GL_LEQUAL);
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ZERO);

            GlStateManager.pushMatrix();
            GlStateManager.translate(tx, ty, 0.0F);
            if (pitch != 0.0F) {
                GlStateManager.rotate(pitch, 1.0F, 0.0F, 0.0F);
            }
            GlStateManager.scale(scale, -scale, scale);
            RenderHelper.enableStandardItemLighting();
            mc.getRenderManager().renderEntity(entity, 0.0D, 0.0D, 0.0D, entity.rotationYaw, 0.0F, false);
            RenderHelper.disableStandardItemLighting();
            GlStateManager.popMatrix();

            GlStateManager.disableRescaleNormal();
            GlStateManager.disableDepth();
            BufferedImage image = target.read();
            if (image != null && Math.abs(brightness - 1.0F) > 0.001F) {
                dim(image, brightness);
            }
            return image;
        } catch (Throwable t) {
            ExporterLog.LOG.debug("实体离屏绘制失败: {}", t.toString());
            return null;
        } finally {
            if (target != null) {
                target.close();
            }
            resetTessellator();
            RenderUtil.restoreGuiState();
        }
    }

    /** 渲染前的实体状态快照，渲染后还原，避免影响世界里正在展示的实体。 */
    private static final class Snapshot {
        private final double x;
        private final double y;
        private final double z;
        private final double mx;
        private final double my;
        private final double mz;
        private final float yaw;
        private final float pitch;
        private final float prevYaw;
        private final float prevPitch;
        private final float headYaw;
        private final float prevHeadYaw;
        private final float renderYawOffset;
        private final float prevRenderYawOffset;
        private final int ticksExisted;
        private final boolean living;

        private Snapshot(Entity entity) {
            this.x = entity.posX;
            this.y = entity.posY;
            this.z = entity.posZ;
            this.mx = entity.motionX;
            this.my = entity.motionY;
            this.mz = entity.motionZ;
            this.yaw = entity.rotationYaw;
            this.pitch = entity.rotationPitch;
            this.prevYaw = entity.prevRotationYaw;
            this.prevPitch = entity.prevRotationPitch;
            this.ticksExisted = entity.ticksExisted;
            this.living = entity instanceof EntityLivingBase;
            if (living) {
                EntityLivingBase l = (EntityLivingBase) entity;
                this.headYaw = l.rotationYawHead;
                this.prevHeadYaw = l.prevRotationYawHead;
                this.renderYawOffset = l.renderYawOffset;
                this.prevRenderYawOffset = l.prevRenderYawOffset;
            } else {
                this.headYaw = 0.0F;
                this.prevHeadYaw = 0.0F;
                this.renderYawOffset = 0.0F;
                this.prevRenderYawOffset = 0.0F;
            }
        }

        private void restore(Entity entity) {
            entity.setPosition(x, y, z);
            entity.motionX = mx;
            entity.motionY = my;
            entity.motionZ = mz;
            entity.rotationYaw = yaw;
            entity.rotationPitch = pitch;
            entity.prevRotationYaw = prevYaw;
            entity.prevRotationPitch = prevPitch;
            entity.ticksExisted = ticksExisted;
            if (living && entity instanceof EntityLivingBase) {
                EntityLivingBase l = (EntityLivingBase) entity;
                l.rotationYawHead = headYaw;
                l.prevRotationYawHead = prevHeadYaw;
                l.renderYawOffset = renderYawOffset;
                l.prevRenderYawOffset = prevRenderYawOffset;
            }
        }
    }
}
