package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityFallingBlock;
import net.minecraft.entity.monster.EntityMob;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.util.ITeleporter;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 虚空实体拍照：把目标实体真正生成在自建虚空维度的固定机位前，
 * 由游戏完整渲染管线绘制，然后在世界渲染阶段读回帧缓冲。
 *
 * <p>1.12.2 的 Forge 只有 {@code RenderWorldLastEvent}：该帧里天空/雾已经画进缓冲，
 * 直接读会把它们一起抠出来，所以在该阶段先清空颜色/深度缓冲，再用事件提供的
 * 相机矩阵手动画一次目标实体，最后读回。
 *
 * <p>逐帧状态机：
 * <pre>
 * IDLE/DONE --poll--> 生成实体+摆好机位 --WAIT_SYNC(3 tick)--> READY
 * READY --RenderWorldLast(清屏+重绘)--> 读像素 --> DONE
 * </pre>
 */
public final class VoidEntityCapture implements EntityCapture.Backend {

    public static final VoidEntityCapture INSTANCE = new VoidEntityCapture();

    /** 实体站位（虚空维度内固定点）。 */
    private static final Vec3d SPAWN = new Vec3d(0.5, 129.0, 0.5);
    /** 相机基准朝向：面向 -Z（实体在正前方）。 */
    private static final float CAM_YAW = 180.0F;
    /** 水平偏角：绕实体转一点，避免完全正对，侧面细节更清楚。 */
    private static final double CAM_YAW_OFFSET_DEG = 25.0;
    /** 俯视角度：镜头抬高一点，能看到顶面细节。 */
    private static final double CAM_ELEVATION_DEG = 15.0;
    /** 首次进入维度的等待 tick 数（等维度切换+区块）。 */
    private static final int WAIT_DIMENSION = 30;
    /** 后续实体的等待 tick 数（等实体同步）。 */
    private static final int WAIT_ENTITY = 3;
    /** 捕获超时（tick），超时后放弃并回退离屏渲染。 */
    private static final int FAILSAFE = 60;
    /** 目标实体出场即死时，最多重新召唤的次数。 */
    private static final int MAX_RESPAWNS = 8;

    private enum Phase { IDLE, WAIT_SYNC, READY, DONE, FAILED }

    private volatile Phase phase = Phase.IDLE;
    private volatile Target current;
    private Target failedFor;
    private int ticksLeft;
    private int failsafe;
    private volatile UUID spawnedId;
    /** 抓拍所用玩家：认主类实体需要它当主人，否则会自毁。 */
    private volatile UUID camPlayerId;
    /** 目标实体消失后的重新召唤次数。 */
    private int respawns;
    /** 场景清理节流计数（每 2 tick 清一次非目标实体）。 */
    private int cleanCooldown;
    private BufferedImage hiRes;
    /** 候选图：取含半透明像素优先、面积次之的最佳一张。 */
    private BufferedImage bestImg;
    private int bestScore = -1;
    private int bestSemi;
    private final Map<Integer, BufferedImage> cache = new HashMap<>();

    /** 是否已经切到虚空维度并把玩家机位摆好。 */
    private boolean sceneReady;
    /** 客户端侧的目标实体引用，供手动重绘使用。 */
    private Entity clientTarget;

    /** 拍照期间临时关闭的云设置，拍完还原。 */
    private int prevClouds = -1;
    /** 拍照期间需要临时关掉的 F3+B 碰撞箱开关，null 表示未改动。 */
    private Boolean prevHitboxes;

    /** 机位（脚底坐标）与俯仰，供重新传送时复用。 */
    private volatile Vec3d camPos;
    private volatile float camPitch;
    private volatile float camYaw = CAM_YAW;
    /** 机位漂移后重新传送的次数上限。 */
    private int reteleports;

    /** 临时开启飞行前保存的玩家能力，用于还原。 */
    private boolean abilitiesSaved;
    private boolean prevMayFly;
    private boolean prevFlying;

    /** 玩家原始状态，用于 reset() 还原。 */
    private boolean playerSaved;
    private Vec3d playerPos = new Vec3d(0.0, 0.0, 0.0);
    private float playerYaw;
    private float playerPitch;
    private int playerDim;

    private VoidEntityCapture() {
    }

    // ==================== Backend ====================

