package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.math.Axis;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;

/**
 * 实体图标：客户端离屏渲染，默认 128×128。
 * 先按碰撞箱估一个比例渲染，再按实际像素范围重新缩放并居中，避免大体型实体被裁切。
 *
 * <p>批量导出走 {@link #render(EntityType, int)}（默认参数，行为与之前一致）；
 * 单实体预览/导出走 {@link #render(Entity, int, EntityRenderOptions)}，可调角度、俯仰、缩放、
 * 偏移、亮度、阴影与背景。渲染前后会对实体的位置/朝向/帧计数做快照与还原，可安全传入世界里的实体。
 */
public final class EntityIconRenderer {
    private EntityIconRenderer() {
    }

    /**
     * 批量导出入口。部分模组的生物裸建后要走过出场动画才显形（首帧埋在地下或整体隐藏），
     * 首帧为空时按不同姿态帧再试，取内容最多的一帧；正常实体只渲染一次。
     */
    private static final int[] SPAWN_FRAME_TICKS = {40, 80, 160, 240};

    public static BufferedImage render(EntityType<?> type, int size) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        Entity entity;
        try {
            entity = type.create(mc.level);
        } catch (Throwable t) {
            return null;
        }
        if (entity == null) {
            return null;
        }
        BufferedImage first = render(entity, size, new EntityRenderOptions());
        if (first != null) {
            return first;
        }
        BufferedImage best = null;
        int bestPixels = 0;
        for (int tick : SPAWN_FRAME_TICKS) {
            EntityRenderOptions options = new EntityRenderOptions();
            options.tick = tick;
            BufferedImage image = render(entity, size, options);
            if (image == null) {
                continue;
            }
            int pixels = contentPixels(image);
            if (pixels > bestPixels) {
                bestPixels = pixels;
                best = image;
            }
        }
        if (best == null) {
            // 所有姿态帧都为空：记录实体状态，便于区分“真无模型”与“被渲染器跳过”。
            try {
                String renderer = mc.getEntityRenderDispatcher().getRenderer(entity).getClass().getName();
                ExporterLog.LOG.warn("实体所有姿态帧均为空 type={} renderer={} invisible={} removed={} alive={} health={} maxHealth={} bb={}x{}",
                        type, renderer, entity.isInvisible(), entity.isRemoved(), entity.isAlive(),
                        entity instanceof LivingEntity le ? le.getHealth() : -1.0F,
                        entity instanceof LivingEntity le2 ? le2.getMaxHealth() : -1.0F,
                        entity.getBbWidth(), entity.getBbHeight());
            } catch (Throwable ignored) {
            }
        }
        return best;
    }

    /**
     * 用指定参数渲染实体。传入世界实体时不会改变其可见状态（内部做快照还原）。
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
            float ty = size * 0.94F;
            BufferedImage image;
            if (options.autoFit) {
                // 先在更大的画布上测出模型实际占据的像素范围，再一次性换算比例与位置。
                // 不依赖碰撞箱宽度估比例，也不假设“模型底边=原点”：部分渲染器会把模型画在原点下方，
                // 旧版用画布内迭代反馈时会把这种情况误判成溢出，反复缩小，最后缩成角落小块。
                float target = size * margin;
                int probeSize = Math.max(size * 2, 256);
                float probeScale = probeSize * 0.7F / Math.max(Math.max(bbH, bbW), 0.2F);
                int[] box = null;
                boolean clipped = false;
                // 持续缩小 probe 比例，直到模型完整落进画布。
                // 注意：probe 为空不等于“没有模型”——碰撞箱远小于实际模型的实体（泰坦类）在初始比例下
                // 可能整块都在画布外，此时必须继续缩小再测，否则会被误判成 noVisual。
                for (int attempt = 0; attempt < 18; attempt++) {
                    BufferedImage probe = draw(entity, probeSize, yaw, options.pitch,
                            probeSize / 2.0F, probeSize / 2.0F, probeScale, options.brightness);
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
                // 若最终换算仍全部落在画布外（比例估偏），继续缩小再画。
                for (int guard = 0; guard < 6 && image == null; guard++) {
                    scale *= 0.5F;
                    image = draw(entity, size, yaw, options.pitch, tx, ty, scale, options.brightness);
                }
                if (image == null) {
                    return null;
                }
                // 兜底：probe 用尽仍贴边时，以脚底为锚点继续收缩，直到内容完整落入画布。
                for (int guard = 0; guard < 6 && clipped && touchesEdge(image); guard++) {
                    scale *= 0.7F;
                    image = draw(entity, size, yaw, options.pitch, tx, ty, scale, options.brightness);
                    if (image == null) {
                        return null;
                    }
                }
                if (clipped) {
                    ExporterLog.LOG.warn("自动构图仍触边 type={} size={} probe={} box={} scale={}",
                            entity.getType(), size, probeSize, java.util.Arrays.toString(box), scale);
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
            return null;
        } finally {
            snapshot.restore(entity);
        }
    }

    /**
     * 裸建实体（未经 spawn）时，部分模组的生物会停留在 spawn 动画首帧（模型埋在地下或被隐藏），
     * 截出来是全透明。这里把常见的“已生成”开关置为 true，让模型回到待机姿态。
     * 只调用模组自带的公开 setter，不做 Minecraft 内部字段反射。
     */
    private static void normalizeSpawnState(Entity entity) {
        for (String name : new String[]{"setSpawn", "setHasSpawned", "setSpawned", "setInitialized"}) {
            try {
                Method setter = entity.getClass().getMethod(name, boolean.class);
                setter.invoke(entity, true);
            } catch (NoSuchMethodException ignored) {
                // 该实体没有这个开关，继续试下一个
            } catch (Throwable ignored) {
                // 调用失败不影响正常渲染
            }
        }
    }

    /**
     * MCreator 的“成长型”实体把模型缩放存在同步数据 growTick 里：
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
     * 模型朝向：原版（LivingEntityRenderer）模型按 +Z 建模，30° 得到三分之四正面；
     * GeckoLib 等自定义渲染器的模型按 -Z 建模，同一变换下 30° 正好转到正侧面，
     * 取 15° 才能让脸朝向镜头（此前对它们沿用调用方的 150°，导致整体背对镜头）。
     */
    private static float resolveYaw(Entity entity) {
        try {
            if (Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity)
                    instanceof LivingEntityRenderer<?, ?>) {
                return 30.0F;
            }
        } catch (Throwable ignored) {
        }
        return 15.0F;
    }

    private static void prepare(Entity entity, float yaw, EntityRenderOptions options) {
        entity.setPos(0.0, 0.0, 0.0);
        entity.setYRot(yaw);
        entity.setXRot(0.0F);
        float headYaw = options.headYaw == null ? yaw : options.headYaw;
        entity.setYHeadRot(headYaw);
        if (entity instanceof LivingEntity living) {
            living.yBodyRot = yaw;
            living.yBodyRotO = yaw;
            living.yHeadRot = headYaw;
            living.yHeadRotO = headYaw;
        }
        entity.setOldPosAndRot();
        entity.setDeltaMovement(0.0, 0.0, 0.0);
        entity.setNoGravity(true);
        entity.tickCount = Math.max(0, options.tick);
        normalizeSpawnState(entity);
        normalizeGrowth(entity);
        // 裸建实体常见的“未初始化状态”：被标成隐身，或生命值还是 0（处于死亡态）。
        // 部分渲染器遇到这两种状态会直接不画，截图中就是全透明。
        entity.setInvisible(false);
        if (entity instanceof LivingEntity living) {
            living.deathTime = 0;
            if (living.getHealth() <= 0.0F) {
                living.setHealth(Math.max(1.0F, living.getMaxHealth()));
            }
        }
    }

    private static BufferedImage draw(Entity entity, int size, float yaw, float pitch,
                                      float tx, float ty, float scale, float brightness) {
        Minecraft mc = Minecraft.getInstance();
        TextureTarget target = null;
        ByteBuffer buffer = null;
        MultiBufferSource.BufferSource buffers = null;
        try {
            target = new TextureTarget(size, size, true, Minecraft.ON_OSX);
            target.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            target.clear(Minecraft.ON_OSX);
            target.bindWrite(true);

            RenderSystem.clearColor(0.0F, 0.0F, 0.0F, 0.0F);
            RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.enableDepthTest();
            float b = clamp(brightness, 0.1F, 2.0F);
            RenderSystem.setShaderColor(b, b, b, 1.0F);
            RenderSystem.setProjectionMatrix(
                    new Matrix4f().setOrtho(0.0F, size, size, 0.0F, 1000.0F, 21000.0F),
                    VertexSorting.ORTHOGRAPHIC_Z);

            buffers = mc.renderBuffers().bufferSource();
            PoseStack pose = new PoseStack();
            pose.pushPose();
            pose.translate(tx, ty, 0.0F);
            pose.scale(scale, -scale, scale);
            // 末影龙的渲染器完全无视传入的 yaw，而是按自身的飞行轨迹数组决定朝向；
            // 裸建实体没有轨迹数据，水平角度就永远不变，这里自己绕 Y 轴转。
            if (entity instanceof EnderDragon) {
                pose.mulPose(Axis.YP.rotationDegrees(yaw));
            }
            if (pitch != 0.0F) {
                pose.mulPose(Axis.XP.rotationDegrees(pitch));
            }
            mc.getEntityRenderDispatcher().render(entity, 0.0, 0.0, 0.0, yaw, 0.0F, pose,
                    buffers, 0xF000F0);
            buffers.endBatch();
            pose.popPose();

            buffer = MemoryUtil.memAlloc(size * size * 4);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glReadPixels(0, 0, size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buffer);

            BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            byte[] row = new byte[size * 4];
            boolean any = false;
            for (int y = 0; y < size; y++) {
                int srcRow = (size - 1 - y) * size * 4;
                buffer.position(srcRow);
                buffer.get(row);
                for (int x = 0; x < size; x++) {
                    int r = row[x * 4] & 0xFF;
                    int g = row[x * 4 + 1] & 0xFF;
                    int bl = row[x * 4 + 2] & 0xFF;
                    int a = row[x * 4 + 3] & 0xFF;
                    if (a > 8) {
                        any = true;
                    }
                    image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | bl);
                }
            }
            return any ? image : null;
        } catch (Throwable t) {
            ExporterLog.LOG.warn("实体离屏渲染异常 type={} size={}", entity.getType(), size, t);
            return null;
        } finally {
            if (buffers != null) {
                try {
                    buffers.endBatch();
                } catch (Throwable ignored) {
                }
            }
            if (buffer != null) {
                MemoryUtil.memFree(buffer);
            }
            if (target != null) {
                target.unbindWrite();
                target.destroyBuffers();
            }
            Minecraft main = Minecraft.getInstance();
            main.getMainRenderTarget().bindWrite(true);
            RenderSystem.setProjectionMatrix(
                    new Matrix4f().setOrtho(0.0F,
                            main.getWindow().getGuiScaledWidth(),
                            main.getWindow().getGuiScaledHeight(),
                            0.0F, 1000.0F, 21000.0F),
                    VertexSorting.ORTHOGRAPHIC_Z);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    /** 背景与阴影在 Java2D 侧合成，避免在 3D 离屏里再搭一套 GUI 渲染。 */
    private static BufferedImage finish(BufferedImage image, int size, EntityRenderOptions options,
                                        float tx, float ty) {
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

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 不透明像素数量，用于多帧比较哪一帧模型露出得最多。 */
    private static int contentPixels(BufferedImage image) {
        int count = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) >>> 24) > 8) {
                    count++;
                }
            }
        }
        return count;
    }

    /** 内容是否贴到画布边缘（自动构图后仍贴边说明模型被裁掉了）。 */
    private static boolean touchesEdge(BufferedImage image) {
        int[] box = bounds(image);
        return box != null && (box[0] <= 0 || box[1] <= 0
                || box[2] >= image.getWidth() - 1 || box[3] >= image.getHeight() - 1);
    }

    /** 渲染前的实体状态快照，渲染后还原，避免影响世界里正在展示的实体。 */
    private static final class Snapshot {
        private final double x;
        private final double y;
        private final double z;
        private final float yRot;
        private final float xRot;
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
        private final boolean invisible;
        private final float health;
        private final int deathTime;

        private Snapshot(Entity entity) {
            this.x = entity.getX();
            this.y = entity.getY();
            this.z = entity.getZ();
            this.yRot = entity.getYRot();
            this.xRot = entity.getXRot();
            this.yHeadRot = entity.getYHeadRot();
            this.noGravity = entity.isNoGravity();
            this.tickCount = entity.tickCount;
            this.invisible = entity.isInvisible();
            var movement = entity.getDeltaMovement();
            this.dx = movement.x;
            this.dy = movement.y;
            this.dz = movement.z;
            this.living = entity instanceof LivingEntity;
            if (entity instanceof LivingEntity living) {
                this.yHeadRotO = living.yHeadRotO;
                this.yBodyRot = living.yBodyRot;
                this.yBodyRotO = living.yBodyRotO;
                this.health = living.getHealth();
                this.deathTime = living.deathTime;
            } else {
                this.yHeadRotO = 0.0F;
                this.yBodyRot = 0.0F;
                this.yBodyRotO = 0.0F;
                this.health = 0.0F;
                this.deathTime = 0;
            }
        }

        private static Snapshot of(Entity entity) {
            return new Snapshot(entity);
        }

        private void restore(Entity entity) {
            entity.setPos(x, y, z);
            entity.setYRot(yRot);
            entity.setXRot(xRot);
            entity.setYHeadRot(yHeadRot);
            entity.setDeltaMovement(dx, dy, dz);
            entity.setNoGravity(noGravity);
            entity.tickCount = tickCount;
            entity.setInvisible(invisible);
            if (living && entity instanceof LivingEntity living) {
                living.yHeadRotO = yHeadRotO;
                living.yBodyRot = yBodyRot;
                living.yBodyRotO = yBodyRotO;
                living.setHealth(health);
                living.deathTime = deathTime;
            }
            entity.setOldPosAndRot();
        }
    }
}
