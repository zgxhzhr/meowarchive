package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.entity.RendererLivingEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.boss.EntityDragon;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraft.client.renderer.Tessellator;

/**
 * 实体图标：客户端离屏渲染，默认 128×128。
 * 先按碰撞箱估一个比例渲染，再按实际像素范围重新缩放并居中，避免大体型实体被裁切。
 */
public final class EntityIconRenderer {
    /** 最近一次渲染吞掉的异常，供虚空拍照做「渲染器探针」。 */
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
     * 1.7.10 的渲染器常在 startDrawing 后抛异常，Tessellator 会停在“正在绘制”状态，
     * 之后任何 Gui.fill/绘制都会抛 Already tesselating。渲染失败后必须复位。
     */
    public static void resetTessellator() {
        Object t = Tessellator.instance;
        if (t == null) {
            return;
        }
        // reset() 是私有的，且生产环境字段名是 SRG，开发环境是 MCP，两个都试。
        if (invokeQuietly(t, "reset", "func_78380_c")) {
            return;
        }
        setBooleanQuietly(t, false, "isDrawing", "field_78415_z");
    }

    /**
     * 若 Tessellator 还停在一个未提交的批次上，先把它画到当前绑定的目标。
     * 离屏渲染前调用可避免上层 HUD/世界残留的几何在离屏期间被 flush 进来；
     * 离屏渲染后调用可保证渲染器写入的最后一批几何也进入本帧缓冲。
     */
    public static void flushTessellator() {
        Object t = Tessellator.instance;
        if (t == null) {
            return;
        }
        if (!Boolean.TRUE.equals(isDrawingQuietly(t))) {
            return;
        }
        invokeQuietly(t, "draw", "func_78381_a");
        resetTessellator();
    }