    @Override
    public synchronized BufferedImage poll(Target target, int size) {
        switch (phase) {
            case DONE:
                if (sameTarget(current, target) && hiRes != null) {
                    return cache.computeIfAbsent(size, this::scaleTo);
                }
                begin(target);
                return null;
            case FAILED:
                if (sameTarget(failedFor, target)) {
                    return null; // 已判定失败：交给上层回退离屏渲染
                }
                begin(target);
                return null;
            case IDLE:
                begin(target);
                return null;
            default:
                return null; // WAIT_SYNC / READY：还在进行中
        }
    }

    @Override
    public synchronized boolean isPending() {
        return phase == Phase.WAIT_SYNC || phase == Phase.READY;
    }

    @Override
    public synchronized boolean isFailed(Target target) {
        return phase == Phase.FAILED && sameTarget(failedFor, target);
    }

    @Override
    public synchronized void reset() {
        discardSpawned();
        scheduleClearVoidScene();
        restorePlayer();
        restoreClouds();
        restoreHitboxes();
        sceneReady = false;
        clientTarget = null;
        phase = Phase.IDLE;
        current = null;
        failedFor = null;
        hiRes = null;
        cache.clear();
    }

    private static boolean sameTarget(Target a, Target b) {
        if (a == null || b == null) {
            return a == b;
        }
        return Objects.equals(a.id, b.id) && Objects.equals(a.entityClass, b.entityClass);
    }

    // ==================== 启动一次捕获 ====================

