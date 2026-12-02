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

    public static BufferedImage render(Class<? extends Entity> entityClass, int size) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.world == null || entityClass == null) {
            return null;
        }
        Entity entity = create(entityClass, mc);
        if (entity == null) {
            return null;
        }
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
            if (appliesOwnYFlip(entity)) {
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
            ExporterLog.LOG.debug("实体渲染异常 {}: {}", entityClass.getName(), t.toString());
            return null;
        }
    }

    /**
     * 带参数的单实体渲染，供实体预览界面与单实体导出使用。
     * 构图（自动缩放/居中）仍在离屏 GL 里完成，缩放、偏移、阴影、背景与亮度用 Java2D 收尾，
     * 这样调整参数不需要反复推进有状态渲染器（GeckoLib 等）。
     */
    public static BufferedImage render(Entity entity, int size, EntityRenderOptions options) {
        if (entity == null || size <= 0) {
            return null;
        }
        EntityRenderOptions o = options == null ? new EntityRenderOptions() : options;
        try {
            entity.setPosition(0.0D, 0.0D, 0.0D);
            float yaw = o.yaw != null ? o.yaw : resolveYaw(entity);
            float headYaw = o.headYaw != null ? o.headYaw : yaw;
            applyPose(entity, yaw, headYaw, o.pitch);
            entity.motionX = 0.0D;
            entity.motionY = 0.0D;
            entity.motionZ = 0.0D;
            entity.ticksExisted = Math.max(0, o.tick);
            normalizeSpawnState(entity);

            float margin = Math.max(0.4F, Math.min(1.0F, o.margin));
            float target = size * margin;
            float bbH = Math.max(entity.height, 0.2F);
            float bbW = Math.max(entity.width, 0.2F);
            float scale = Math.min(size * 0.86F / bbH, size * 0.86F / (bbW * 2.2F));
            float maxScale = size * 1.2F;

            float tx = size / 2.0F;
            float ty = size * 0.94F;
            BufferedImage image;
            if (o.autoFit) {
                image = draw(entity, size, yaw, o.pitch, tx, ty, scale);
                for (int guard = 0; guard < 18 && image == null; guard++) {
                    scale *= 0.5F;
                    image = draw(entity, size, yaw, o.pitch, tx, ty, scale);
                }
                if (image == null) {
                    return null;
                }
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
                    BufferedImage next = draw(entity, size, yaw, o.pitch, tx, ty, scale);
                    if (next == null) {
                        break;
                    }
                    image = next;
                }
                int[] finalBox = bounds(image);
                if (finalBox != null) {
                    float centerX = (finalBox[0] + finalBox[2]) / 2.0F;
                    float alignTx = size / 2.0F - (centerX - tx);
                    float alignTy = ty + (ty - finalBox[3]);
                    if (Math.abs(alignTx - tx) > 0.5F || Math.abs(alignTy - ty) > 0.5F) {
                        BufferedImage aligned = draw(entity, size, yaw, o.pitch, alignTx, alignTy, scale);
                        if (aligned != null) {
                            image = aligned;
                        }
                    }
                }
            } else {
                image = draw(entity, size, yaw, o.pitch, tx, ty, scale);
                for (int guard = 0; guard < 18 && image == null; guard++) {
                    scale *= 0.5F;
                    image = draw(entity, size, yaw, o.pitch, tx, ty, scale);
                }
                if (image == null) {
                    return null;
                }
            }
            image = transform(image, o.zoom, o.offsetX, o.offsetY);
            return finish(image, o);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("实体参数化渲染异常: {}", t.toString());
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
            Object renderer = Minecraft.getInstance().getRenderManager().getEntityRenderObject(entity);
            if (renderer instanceof RenderLivingBase) {
                return 30.0F;
            }
        } catch (Throwable ignored) {
        }
        return 15.0F;
    }

    /**
     * 该实体的渲染器是否继承了 GeckoLib（3.x 或 4.x）的实体渲染器。
     * GeckoLib 的 GeoEntityRenderer 继承原版渲染基类但不做内部 -1 翻转，
     * 因此外层不能再套与原生一致的 -Y 翻转，否则会上下颠倒；同时其渲染器有状态，
     * 只做一次真实绘制、其余用 Java 合成。
     * 用反射判断，避免对 GeckoLib 产生编译期硬依赖（老版本没有 GeckoLib 也无害）。
     */
    private static boolean appliesOwnYFlip(Entity entity) {
        try {
            Object renderer = Minecraft.getInstance().getRenderManager().getEntityRenderObject(entity);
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

    private static void applyPose(Entity entity, float yaw, float headYaw, float pitch) {
        entity.rotationYaw = yaw;
        entity.rotationPitch = pitch;
        entity.prevRotationYaw = yaw;
        entity.prevRotationPitch = pitch;
        entity.setRotationYawHead(headYaw);
        if (entity instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) entity;
            living.renderYawOffset = yaw;
            living.prevRenderYawOffset = yaw;
            living.prevRotationYawHead = headYaw;
        }
    }

    /** 预览/单实体导出用：按比例缩放与偏移，围绕画布中心。 */
    private static BufferedImage transform(BufferedImage source, float zoom, float offsetX, float offsetY) {
        float z = Math.max(0.2F, Math.min(4.0F, zoom));
        if (z == 1.0F && offsetX == 0.0F && offsetY == 0.0F) {
            return source;
        }
        int w = source.getWidth();
        int h = source.getHeight();
        int drawW = Math.max(1, Math.round(w * z));
        int drawH = Math.max(1, Math.round(h * z));
        int drawX = Math.round((w - drawW) / 2.0F + offsetX * w);
        // y 轴向下，正值向上即更小的 y
        int drawY = Math.round((h - drawH) / 2.0F - offsetY * h);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(source, drawX, drawY, drawW, drawH, null);
        g.dispose();
        return out;
    }

    /** 背景、阴影与亮度收尾；透明背景 + 1.0 亮度时直接返回原图。 */
    private static BufferedImage finish(BufferedImage source, EntityRenderOptions o) {
        int w = source.getWidth();
        int h = source.getHeight();
        BufferedImage out = source;
        if (!o.transparent || o.shadow) {
            out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = out.createGraphics();
            if (!o.transparent) {
                g.setColor(new java.awt.Color(o.background, true));
                g.fillRect(0, 0, w, h);
            }
            if (o.shadow) {
                g.setColor(new java.awt.Color(0, 0, 0, 60));
                g.fillOval(Math.round(w * 0.28F), Math.round(h * 0.88F),
                        Math.round(w * 0.44F), Math.round(h * 0.08F));
            }
            g.drawImage(source, 0, 0, null);
            g.dispose();
        }
        float brightness = Math.max(0.2F, Math.min(1.6F, o.brightness));
        if (Math.abs(brightness - 1.0F) > 0.001F) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int p = out.getRGB(x, y);
                    int a = (p >>> 24) & 0xFF;
                    if (a == 0) {
                        continue;
                    }
                    int r = Math.min(255, Math.round(((p >> 16) & 0xFF) * brightness));
                    int gg = Math.min(255, Math.round(((p >> 8) & 0xFF) * brightness));
                    int b = Math.min(255, Math.round((p & 0xFF) * brightness));
                    out.setRGB(x, y, (a << 24) | (r << 16) | (gg << 8) | b);
                }
            }
        }
        return out;
    }

    private static BufferedImage draw(Entity entity, int size, float yaw, float tx, float ty, float scale) {
        return draw(entity, size, yaw, 0.0F, tx, ty, scale);
    }

    private static BufferedImage draw(Entity entity, int size, float yaw, float pitch,
                                      float tx, float ty, float scale) {
        Minecraft mc = Minecraft.getInstance();
        OffscreenTarget target = null;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            GlStateManager.enableRescaleNormal();
            GlStateManager.enableDepthTest();
            GlStateManager.depthFunc(GL11.GL_LEQUAL);
            GlStateManager.enableBlend();
            GlStateManager.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ZERO);

            GlStateManager.pushMatrix();
            GlStateManager.translatef(tx, ty, 0.0F);
            // 原版 RenderLivingBase 内部自带 scale(-1,-1,1)，与外层 -Y 翻转相抵后才是正立；
            // GeckoLib 的 GeoEntityRenderer 不做内部翻转，若仍套用外层 -Y 会整体上下颠倒，
            // 因此对这类渲染器改用正向 Y 缩放。
            GlStateManager.scalef(scale, appliesOwnYFlip(entity) ? scale : -scale, scale);
            RenderHelper.enableStandardItemLighting();
            mc.getRenderManager().renderEntity(entity, 0.0D, 0.0D, 0.0D, yaw, pitch, false);
            RenderHelper.disableStandardItemLighting();
            GlStateManager.popMatrix();

            GlStateManager.disableRescaleNormal();
            GlStateManager.disableDepthTest();
            return target.read();
        } catch (Throwable t) {
            ExporterLog.LOG.debug("实体离屏绘制失败: {}", t.toString());
            return null;
        } finally {
            if (target != null) {
                target.close();
            }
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
}