    private static Boolean isDrawingQuietly(Object target) {
        for (String name : new String[]{"isDrawing", "field_78415_z"}) {
            try {
                Field f = target.getClass().getDeclaredField(name);
                f.setAccessible(true);
                return f.getBoolean(target);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean invokeQuietly(Object target, String... names) {
        for (String name : names) {
            try {
                Method m = target.getClass().getDeclaredMethod(name);
                m.setAccessible(true);
                m.invoke(target);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static void setBooleanQuietly(Object target, boolean value, String... names) {
        for (String name : names) {
            try {
                Field f = target.getClass().getDeclaredField(name);
                f.setAccessible(true);
                f.setBoolean(target, value);
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    public static BufferedImage render(Class<? extends Entity> entityClass, int size) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || entityClass == null) {
            return null;
        }
        Entity entity = create(entityClass, mc);
        if (entity == null) {
            return null;
        }
        clearLastError();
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
                    if (lastError != null) {
                        // 渲染器抛异常与缩放无关，继续缩小只会重复抛异常并卡死渲染线程
                        return null;
                    }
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
            if (lastError != null) {
                return null;
            }
            // 碰撞箱远小于实际模型的实体（泰坦类）在初始比例下可能整块落在画布外，
            // draw 返回空不代表没有模型，继续缩小重试。
            for (int guard = 0; guard < 18 && image == null; guard++) {
                scale *= 0.5F;
                image = draw(entity, size, yaw, tx, ty, scale);
                if (lastError != null) {
                    return null;
                }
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
                if (lastError != null) {
                    return null;
                }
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
                    if (lastError != null) {
                        return null;
                    }
                    if (aligned != null) {
                        image = aligned;
                    }
                }
            }
            return image;
        } catch (Throwable t) {
            lastError = t;
            resetTessellator();
            ExporterLog.LOG.debug("实体渲染异常 {}: {}", entityClass.getName(), t.toString());
            return null;
        }
    }

    /**
     * 用指定参数渲染实体。
     *
     * <p>先在更大的画布上探出模型实际占据的像素范围，再一次性换算比例与位置；
     * 不依赖碰撞箱宽度估比例，也不假设「模型底边=原点」。渲染前后对实体的位置/朝向/帧计数做
     * 快照与还原，可安全传入世界里的实体。
     */
    public static BufferedImage render(Entity entity, int size, EntityRenderOptions options) {
        if (entity == null || options == null || size <= 0) {
            return null;
        }
        Snapshot snapshot = new Snapshot(entity);
        clearLastError();
        try {
            float yaw = options.yaw == null ? resolveYaw(entity) : options.yaw;
            prepare(entity, yaw, options);

            float bbH = Math.max(entity.height, 0.2F);
            float bbW = Math.max(entity.width, 0.2F);
            float margin = clamp(options.margin, 0.4F, 1.0F);
            float fit = size * margin;
            float scale = Math.min(fit / bbH, fit / (bbW * 2.2F));
            float maxScale = size * 1.2F;

            float tx = size / 2.0F;
            float ty = size * 0.94F;
            BufferedImage image;
            if (options.autoFit) {
                // 先在更大的画布上测出模型实际占据的像素范围，再一次性换算比例与位置。
                float target = size * margin;
                int probeSize = Math.max(size * 2, 256);
                float probeScale = probeSize * 0.7F / Math.max(Math.max(bbH, bbW), 0.2F);
                int[] box = null;
                boolean clipped = false;
                // 持续缩小 probe 比例，直到模型完整落进画布。
                // probe 为空不等于「没有模型」——碰撞箱远小于实际模型的实体在初始比例下
                // 可能整块都在画布外，此时必须继续缩小再测。
                for (int attempt = 0; attempt < 18; attempt++) {
                    BufferedImage probe = draw(entity, probeSize, yaw, options.pitch,
                            probeSize / 2.0F, probeSize / 2.0F, probeScale, options.brightness);
                    if (lastError != null) {
                        // 渲染器抛异常与缩放无关，继续缩小只会重复抛异常并卡死渲染线程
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
                ty = size * 0.94F - (box[3] - probeSize / 2.0F) * scaleRatio;
                image = draw(entity, size, yaw, options.pitch, tx, ty, scale, options.brightness);
                if (lastError != null) {
                    return null;
                }
                // 若最终换算仍全部落在画布外（比例估偏），继续缩小再画。
                for (int guard = 0; guard < 6 && image == null; guard++) {
                    scale *= 0.5F;
                    image = draw(entity, size, yaw, options.pitch, tx, ty, scale, options.brightness);
                    if (lastError != null) {
                        return null;
                    }
                }
                if (image == null) {
                    return null;
                }
                // 兜底：probe 用尽仍贴边时，以脚底为锚点继续收缩，直到内容完整落入画布。
                for (int guard = 0; guard < 6 && clipped && touchesEdge(image); guard++) {
                    scale *= 0.7F;
                    image = draw(entity, size, yaw, options.pitch, tx, ty, scale, options.brightness);
                    if (lastError != null) {
                        return null;
                    }
                    if (image == null) {
                        return null;
                    }
                }
                if (clipped) {
                    ExporterLog.LOG.warn("自动构图仍触边 entity={} size={} probe={} box={} scale={}",
                            entity.getClass().getName(), size, probeSize,
                            java.util.Arrays.toString(box), scale);
                }
            } else {
                image = draw(entity, size, yaw, options.pitch, tx, ty, scale, options.brightness);
                if (image == null) {
                    return null;
                }
            }

            // 用户缩放/偏移：绕画布中心缩放，再整体平移
            if (options.zoom != 1.0F || options.offsetX != 0.0F || options.offsetY != 0.0F) {
                float zx = size / 2.0F + (tx - size / 2.0F) * options.zoom + options.offsetX * size;
                float zy = size / 2.0F + (ty - size / 2.0F) * options.zoom - options.offsetY * size;
                float zs = scale * options.zoom;
                BufferedImage zoomed = draw(entity, size, yaw, options.pitch, zx, zy, zs, options.brightness);
                if (zoomed != null) {
                    image = zoomed;
                    tx = zx;
                    ty = zy;
                }
            }

            return finish(image, size, options, tx, ty);
        } catch (Throwable t) {
            lastError = t;
            resetTessellator();
            ExporterLog.LOG.debug("实体渲染异常 " + entity.getClass().getName() + ": " + t.toString());
            return null;
        } finally {
            snapshot.restore(entity);
        }
    }

    /** 渲染前的姿态与位置：位置归零、按参数朝向、帧计数归到指定姿态帧。 */
    private static void prepare(Entity entity, float yaw, EntityRenderOptions options) {
        entity.setPosition(0.0D, 0.0D, 0.0D);
        entity.rotationYaw = yaw;
        entity.rotationPitch = 0.0F;
        entity.prevRotationYaw = yaw;
        entity.prevRotationPitch = 0.0F;
        entity.motionX = 0.0D;
        entity.motionY = 0.0D;
        entity.motionZ = 0.0D;
        float headYaw = options.headYaw == null ? yaw : options.headYaw;
        if (entity instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) entity;
            living.rotationYawHead = headYaw;
            living.prevRotationYawHead = headYaw;
            living.renderYawOffset = yaw;
            living.prevRenderYawOffset = yaw;
        }
        entity.ticksExisted = Math.max(0, options.tick);
        normalizeSpawnState(entity);
    }

    private static BufferedImage draw(Entity entity, int size, float yaw, float pitch,
                                      float tx, float ty, float scale, float brightness) {
        OffscreenTarget target = null;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            GL11.glEnable(GL12.GL_RESCALE_NORMAL);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

            GL11.glPushMatrix();
            GL11.glTranslatef(tx, ty, 0.0F);
            // 原版 RendererLivingEntity 内部自带 scale(-1,-1,1)，与外层 -Y 翻转相抵后才是正立；
            // 自定义渲染器（如 GeckoLib）不做内部翻转，若仍套用外层 -Y 会整体上下颠倒。
            GL11.glScalef(scale, appliesOwnYFlip(entity) ? scale : -scale, scale);
            // 末影龙的渲染器完全无视传入的 yaw，而是按自身的飞行轨迹数组决定朝向；
            // 裸建实体没有轨迹数据，水平角度就永远不变，这里自己绕 Y 轴转。
            if (entity instanceof EntityDragon) {
                GL11.glRotatef(yaw, 0.0F, 1.0F, 0.0F);
            }
            if (pitch != 0.0F) {
                GL11.glRotatef(pitch, 1.0F, 0.0F, 0.0F);
            }
            boolean restoreFog = beginFullBrightLighting();
            try {
                RenderHelper.enableStandardItemLighting();
                try {
                    Render renderer = RenderManager.instance.getEntityRenderObject(entity);
                    if (renderer != null) {
                        renderer.doRender(entity, 0.0D, 0.0D, 0.0D, yaw, 1.0F);
                    }
                } finally {
                    RenderHelper.disableStandardItemLighting();
                }
            } finally {
                endFullBrightLighting(restoreFog);
            }
            GL11.glPopMatrix();

            GL11.glDisable(GL12.GL_RESCALE_NORMAL);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            BufferedImage image = target.read();
            if (image != null && brightness != 1.0F) {
                brighten(image, clamp(brightness, 0.1F, 2.0F));
            }
            return image;
        } catch (Throwable t) {
            lastError = t;
            resetTessellator();
            ExporterLog.LOG.debug("实体离屏绘制失败: " + t.toString());
            return null;
        } finally {
            if (target != null) {
                target.close();
            }
            RenderUtil.restoreGuiState();
        }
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
                int cy = (int) ty - h / 2;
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
     * 部分模组渲染器会在画布边缘画很淡的光晕/特效面片，普通 bounds 会把它当成主体，
     * 导致内容被反复缩小、最后缩成一小块。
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

    /** 离屏绘制前强制全亮：关雾 + 绑定 lightmap 并把坐标锁到 240,240；返回原雾状态。 */
    private static boolean beginFullBrightLighting() {
        boolean fog = GL11.glIsEnabled(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_FOG);
        Minecraft.getMinecraft().entityRenderer.enableLightmap(1.0D);
        OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 240.0F, 240.0F);
        return fog;
    }

    private static void endFullBrightLighting(boolean restoreFog) {
        Minecraft.getMinecraft().entityRenderer.disableLightmap(1.0D);
        if (restoreFog) {
            GL11.glEnable(GL11.GL_FOG);
        }
    }

    /** 线性提亮，保留 alpha 与原图的明暗比例（1.7.10 的着色器颜色会被渲染器覆盖，改在图层面做）。 */
    private static void brighten(BufferedImage image, float gain) {
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                int a = argb >>> 24;
                if (a == 0) {
                    continue;
                }
                int r = Math.min(255, Math.round(((argb >> 16) & 0xFF) * gain));
                int g = Math.min(255, Math.round(((argb >> 8) & 0xFF) * gain));
                int b = Math.min(255, Math.round((argb & 0xFF) * gain));
                image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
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
        private final float rotationYaw;
        private final float rotationPitch;
        private final float prevRotationYaw;
        private final float prevRotationPitch;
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
            this.rotationYaw = entity.rotationYaw;
            this.rotationPitch = entity.rotationPitch;
            this.prevRotationYaw = entity.prevRotationYaw;
            this.prevRotationPitch = entity.prevRotationPitch;
            this.ticksExisted = entity.ticksExisted;
            this.living = entity instanceof EntityLivingBase;
            if (entity instanceof EntityLivingBase) {
                EntityLivingBase base = (EntityLivingBase) entity;
                this.headYaw = base.rotationYawHead;
                this.prevHeadYaw = base.prevRotationYawHead;
                this.renderYawOffset = base.renderYawOffset;
                this.prevRenderYawOffset = base.prevRenderYawOffset;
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
            entity.rotationYaw = rotationYaw;
            entity.rotationPitch = rotationPitch;
            entity.prevRotationYaw = prevRotationYaw;
            entity.prevRotationPitch = prevRotationPitch;
            entity.ticksExisted = ticksExisted;
            if (living && entity instanceof EntityLivingBase) {
                EntityLivingBase base = (EntityLivingBase) entity;
                base.rotationYawHead = headYaw;
                base.prevRotationYawHead = prevHeadYaw;
                base.renderYawOffset = renderYawOffset;
                base.prevRenderYawOffset = prevRenderYawOffset;
            }
        }
    }

    private static Entity create(Class<? extends Entity> entityClass, Minecraft mc) {        try {
            Constructor<? extends Entity> ctor = entityClass.getConstructor(net.minecraft.world.World.class);
            return ctor.newInstance(mc.theWorld);
        } catch (Throwable t) {
            lastError = t;
            ExporterLog.LOG.debug("实体创建失败 {}: {}", entityClass.getName(), t.toString());
            return null;
        }
    }

    /**
     * 裸建实体（未经 spawn）时，部分模组的生物会停留在 spawn 动画首帧（模型埋在地下或被隐藏），
     * 截出来是全透明。这里把常见的"已生成"开关置为 true，让模型回到待机姿态。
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
     * 模型朝向：原版活体渲染器（RendererLivingEntity）模型正面朝 +Z，30° 得到三分之四正面；
     * 其它自定义渲染器按 -Z 建模，同一变换下 30° 会转到侧面，取 15°。
     */
    private static float resolveYaw(Entity entity) {
        try {
            Object renderer = RenderManager.instance.getEntityRenderObject(entity);
            if (renderer instanceof RendererLivingEntity) {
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
            Object renderer = RenderManager.instance.getEntityRenderObject(entity);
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
        if (entity instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) entity;
            living.rotationYawHead = yaw;
            living.prevRotationYawHead = yaw;
            living.renderYawOffset = yaw;
            living.prevRenderYawOffset = yaw;
        }
    }

    @SuppressWarnings("unchecked")
    private static BufferedImage draw(Entity entity, int size, float yaw, float tx, float ty, float scale) {
        OffscreenTarget target = null;
        try {
            target = new OffscreenTarget(size);
            target.begin();

            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            GL11.glEnable(GL12.GL_RESCALE_NORMAL);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

            GL11.glPushMatrix();
            GL11.glTranslatef(tx, ty, 0.0F);
            // 原版 RendererLivingEntity 内部自带 scale(-1,-1,1)，与外层 -Y 翻转相抵后才是正立；
            // GeckoLib 的 GeoEntityRenderer 不做内部翻转，若仍套用外层 -Y 会整体上下颠倒，
            // 因此对这类渲染器改用正向 Y 缩放。
            GL11.glScalef(scale, appliesOwnYFlip(entity) ? scale : -scale, scale);
            boolean restoreFog = beginFullBrightLighting();
            try {
                RenderHelper.enableStandardItemLighting();
                try {
                    Render renderer = RenderManager.instance.getEntityRenderObject(entity);
                    if (renderer != null) {
                        renderer.doRender(entity, 0.0D, 0.0D, 0.0D, yaw, 1.0F);
                    }
                } finally {
                    RenderHelper.disableStandardItemLighting();
                }
            } finally {
                endFullBrightLighting(restoreFog);
            }
            GL11.glPopMatrix();

            GL11.glDisable(GL12.GL_RESCALE_NORMAL);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            return target.read();
        } catch (Throwable t) {
            lastError = t;
            resetTessellator();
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
}