    private void begin(Target target) {
        Minecraft mc = Minecraft.getMinecraft();
        MinecraftServer server = mc.getIntegratedServer();
        if (server == null || mc.world == null || mc.player == null) {
            fail(target, "no server/level/player");
            return;
        }
        if (!VoidDimension.isReady()) {
            fail(target, "void dimension missing");
            return;
        }
        if (target.entityClass == null) {
            fail(target, "entity class missing");
            return;
        }
        // 有些模组实体没有注册客户端渲染器。这类实体一旦被召唤进世界，
        // 原版在实体渲染阶段取 renderer 会得到 null 并抛 NPE，直接崩掉整个客户端。
        // 所以召唤前先检查，缺失就判定失败，交给离屏渲染兜底。
        try {
            Entity probe = EntityList.newEntity(target.entityClass, mc.world);
            if (probe == null) {
                fail(target, "probe create returned null");
                return;
            }
            if (mc.getRenderManager().getEntityRenderObject(probe) == null) {
                fail(target, "no client renderer");
                return;
            }
        } catch (Throwable t) {
            fail(target, "probe failed: " + t);
            return;
        }

        current = target;
        hiRes = null;
        bestImg = null;
        bestScore = -1;
        bestSemi = 0;
        cache.clear();
        failsafe = 0;
        reteleports = 0;
        respawns = 0;
        clientTarget = null;
        suppressClouds();
        suppressHitboxes();
        ticksLeft = sceneReady ? WAIT_ENTITY : WAIT_DIMENSION;
        phase = Phase.WAIT_SYNC;

        final UUID playerId = mc.player.getUniqueID();
        camPlayerId = playerId;
        final boolean needTeleport = !sceneReady;
        server.addScheduledTask(() -> {
            try {
                WorldServer voidLevel = VoidDimension.world(server);
                if (voidLevel == null) {
                    fail(current, "void world unavailable");
                    return;
                }
                EntityPlayerMP sp = server.getPlayerList().getPlayerByUUID(playerId);
                if (sp == null) {
                    fail(current, "player missing");
                    return;
                }
                Entity e = spawnTarget(voidLevel, sp);
                if (e == null) {
                    fail(current, "spawn failed");
                    return;
                }
                clearStrayEntities(voidLevel);

                if (needTeleport && !playerSaved) {
                    playerSaved = true;
                    playerPos = new Vec3d(sp.posX, sp.posY, sp.posZ);
                    playerYaw = sp.rotationYaw;
                    playerPitch = sp.rotationPitch;
                    playerDim = sp.dimension;
                }
                if (!abilitiesSaved) {
                    abilitiesSaved = true;
                    prevMayFly = sp.capabilities.allowFlying;
                    prevFlying = sp.capabilities.isFlying;
                }
                sceneReady = true;
                // 按实体尺寸算机位：保证整只实体都进画面，不会被裁掉半截
                double h = Math.max(0.6D, e.height);
                double wid = Math.max(0.6D, e.width);
                double dist = Math.max(2.4D, Math.max(h, wid) * 1.9D + 0.8D);
                double centerY = SPAWN.y + h * 0.5D;
                double yawRad = Math.toRadians(CAM_YAW_OFFSET_DEG);
                double camX = SPAWN.x + dist * Math.sin(yawRad);
                double camZ = SPAWN.z + dist * Math.cos(yawRad);
                float yaw = (float) (CAM_YAW - CAM_YAW_OFFSET_DEG);
                double eyeY = centerY + dist * Math.tan(Math.toRadians(CAM_ELEVATION_DEG));
                float pitch = (float) CAM_ELEVATION_DEG;
                // changeDimension 的 y 是脚底，扣掉眼高才与计算出的镜头位置对齐
                double feetY = eyeY - sp.getEyeHeight();
                camPos = new Vec3d(camX, feetY, camZ);
                camPitch = pitch;
                camYaw = yaw;
                teleport(sp, VoidDimension.id(), camX, feetY, camZ, yaw, pitch);
                ExporterLog.LOG.info("[VoidCap] camera h={} dist={} eyeY={} yaw={} pitch={}",
                        h, dist, eyeY, yaw, pitch);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] spawn runnable failed: {}", t.toString());
            }
        });
        ExporterLog.LOG.info("[VoidCap] begin {} wait={}", target.id, ticksLeft);
    }

    private synchronized void fail(Target target, String reason) {
        ExporterLog.LOG.warn("[VoidCap] give up {}: {}", target == null ? null : target.id, reason);
        phase = Phase.FAILED;
        failedFor = target;
        sceneReady = false;
        discardSpawned();
    }

    // ==================== tick ====================

    public void onClientTick() {
        if (phase != Phase.WAIT_SYNC) {
            return;
        }
        // 抓拍期间场景要干净：实体出场常会顺带召唤仆从、生成区域效果云/闪电，
        // 还会冒粒子。这些内容留在画面里会污染当前这张、甚至下一张图标。
        clearClientPollution();
        if (++cleanCooldown % 2 == 0) {
            scheduleCleanVoidEntities();
        }
        failsafe++;
        if (failsafe > FAILSAFE) {
            fail(current, "timeout");
            return;
        }
        if (ticksLeft > 0) {
            ticksLeft--;
            if (ticksLeft == 0) {
                Minecraft mc = Minecraft.getMinecraft();
                if (mc.world == null || mc.world.provider.getDimension() != VoidDimension.id()) {
                    fail(current, "not in void dimension: "
                            + (mc.world == null ? "null" : mc.world.provider.getDimension()));
                    return;
                }
                // 客户端若在传送后下坠过，机位会偏低，先拉回原点再抓帧
                Vec3d cam = camPos;
                if (cam != null && mc.player != null
                        && mc.player.getDistanceSq(cam.x, cam.y, cam.z) > 4.0D) {
                    if (reteleports < 3) {
                        reteleports++;
                        ExporterLog.LOG.warn("[VoidCap] camera drifted ({}), re-teleport #{}",
                                new Vec3d(mc.player.posX, mc.player.posY, mc.player.posZ), reteleports);
                        ticksLeft = WAIT_ENTITY + 2;
                        reteleportCamera();
                        return;
                    }
                    ExporterLog.LOG.warn("[VoidCap] camera still drifted, capture anyway");
                }
                phase = Phase.READY;
                ExporterLog.LOG.info("[VoidCap] ready to capture {}", current.id);
            }
        }
    }

    /** 在客户端世界里找到刚同步过来的目标实体，供手动重绘使用。 */
    private void refreshClientTarget() {
        Minecraft mc = Minecraft.getMinecraft();
        Target target = current;
        UUID id = spawnedId;
        if (mc.world == null || target == null) {
            return;
        }
        if (clientTarget != null && !clientTarget.isDead
                && id != null && id.equals(clientTarget.getUniqueID())) {
            return;
        }
        Entity found = null;
        double best = Double.MAX_VALUE;
        for (Entity e : mc.world.loadedEntityList) {
            if (target.entityClass == null || !target.entityClass.isInstance(e)) {
                continue;
            }
            if (id != null && id.equals(e.getUniqueID())) {
                found = e;
                break;
            }
            double d = e.getDistanceSq(SPAWN.x, SPAWN.y, SPAWN.z);
            if (d < best) {
                best = d;
                found = e;
            }
        }
        clientTarget = found;
    }

    /** 把玩家重新摆回机位（服务端执行）。 */
    private void reteleportCamera() {
        Minecraft mc = Minecraft.getMinecraft();
        MinecraftServer server = mc.getIntegratedServer();
        Vec3d pos = camPos;
        if (server == null || mc.player == null || pos == null) {
            return;
        }
        final UUID playerId = mc.player.getUniqueID();
        final float yaw = camYaw;
        final float pitch = camPitch;
        server.addScheduledTask(() -> {
            try {
                EntityPlayerMP sp = server.getPlayerList().getPlayerByUUID(playerId);
                if (sp == null) {
                    return;
                }
                teleport(sp, sp.dimension, pos.x, pos.y, pos.z, yaw, pitch);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] re-teleport failed: {}", t.toString());
            }
        });
    }

    /** 同维度/跨维度传送：定位 + 关闭重力 + 临时飞行，确保客户端视角不漂移。 */
    private void teleport(EntityPlayerMP sp, int dimension, double x, double y, double z,
                          float yaw, float pitch) {
        EntityPlayerMP player = sp;
        if (sp.dimension == dimension) {
            sp.connection.setPlayerLocation(x, y, z, yaw, pitch);
        } else {
            // 必须走 PlayerList.transferPlayerToDimension：它会额外发送 SPacketRespawn，
            // 客户端才会真正切到虚空维度。直接 changeDimension 只改服务端状态，
            // 客户端仍留在原世界，导致找不到目标实体（target=null）、拍照全部失败。
            // 1.12.2 的 transferPlayerToDimension 返回 void，且复用同一个玩家实例。
            sp.mcServer.getPlayerList()
                    .transferPlayerToDimension(sp, dimension, new FixedTeleporter(x, y, z, yaw, pitch));
        }
        player.setNoGravity(true);
        player.motionX = 0.0D;
        player.motionY = 0.0D;
        player.motionZ = 0.0D;
        player.fallDistance = 0.0F;
        player.capabilities.allowFlying = true;
        player.capabilities.isFlying = true;
        player.sendPlayerAbilities();
        player.connection.setPlayerLocation(x, y, z, yaw, pitch);
    }

    // ==================== 渲染阶段 ====================

    /** 由 Forge 的 RenderWorldLastEvent 转发。 */
    public void onRenderWorldLast(float partialTicks) {
        if (phase != Phase.READY) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        try {
            // 1.12.2 只有 RenderWorldLast，没有 BEFORE_ENTITIES 阶段。这里先清掉准星拾取结果，
            // 防止方块/实体选中框出现在后续帧；本帧已绘制的选中框会在下面的清屏里一并抹掉。
            mc.objectMouseOver = null;
            mc.pointedEntity = null;
            // 清掉共享 Tessellator 里可能残留的几何，避免手动重绘时被一起提交进帧缓冲
            EntityIconRenderer.resetTessellator();
            Entity target = clientTarget;
            if (target == null || target.isDead) {
                refreshClientTarget();
                target = clientTarget;
            }
            // 清成透明背景；虚空维度没有方块，此刻清空不会误删实体内容
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glColorMask(true, true, true, true);
            GL11.glDepthMask(true);
            GlStateManager.clearColor(0.0F, 0.0F, 0.0F, 0.0F);
            GlStateManager.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            if (target != null && !target.isDead) {
                renderTarget(mc, target, partialTicks);
            } else {
                ExporterLog.LOG.warn("[VoidCap] manual re-render skipped (target={})", target);
            }
            attempt("level");
            EntityIconRenderer.resetTessellator();
            commit();
        } catch (Throwable t) {
            EntityIconRenderer.resetTessellator();
            ExporterLog.LOG.warn("[VoidCap] render capture failed: {}", t.toString());
            fail(current, "render failed: " + t);
        }
    }

    /**
     * 清空缓冲后手动重绘目标实体。
     * RenderWorldLastEvent 的矩阵已带相机旋转，实体坐标按“世界坐标 - 相机坐标”传入即可。
     */
    private void renderTarget(Minecraft mc, Entity target, float partialTicks) {
        RenderManager rm = mc.getRenderManager();
        double x = target.lastTickPosX + (target.posX - target.lastTickPosX) * partialTicks;
        double y = target.lastTickPosY + (target.posY - target.lastTickPosY) * partialTicks;
        double z = target.lastTickPosZ + (target.posZ - target.lastTickPosZ) * partialTicks;
        GlStateManager.pushMatrix();
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.enableRescaleNormal();
        GlStateManager.enableDepth();
        GlStateManager.depthFunc(GL11.GL_LEQUAL);
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ZERO);
        // 世界渲染阶段雾还开着，虚空维度的雾会把实体压黑，重绘前先关掉
        GlStateManager.disableFog();
        RenderHelper.enableStandardItemLighting();
        try {
            rm.renderEntity(target, x - rm.viewerPosX, y - rm.viewerPosY, z - rm.viewerPosZ,
                    target.rotationYaw, partialTicks, false);
        } finally {
            RenderHelper.disableStandardItemLighting();
            GlStateManager.disableRescaleNormal();
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            GlStateManager.popMatrix();
        }
    }

    /** 拍照期间关掉云，避免云铺满画面把包围盒撑到全屏。 */
    private void suppressClouds() {
        Minecraft mc = Minecraft.getMinecraft();
        if (prevClouds < 0) {
            prevClouds = mc.gameSettings.clouds;
            if (prevClouds != 0) {
                mc.gameSettings.clouds = 0;
                ExporterLog.LOG.info("[VoidCap] clouds disabled during capture");
            }
        }
    }

    private void restoreClouds() {
        int prev = prevClouds;
        prevClouds = -1;
        if (prev >= 0) {
            Minecraft.getMinecraft().gameSettings.clouds = prev;
        }
    }

    /**
     * 关掉 F3+B 的碰撞箱：虚空拍照会手动重绘目标实体，RenderManager 在 debugBoundingBox
     * 开启时会把包围盒线框一起画进帧缓冲，被当成实体像素导出。
     */
    private void suppressHitboxes() {
        if (prevHitboxes != null) {
            return;
        }
        RenderManager dispatcher = Minecraft.getMinecraft().getRenderManager();
        prevHitboxes = dispatcher.isDebugBoundingBox();
        if (prevHitboxes) {
            dispatcher.setDebugBoundingBox(false);
            ExporterLog.LOG.info("[VoidCap] hitboxes disabled during capture");
        }
    }

    private void restoreHitboxes() {
        Boolean prev = prevHitboxes;
        prevHitboxes = null;
        if (prev != null && prev) {
            Minecraft.getMinecraft().getRenderManager().setDebugBoundingBox(true);
        }
    }

    /** 用当前帧缓冲尝试生成一张候选图，按半透明像素 + 像素数择优。 */
    private void attempt(String stageName) {
        Minecraft mc = Minecraft.getMinecraft();
        try {
            int w = mc.getFramebuffer().framebufferWidth;
            int h = mc.getFramebuffer().framebufferHeight;
            if (w <= 0 || h <= 0) {
                return;
            }
            ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
            buf.clear();
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);

            // 背景是清成 alpha=0 的透明黑；读回的颜色已被 alpha 预乘过。
            // 玻璃/水这类低 alpha 图层直接看几乎不可见，所以先反预乘再把 alpha 提亮。
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            int minX = w;
            int minY = h;
            int maxX = -1;
            int maxY = -1;
            int semiCount = 0;
            int nonZero = 0;
            for (int y = 0; y < h; y++) {
                int srcRow = (h - 1 - y) * w * 4;
                for (int x = 0; x < w; x++) {
                    int i = srcRow + x * 4;
                    int r = buf.get(i) & 0xFF;
                    int g = buf.get(i + 1) & 0xFF;
                    int b = buf.get(i + 2) & 0xFF;
                    int a = buf.get(i + 3) & 0xFF;
                    if (a == 0) {
                        img.setRGB(x, y, 0);
                        continue;
                    }
                    int r2 = Math.min(255, (r * 255 + a / 2) / a);
                    int g2 = Math.min(255, (g * 255 + a / 2) / a);
                    int b2 = Math.min(255, (b * 255 + a / 2) / a);
                    int a2 = a >= 244 ? 255 : Math.min(255, a * 3);
                    if (a2 < 255) {
                        semiCount++;
                    }
                    nonZero++;
                    img.setRGB(x, y, (a2 << 24) | (r2 << 16) | (g2 << 8) | b2);
                    if (x < minX) {
                        minX = x;
                    }
                    if (y < minY) {
                        minY = y;
                    }
                    if (x > maxX) {
                        maxX = x;
                    }
                    if (y > maxY) {
                        maxY = y;
                    }
                }
            }
            ExporterLog.LOG.info("[VoidCap] attempt[{}] semi={} px={} bbox={}x{}",
                    stageName, semiCount, nonZero,
                    Math.max(0, maxX - minX + 1), Math.max(0, maxY - minY + 1));
            if (maxX < minX || maxY < minY) {
                return;
            }
            if (dirtyCorners(img)) {
                ExporterLog.LOG.warn("[VoidCap] attempt[{}] discarded: dirty frame", stageName);
                return;
            }
            int pad = Math.max(2, (maxX - minX) / 40);
            minX = Math.max(0, minX - pad);
            minY = Math.max(0, minY - pad);
            maxX = Math.min(w - 1, maxX + pad);
            maxY = Math.min(h - 1, maxY + pad);
            int score = (semiCount > 0 ? 500_000_000 : 0) + nonZero;
            if (score > bestScore) {
                bestScore = score;
                bestImg = img.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1);
                bestSemi = semiCount;
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] attempt[{}] failed: {}", stageName, t.toString());
        }
    }

    /** 四角只要有像素不透明，就说明背景被整屏内容（天空/云/雾）覆盖了。 */
    private static boolean dirtyCorners(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int[][] corners = {{0, 0}, {w - 1, 0}, {0, h - 1}, {w - 1, h - 1}};
        for (int[] c : corners) {
            if ((img.getRGB(c[0], c[1]) >>> 24) != 0) {
                return true;
            }
        }
        return false;
    }

    /** 选定最佳候选图，结束本次捕获。 */
    private void commit() {
        phase = Phase.DONE;
        if (bestImg == null) {
            ExporterLog.LOG.warn("[VoidCap] no usable frame for {}", current == null ? null : current.id);
            fail(current, "empty frame");
            return;
        }
        hiRes = bestImg;
        bestImg = null;
        ExporterLog.LOG.info("[VoidCap] captured {} bbox={}x{} semi={}",
                current == null ? null : current.id,
                hiRes.getWidth(), hiRes.getHeight(), bestSemi);
        discardSpawned();
    }

    /** 把裁剪后的高清图按等比缩放放进 size×size 透明画布（四周留 6% 边距）。 */
    private synchronized BufferedImage scaleTo(int size) {
        BufferedImage src = hiRes;
        if (src == null || size <= 0) {
            return null;
        }
        double margin = size * 0.06D;
        double box = size - margin * 2.0D;
        double scale = Math.min(box / src.getWidth(), box / src.getHeight());
        int dw = Math.max(1, (int) Math.round(src.getWidth() * scale));
        int dh = Math.max(1, (int) Math.round(src.getHeight() * scale));
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, (size - dw) / 2, (size - dh) / 2, dw, dh, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    // ==================== 场景清理 / 保活 ====================

    /** 按原版召唤流程生成目标实体，并套上通用保活处理。 */
    private Entity spawnTarget(WorldServer level, EntityPlayerMP owner) {
        Target target = current;
        if (target == null || target.entityClass == null) {
            return null;
        }
        Entity e;
        try {
            e = EntityList.newEntity(target.entityClass, level);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {} ({})", target.id, t.toString());
            return null;
        }
        if (e == null) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {}", target.id);
            return null;
        }
        // 1.12.2 的 EntityFallingBlock(World) 构造器不初始化方块状态，加入世界后
        // 服务端同步 spawn 数据时会调用 Block.getMetaFromState(null) 直接 NPE。
        // 模组子类同样受影响且 tick 会读父类字段，所以不能只判断精确类。
        e = fixFallingBlockState(level, e);
        e.setLocationAndAngles(SPAWN.x, SPAWN.y, SPAWN.z, 0.0F, 0.0F);
        // 补上原版召唤流程里的 onInitialSpawn：很多模组实体在它里面初始化
        // 生命数/变体等状态，不调用的话实体带着默认 0 值出场，第一个 tick 就自杀。
        if (e instanceof EntityLiving) {
            EntityLiving living = (EntityLiving) e;
            try {
                living.onInitialSpawn(level.getDifficultyForLocation(new BlockPos(e)), null);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] onInitialSpawn failed: {}", t.toString());
            }
        }
        protectTarget(e, owner);
        // 模组实体的无参构造器可能留下必填字段为空，一进世界 tick 就 NPE。
        // 先 try/catch 预 tick 一次，异常则放弃虚空拍照，交给离屏渲染兜底。
        try {
            e.onUpdate();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] pre-tick failed: {} ({})", target.id, t.toString());
            return null;
        }
        // FML 会用实体 NBT 生成跨端 spawn 消息，写入即抛异常会导致消息截断。
        try {
            e.writeToNBT(new net.minecraft.nbt.NBTTagCompound());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] NBT probe failed: {} ({})", target.id, t.toString());
            return null;
        }
        e.setLocationAndAngles(SPAWN.x, SPAWN.y, SPAWN.z, 0.0F, 0.0F);
        if (!level.spawnEntity(e)) {
            ExporterLog.LOG.warn("[VoidCap] spawnEntity refused: {}", target.id);
            return null;
        }
        spawnedId = e.getUniqueID();
        return e;
    }

    /**
     * 抓拍期间让目标实体活着、不动、不消失、不带伤害效果。
     * 全部基于原版通用机制（EntityLiving / EntityLivingBase），不针对任何模组。
     */
    /**
     * 下落方块实体的方块状态在无参构造器里是空的，模组子类也一样。
     * 直接写父类字段，保留子类类型；反射失败时对原版类用带状态的构造器重建兜底。
     */
    private static Entity fixFallingBlockState(WorldServer level, Entity e) {
        if (!(e instanceof EntityFallingBlock)) {
            return e;
        }
        EntityFallingBlock fb = (EntityFallingBlock) e;
        if (fb.getBlock() != null) {
            return e;
        }
        for (String name : new String[]{"fallTile", "field_175132_d"}) {
            try {
                java.lang.reflect.Field f = EntityFallingBlock.class.getDeclaredField(name);
                f.setAccessible(true);
                f.set(fb, Blocks.SAND.getDefaultState());
                return e;
            } catch (Throwable ignored) {
            }
        }
        if (e.getClass() == EntityFallingBlock.class) {
            return new EntityFallingBlock(level, SPAWN.x, SPAWN.y, SPAWN.z,
                    Blocks.SAND.getDefaultState());
        }
        return e;
    }

    private void protectTarget(Entity e, EntityPlayerMP owner) {
        e.setNoGravity(true);
        e.setPositionAndRotation(e.posX, e.posY, e.posZ, e.rotationYaw, e.rotationPitch);
        e.motionX = 0.0D;
        e.motionY = 0.0D;
        e.motionZ = 0.0D;
        e.setEntityInvulnerable(true);
        e.extinguish();
        e.setFire(0);
        if (e instanceof EntityLiving) {
            EntityLiving living = (EntityLiving) e;
            living.setNoAI(true);
            living.enablePersistence();
            living.setAttackTarget(null);
        }
        if (e instanceof EntityMob) {
            ((EntityMob) e).setNoAI(true);
            ((EntityMob) e).setAttackTarget(null);
        }
        if (e instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) e;
            living.clearActivePotions();
            living.setHealth(living.getMaxHealth());
        }
    }

    /** 目标实体若在抓拍前就死了/消失了，立即补一只；超过上限则判定失败回退离屏。 */
    private void ensureTargetAlive(WorldServer level, EntityPlayerMP owner) {
        UUID id = spawnedId;
        Entity target = id == null ? null : level.getEntityFromUuid(id);
        if (target != null && !target.isDead && target.isEntityAlive()) {
            protectTarget(target, owner);
            return;
        }
        if (respawns >= MAX_RESPAWNS) {
            fail(current, "target keeps dying");
            return;
        }
        respawns++;
        ExporterLog.LOG.warn("[VoidCap] target vanished, respawn #{} ({})",
                respawns, current == null ? null : current.id);
        spawnTarget(level, owner);
    }

    /**
     * 清掉虚空维度里除目标实体（含其乘客）和玩家以外的所有实体。
     * 实体出场时可能召唤仆从、生成区域效果云或闪电，这些都会进入画面污染图标。
     */
    private void clearStrayEntities(WorldServer level) {
        UUID targetId = spawnedId;
        List<Entity> extras = new ArrayList<>();
        for (Entity e : new ArrayList<>(level.loadedEntityList)) {
            if (e instanceof EntityPlayerMP) {
                continue;
            }
            if (targetId != null && (targetId.equals(e.getUniqueID())
                    || targetId.equals(rootVehicle(e).getUniqueID()))) {
                continue;
            }
            extras.add(e);
        }
        for (Entity e : extras) {
            e.setDead();
        }
        if (!extras.isEmpty()) {
            ExporterLog.LOG.info("[VoidCap] cleared {} stray entities", extras.size());
        }
    }

    private static Entity rootVehicle(Entity e) {
        Entity root = e;
        while (root.getRidingEntity() != null) {
            root = root.getRidingEntity();
        }
        return root;
    }

    private void scheduleCleanVoidEntities() {
        Minecraft mc = Minecraft.getMinecraft();
        MinecraftServer server = mc.getIntegratedServer();
        if (server == null) {
            return;
        }
        server.addScheduledTask(() -> {
            WorldServer level = VoidDimension.world(server);
            if (level == null) {
                return;
            }
            clearStrayEntities(level);
            if (spawnedId == null) {
                return;
            }
            EntityPlayerMP sp = camPlayerId == null ? null
                    : server.getPlayerList().getPlayerByUUID(camPlayerId);
            ensureTargetAlive(level, sp);
        });
    }

    /** 导出结束：把虚空维度里残留的临时实体全部清掉。 */
    private void scheduleClearVoidScene() {
        Minecraft mc = Minecraft.getMinecraft();
        MinecraftServer server = mc.getIntegratedServer();
        if (server == null) {
            return;
        }
        server.addScheduledTask(() -> {
            WorldServer level = VoidDimension.world(server);
            if (level == null) {
                return;
            }
            List<Entity> extras = new ArrayList<>();
            for (Entity e : new ArrayList<>(level.loadedEntityList)) {
                if (!(e instanceof EntityPlayerMP)) {
                    extras.add(e);
                }
            }
            for (Entity e : extras) {
                e.setDead();
            }
        });
    }

    /** 清客户端粒子和闪电天光闪烁，避免污染抓拍画面。 */
    private void clearClientPollution() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null) {
            return;
        }
        try {
            mc.effectRenderer.clearEffects(mc.world);
            mc.world.setLastLightningBolt(0);
        } catch (Throwable ignored) {
        }
    }

    private void discardSpawned() {
        UUID id = spawnedId;
        spawnedId = null;
        Minecraft mc = Minecraft.getMinecraft();
        MinecraftServer server = mc.getIntegratedServer();
        if (id == null || server == null) {
            return;
        }
        server.addScheduledTask(() -> {
            try {
                WorldServer level = VoidDimension.world(server);
                if (level == null) {
                    return;
                }
                Entity e = level.getEntityFromUuid(id);
                if (e != null) {
                    e.setDead();
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private void restorePlayer() {
        if (!playerSaved && !abilitiesSaved) {
            return;
        }
        playerSaved = false;
        boolean restoreAbilities = abilitiesSaved;
        boolean mayFly = prevMayFly;
        boolean flying = prevFlying;
        abilitiesSaved = false;
        final Minecraft mc = Minecraft.getMinecraft();
        final MinecraftServer server = mc.getIntegratedServer();
        if (server == null || mc.player == null) {
            return;
        }
        final Vec3d pos = playerPos;
        final float yaw = playerYaw;
        final float pitch = playerPitch;
        final int dim = playerDim;
        final UUID playerId = mc.player.getUniqueID();
        server.addScheduledTask(() -> {
            try {
                EntityPlayerMP sp = server.getPlayerList().getPlayerByUUID(playerId);
                if (sp == null) {
                    return;
                }
                if (sp.dimension != dim) {
                    sp.mcServer.getPlayerList()
                            .transferPlayerToDimension(sp, dim, new FixedTeleporter(pos.x, pos.y, pos.z, yaw, pitch));
                }
                sp.setNoGravity(false);
                sp.connection.setPlayerLocation(pos.x, pos.y, pos.z, yaw, pitch);
                if (restoreAbilities) {
                    sp.capabilities.allowFlying = mayFly;
                    sp.capabilities.isFlying = flying;
                    sp.sendPlayerAbilities();
                }
                ExporterLog.LOG.info("[VoidCap] player restored");
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] restore failed: {}", t.toString());
            }
        });
    }

    /** 把实体精确放到目标点；changeDimension 完成后再由调用方同步一次位置。 */
    private static final class FixedTeleporter implements ITeleporter {
        private final double x;
        private final double y;
        private final double z;
        private final float yaw;
        private final float pitch;

        private FixedTeleporter(double x, double y, double z, float yaw, float pitch) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        @Override
        public void placeEntity(World world, Entity entity, float rotationYaw) {
            entity.setLocationAndAngles(x, y, z, yaw, pitch);
            entity.motionX = 0.0D;
            entity.motionY = 0.0D;
            entity.motionZ = 0.0D;
            entity.fallDistance = 0.0F;
            if (entity instanceof EntityPlayerMP) {
                ((EntityPlayerMP) entity).connection.setPlayerLocation(x, y, z, yaw, pitch);
            }
        }
    }
}
