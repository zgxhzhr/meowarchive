package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.world.VoidDimension;
import io.github.zgxhzhr.meowarchive.exporter.world.VoidTeleporter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityCreature;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityFallingBlock;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.network.play.server.S39PacketPlayerAbilities;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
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
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 虚空实体拍照：把目标实体真正生成在自建虚空维度的固定机位前，
 * 由游戏世界渲染管线绘制，然后在 RenderWorldLastEvent 里读回帧缓冲。
 *
 * <p>逐帧状态机：
 * <pre>
 * IDLE/DONE --poll--> 生成实体+摆好机位 --WAIT_SYNC(3 tick)--> READY
 * READY --RenderWorldLast(清屏+重绘实体+读像素)--> DONE/FAILED
 * </pre>
 */
public final class VoidEntityCapture implements EntityCapture.Backend {

    public static final VoidEntityCapture INSTANCE = new VoidEntityCapture();

    /** 实体站位（虚空维度内固定点）。 */
    private static final double SPAWN_X = 0.5D;
    private static final double SPAWN_Y = 64.0D;
    private static final double SPAWN_Z = 0.5D;
    /** 相机基准朝向：面向 -Z（实体在正前方）。 */
    private static final float CAM_YAW = 180.0F;
    /** 水平偏角：绕实体转一点，避免完全正对，侧面细节更清楚。 */
    private static final double CAM_YAW_OFFSET_DEG = 25.0D;
    /** 俯视角度：镜头抬高一点，能看到顶面细节。 */
    private static final double CAM_ELEVATION_DEG = 15.0D;
    /** 首次进入维度的等待 tick 数（等维度切换+区块）。 */
    private static final int WAIT_DIMENSION = 30;
    /** 后续实体的等待 tick 数（等实体同步）。 */
    private static final int WAIT_ENTITY = 3;
    /** 捕获超时（tick），超时后放弃并回退离屏渲染。 */
    private static final int FAILSAFE = 60;
    /** 目标实体出场即死时，最多重新召唤的次数。 */
    private static final int MAX_RESPAWNS = 8;

    private enum Phase { IDLE, WAIT_SYNC, READY, DONE, FAILED }

    /** 服务端任务队列：1.7.10/1.8.9 的 MinecraftServer 没有统一调度 API。 */
    private static final Queue<Runnable> SERVER_TASKS = new ConcurrentLinkedQueue<>();

    private volatile Phase phase = Phase.IDLE;
    private volatile Class<? extends Entity> current;
    private Class<? extends Entity> failedFor;
    private int ticksLeft;
    private int failsafe;
    private volatile UUID spawnedId;
    private volatile int spawnedEntityId = -1;
    /** 抓拍所用玩家：认主类实体需要它当主人，否则会自毁。 */
    private volatile UUID camPlayerId;
    private int respawns;
    private int cleanCooldown;
    /** 每次 begin 自增；reset 后旧的服务端任务据此失效。 */
    private volatile int session;

    private BufferedImage hiRes;
    private final Map<Integer, BufferedImage> cache = new HashMap<>();

    /** 是否已经切到虚空维度并把玩家机位摆好。 */
    private boolean sceneReady;

    /** 机位（脚底坐标）与俯仰，供重新传送时复用。 */
    private volatile double camX;
    private volatile double camY;
    private volatile double camZ;
    private volatile float camPitch;
    private volatile float camYaw = CAM_YAW;
    private int reteleports;

    /** 玩家原始状态，用于 reset() 还原。 */
    private boolean playerSaved;
    private double playerX;
    private double playerY;
    private double playerZ;
    private float playerYaw;
    private float playerPitch;
    private int playerDim;
    private boolean abilitiesSaved;
    private boolean prevMayFly;
    private boolean prevFlying;
    private int prevThirdPersonView = -1;
    /** 拍照期间临时关掉的 F3+B 碰撞箱开关，null 表示未改动。 */
    private Boolean prevHitboxes;

    private VoidEntityCapture() {
    }

    // ==================== Backend ====================

    @Override
    public synchronized BufferedImage poll(Class<? extends Entity> type, int size) {
        switch (phase) {
            case DONE:
                if (Objects.equals(current, type) && hiRes != null) {
                    return cache.computeIfAbsent(size, this::scaleTo);
                }
                begin(type);
                return null;
            case FAILED:
                if (Objects.equals(failedFor, type)) {
                    return null;
                }
                begin(type);
                return null;
            case IDLE:
                begin(type);
                return null;
            default:
                return null;
        }
    }

    @Override
    public synchronized boolean isPending() {
        return phase == Phase.WAIT_SYNC || phase == Phase.READY;
    }

    @Override
    public synchronized boolean isFailed(Class<? extends Entity> type) {
        return phase == Phase.FAILED && Objects.equals(failedFor, type);
    }

    @Override
    public synchronized void reset() {
        session++;
        discardSpawned();
        clearSceneNow();
        restorePlayer();
        restoreHitboxes();
        sceneReady = false;
        phase = Phase.IDLE;
        current = null;
        failedFor = null;
        hiRes = null;
        cache.clear();
        if (prevThirdPersonView >= 0) {
            Minecraft.getMinecraft().gameSettings.thirdPersonView = prevThirdPersonView;
            prevThirdPersonView = -1;
        }
    }

    // ==================== 启动一次捕获 ====================

    private void begin(Class<? extends Entity> type) {
        Minecraft mc = Minecraft.getMinecraft();
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || !mc.isSingleplayer() || mc.theWorld == null || mc.thePlayer == null) {
            fail(type, "no integrated server/level/player");
            return;
        }
        if (VoidDimension.id() < 0) {
            fail(type, "void dimension missing");
            return;
        }
        // 渲染器探针：部分模组实体（如 LOTR 投掷长矛）只有被正确投掷/放置后才有完整状态，
        // 直接放进世界渲染会在客户端渲染阶段 NPE 崩游戏。离屏渲染会吞异常，借它试渲染一次，
        // 吞到异常就放弃虚空拍照，回退到离屏路径。
        EntityIconRenderer.clearLastError();
        try {
            EntityIconRenderer.render(type, 32);
        } finally {
            EntityIconRenderer.resetTessellator();
        }
        Throwable probeError = EntityIconRenderer.getLastError();
        if (probeError != null) {
            fail(type, "renderer probe failed: " + probeError);
            return;
        }

        current = type;
        hiRes = null;
        cache.clear();
        suppressHitboxes();
        failsafe = 0;
        reteleports = 0;
        respawns = 0;
        cleanCooldown = 0;
        ticksLeft = sceneReady ? WAIT_ENTITY : WAIT_DIMENSION;
        phase = Phase.WAIT_SYNC;

        if (prevThirdPersonView < 0) {
            prevThirdPersonView = mc.gameSettings.thirdPersonView;
            mc.gameSettings.thirdPersonView = 0;
        }

        final UUID playerId = mc.thePlayer.getUniqueID();
        final int token = ++session;
        camPlayerId = playerId;
        final boolean needTeleport = !sceneReady;
        submitServer(() -> {
            if (token != session) {
                return;
            }
            try {
                WorldServer level = VoidDimension.world(server);
                if (level == null) {
                    fail(current, "void world unavailable");
                    return;
                }
                EntityPlayerMP sp = findPlayer(server, playerId);
                if (sp == null) {
                    fail(current, "player not found");
                    return;
                }
                level.getWorldInfo().setRaining(false);
                level.getWorldInfo().setThundering(false);
                level.getWorldInfo().setRainTime(0);
                level.getWorldInfo().setThunderTime(0);
                // 固定白天：部分渲染器会按世界光照自己重设 lightmap，夜间会压黑实体
                level.setWorldTime(6000L);

                Entity e = spawnTarget(level, sp);
                if (e == null) {
                    fail(current, "spawn failed");
                    return;
                }
                clearStrayEntities(level, spawnedId);

                if (needTeleport && !playerSaved) {
                    playerSaved = true;
                    playerX = sp.posX;
                    playerY = sp.posY;
                    playerZ = sp.posZ;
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

                double h = Math.max(0.6D, e.height);
                double wid = Math.max(0.6D, e.width);
                double dist = Math.max(2.4D, Math.max(h, wid) * 1.9D + 0.8D);
                double centerY = SPAWN_Y + h * 0.5D;
                double yawRad = Math.toRadians(CAM_YAW_OFFSET_DEG);
                double eyeY = centerY + dist * Math.tan(Math.toRadians(CAM_ELEVATION_DEG));
                double feetY = eyeY - sp.getEyeHeight();
                camX = SPAWN_X + dist * Math.sin(yawRad);
                camZ = SPAWN_Z + dist * Math.cos(yawRad);
                camY = feetY;
                camPitch = (float) CAM_ELEVATION_DEG;
                camYaw = (float) (CAM_YAW - CAM_YAW_OFFSET_DEG);

                if (needTeleport || sp.dimension != VoidDimension.id()) {
                    if (sp.dimension != VoidDimension.id()) {
                        server.getConfigurationManager().transferPlayerToDimension(
                                sp, VoidDimension.id(), new VoidTeleporter(level));
                    }
                    sp.capabilities.allowFlying = true;
                    sp.capabilities.isFlying = true;
                    sp.playerNetServerHandler.sendPacket(new S39PacketPlayerAbilities(sp.capabilities));
                }
                movePlayer(sp, level);
                ExporterLog.LOG.info("[VoidCap] camera h={} dist={} eyeY={} yaw={} pitch={}",
                        h, dist, eyeY, camYaw, camPitch);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] spawn runnable failed: {}", t.toString());
                fail(current, "server error: " + t);
            }
        });
        ExporterLog.LOG.info("[VoidCap] begin {} wait={}", type, ticksLeft);
    }

    /**
     * 关掉 F3+B 的碰撞箱：虚空拍照读的是主帧缓冲，碰撞箱线框会被当成实体像素导出，
     * 空实体也会因此被判定为“有图标”。
     */
    private void suppressHitboxes() {
        if (prevHitboxes != null) {
            return;
        }
        prevHitboxes = RenderManager.debugBoundingBox;
        if (prevHitboxes) {
            RenderManager.debugBoundingBox = false;
            ExporterLog.LOG.info("[VoidCap] hitboxes disabled during capture");
        }
    }

    private void restoreHitboxes() {
        Boolean prev = prevHitboxes;
        prevHitboxes = null;
        if (prev != null && prev) {
            RenderManager.debugBoundingBox = true;
        }
    }

    private synchronized void fail(Class<? extends Entity> type, String reason) {
        ExporterLog.LOG.warn("[VoidCap] give up {}: {}", type, reason);
        phase = Phase.FAILED;
        failedFor = type;
        discardSpawned();
    }

    // ==================== 客户端 tick ====================

    public synchronized void onClientTick() {
        Minecraft mc = Minecraft.getMinecraft();
        pinClientTarget(mc);
        if (phase == Phase.READY) {
            if (++failsafe > FAILSAFE) {
                fail(current, "render timeout");
            }
            return;
        }
        if (phase != Phase.WAIT_SYNC) {
            return;
        }
        if (mc.theWorld == null || mc.thePlayer == null) {
            fail(current, "client world/player missing");
            return;
        }
        clearClientPollution(mc);
        if (++cleanCooldown % 2 == 0) {
            final int token = session;
            submitServer(() -> {
                if (token != session) {
                    return;
                }
                WorldServer level = VoidDimension.world(MinecraftServer.getServer());
                if (level == null) {
                    return;
                }
                clearStrayEntities(level, spawnedId);
                if (spawnedId == null) {
                    return;
                }
                EntityPlayerMP sp = camPlayerId == null ? null
                        : findPlayer(MinecraftServer.getServer(), camPlayerId);
                ensureTargetAlive(level, sp);
            });
        }
        if (++failsafe > FAILSAFE) {
            fail(current, "timeout");
            return;
        }
        if (ticksLeft <= 0) {
            return;
        }
        ticksLeft--;
        if (ticksLeft != 0) {
            return;
        }
        if (mc.theWorld.provider.dimensionId != VoidDimension.id()) {
            fail(current, "not in void dimension: " + mc.theWorld.provider.dimensionId);
            return;
        }
        double dx = mc.thePlayer.posX - camX;
        double dy = mc.thePlayer.posY - camY;
        double dz = mc.thePlayer.posZ - camZ;
        if (dx * dx + dy * dy + dz * dz > 4.0D) {
            if (reteleports < 3) {
                reteleports++;
                ticksLeft = WAIT_ENTITY + 2;
                teleportCamera();
                return;
            }
            ExporterLog.LOG.warn("[VoidCap] camera still drifted, capture anyway");
        }
        phase = Phase.READY;
        ExporterLog.LOG.info("[VoidCap] ready to capture {}", current);
    }

    private void teleportCamera() {
        final int token = session;
        final double x = camX;
        final double y = camY;
        final double z = camZ;
        final float yaw = camYaw;
        final float pitch = camPitch;
        final UUID id = camPlayerId;
        submitServer(() -> {
            if (token != session) {
                return;
            }
            try {
                MinecraftServer server = MinecraftServer.getServer();
                EntityPlayerMP sp = id == null ? null : findPlayer(server, id);
                WorldServer level = VoidDimension.world(server);
                if (sp == null || level == null) {
                    return;
                }
                sp.capabilities.allowFlying = true;
                sp.capabilities.isFlying = true;
                sp.playerNetServerHandler.sendPacket(new S39PacketPlayerAbilities(sp.capabilities));
                sp.playerNetServerHandler.setPlayerLocation(x, y, z, yaw, pitch);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] re-teleport failed: {}", t.toString());
            }
        });
    }

    // ==================== 世界渲染阶段 ====================

    /** 由 RenderWorldLastEvent 转发；此时主帧缓冲仍是世界渲染结果。 */
    public void onRenderWorldLast(float partialTicks) {
        if (phase != Phase.READY) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.theWorld.provider.dimensionId != VoidDimension.id()) {
            return;
        }
        // 保证客户端世界光照也按白天计算，避免渲染器自行取样时把实体压黑
        mc.theWorld.setWorldTime(6000L);
        // 渲染前再拉回一次：客户端实体每 tick 都会自行下落，不拉会拍在偏低的位置
        pinClientTarget(mc);
        Entity target = findClientEntity(mc.theWorld, spawnedEntityId);
        if (target == null) {
            return;
        }
        BufferedImage shot = renderAndRead(mc, target, partialTicks);
        if (shot == null) {
            ExporterLog.LOG.warn("[VoidCap] empty/dirty frame for {}", current);
            return;
        }
        commit(shot);
    }

    /**
     * 1.7.10 没有 NoGravity 标记：客户端实体同样每 tick 受重力影响，
     * 会从固定机位往下掉，渲染插值出来的位置也跟着下沉。
     * 这里在客户端把目标坐标/插值坐标/速度一起拉回站位，保证拍到的位置固定。
     */
    private void pinClientTarget(Minecraft mc) {
        if (spawnedEntityId < 0 || mc == null || mc.theWorld == null) {
            return;
        }
        if (mc.theWorld.provider.dimensionId != VoidDimension.id()) {
            return;
        }
        Entity target = findClientEntity(mc.theWorld, spawnedEntityId);
        if (target == null) {
            return;
        }
        target.setPosition(SPAWN_X, SPAWN_Y, SPAWN_Z);
        target.prevPosX = SPAWN_X;
        target.prevPosY = SPAWN_Y;
        target.prevPosZ = SPAWN_Z;
        target.lastTickPosX = SPAWN_X;
        target.lastTickPosY = SPAWN_Y;
        target.lastTickPosZ = SPAWN_Z;
        target.motionX = 0.0D;
        target.motionY = 0.0D;
        target.motionZ = 0.0D;
        target.fallDistance = 0.0F;
    }

    private BufferedImage renderAndRead(Minecraft mc, Entity target, float partialTicks) {
        double ex = target.lastTickPosX + (target.posX - target.lastTickPosX) * partialTicks;
        double ey = target.lastTickPosY + (target.posY - target.lastTickPosY) * partialTicks;
        double ez = target.lastTickPosZ + (target.posZ - target.lastTickPosZ) * partialTicks;
        float bodyYaw = target.prevRotationYaw + (target.rotationYaw - target.prevRotationYaw) * partialTicks;

        // 世界渲染阶段可能残留未提交的 Tessellator 批次：丢弃，避免它们在本帧缓冲里回放。
        EntityIconRenderer.resetTessellator();
        // 清掉准星拾取结果：方块/实体选中框会在实体之后绘制，混进帧里。
        mc.objectMouseOver = null;

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glDepthMask(true);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.1F);
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            // 只保留实体本身：透明黑背景 + 清空深度，随后按原机位重绘目标
            GL11.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);

            mc.entityRenderer.enableLightmap(partialTicks);
            OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 240.0F, 240.0F);
            try {
                RenderHelper.enableStandardItemLighting();
                try {
                    GL11.glPushMatrix();
                    try {
                        GL11.glTranslated(ex - RenderManager.renderPosX, ey - RenderManager.renderPosY,
                                ez - RenderManager.renderPosZ);
                        Render renderer = RenderManager.instance.getEntityRenderObject(target);
                        if (renderer != null) {
                            renderer.doRender(target, 0.0D, 0.0D, 0.0D, bodyYaw, partialTicks);
                        }
                    } finally {
                        GL11.glPopMatrix();
                    }
                } finally {
                    RenderHelper.disableStandardItemLighting();
                }
            } finally {
                mc.entityRenderer.disableLightmap(partialTicks);
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] render failed: {}", t.toString());
            return null;
        } finally {
            // 渲染器异常时会停在绘制状态，必须复位，否则后续渲染抛 Already tesselating。
            EntityIconRenderer.resetTessellator();
            GL11.glPopAttrib();
        }
        return readFrame(mc);
    }

    private BufferedImage readFrame(Minecraft mc) {
        int w = mc.displayWidth;
        int h = mc.displayHeight;
        if (w <= 0 || h <= 0) {
            return null;
        }
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);

        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int minX = w;
        int minY = h;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < h; y++) {
            int srcRow = (h - 1 - y) * w * 4;
            for (int x = 0; x < w; x++) {
                int i = srcRow + x * 4;
                int r = buf.get(i) & 0xFF;
                int g = buf.get(i + 1) & 0xFF;
                int b = buf.get(i + 2) & 0xFF;
                int a = buf.get(i + 3) & 0xFF;
                if (a == 0) {
                    continue;
                }
                // 颜色已被 alpha 预乘，先反预乘再把低 alpha 提亮
                int r2 = Math.min(255, (r * 255 + a / 2) / a);
                int g2 = Math.min(255, (g * 255 + a / 2) / a);
                int b2 = Math.min(255, (b * 255 + a / 2) / a);
                int a2 = a >= 244 ? 255 : Math.min(255, a * 3);
                img.setRGB(x, y, (a2 << 24) | (r2 << 16) | (g2 << 8) | b2);
                if (x < minX) minX = x;
                if (y < minY) minY = y;
                if (x > maxX) maxX = x;
                if (y > maxY) maxY = y;
            }
        }
        if (maxX < minX || maxY < minY) {
            return null;
        }
        if (dirtyCorners(img)) {
            return null;
        }
        int pad = Math.max(2, (maxX - minX) / 40);
        minX = Math.max(0, minX - pad);
        minY = Math.max(0, minY - pad);
        maxX = Math.min(w - 1, maxX + pad);
        maxY = Math.min(h - 1, maxY + pad);
        return img.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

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

    private synchronized void commit(BufferedImage shot) {
        hiRes = shot;
        cache.clear();
        phase = Phase.DONE;
        ExporterLog.LOG.info("[VoidCap] captured {} bbox={}x{}", current,
                shot.getWidth(), shot.getHeight());
        discardSpawned();
    }

    /** 把裁剪后的高清图按等比缩放放进 size×size 透明画布（四周留 6% 边距）。 */
    private BufferedImage scaleTo(int size) {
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

    // ==================== 场景清洁 / 保活 ====================

    private Entity spawnTarget(WorldServer level, EntityPlayerMP owner) {
        Class<? extends Entity> type = current;
        if (type == null) {
            return null;
        }
        Entity e;
        try {
            e = type.getConstructor(World.class).newInstance(level);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {} ({})", type, t.toString());
            return null;
        }
        if (e == null) {
            return null;
        }
        // 1.7.10 的 EntityFallingBlock(World) 不初始化方块状态；模组子类（如 LOTR 的
        // FallingFireJar）同样受影响，而它们的 tick 会直接读父类字段，所以不能只判断精确类。
        e = fixFallingBlockState(level, e);
        e.setLocationAndAngles(SPAWN_X, SPAWN_Y, SPAWN_Z, 0.0F, 0.0F);
        e.prevPosX = e.posX;
        e.prevPosY = e.posY;
        e.prevPosZ = e.posZ;
        e.lastTickPosX = e.posX;
        e.lastTickPosY = e.posY;
        e.lastTickPosZ = e.posZ;
        // 补上空维度不会自动走的原版召唤流程：模组实体常在 onSpawnWithEgg 里初始化
        // 生命数/变体等状态，不调用会以默认 0 值出场并立刻自毁。
        if (e instanceof EntityLiving) {
            try {
                ((EntityLiving) e).onSpawnWithEgg(null);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] onSpawnWithEgg failed: {}", t.toString());
            }
        }
        protectTarget(e, owner);
        // 有些模组实体的无参构造器会留下必填字段（如投掷物的物品栈）为空，
        // 一进世界 tick 就 NPE。先 try/catch 预 tick 一次，抛异常就放弃虚空拍照，
        // 交给离屏渲染兜底，避免把服务端/客户端线程带崩。
        try {
            e.onUpdate();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] pre-tick failed: {} ({})", type, t.toString());
            return null;
        }
        // FML 会用实体 NBT 生成跨端 spawn 消息。若实体 NBT 写入即抛异常
        //（如 LOTR 的 TraderRespawn 写空字符串），消息会被截断，客户端解包崩溃断线。
        // 先序列化一次，失败就不进虚空世界，交给离屏渲染兜底。
        try {
            e.writeToNBT(new net.minecraft.nbt.NBTTagCompound());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] NBT probe failed: {} ({})", type, t.toString());
            return null;
        }
        e.setLocationAndAngles(SPAWN_X, SPAWN_Y, SPAWN_Z, 0.0F, 0.0F);
        // World.spawnEntityInWorld 只在目标点所在区块已进入 ChunkProviderServer 缓存时才允许生成。
        // 虚空维度没有玩家常驻区块加载，必须先显式加载区块，否则任何实体都会被拒绝。
        ensureChunkLoaded(level, SPAWN_X, SPAWN_Z);
        if (!level.spawnEntityInWorld(e)) {
            ExporterLog.LOG.warn("[VoidCap] spawnEntityInWorld refused: {}", type);
            return null;
        }
        spawnedId = e.getUniqueID();
        spawnedEntityId = e.getEntityId();
        return e;
    }

    /** 抓拍期间让目标实体活着、不动、不消失、不带伤害效果（只用原版通用机制）。 */
    private void protectTarget(Entity e, EntityPlayerMP owner) {
        e.setPosition(SPAWN_X, SPAWN_Y, SPAWN_Z);
        e.prevPosX = e.posX;
        e.prevPosY = e.posY;
        e.prevPosZ = e.posZ;
        e.motionX = 0.0D;
        e.motionY = 0.0D;
        e.motionZ = 0.0D;
        e.fallDistance = 0.0F;
        e.noClip = true;
        setInvulnerable(e);
        e.extinguish();
        e.setFire(0);
        if (e instanceof EntityLiving) {
            EntityLiving living = (EntityLiving) e;
            living.func_110163_bv();
            living.setRevengeTarget(null);
            // 1.7.10 没有 NoAI 标记：清空 AI 任务表，效果等价
            if (living.tasks != null) {
                living.tasks.taskEntries.clear();
            }
            if (living.targetTasks != null) {
                living.targetTasks.taskEntries.clear();
            }
            living.setHealth(living.getMaxHealth());
            living.clearActivePotions();
            living.rotationYaw = 0.0F;
            living.prevRotationYaw = 0.0F;
            living.rotationPitch = 0.0F;
            living.prevRotationPitch = 0.0F;
            living.rotationYawHead = 0.0F;
            living.prevRotationYawHead = 0.0F;
            living.renderYawOffset = 0.0F;
            living.prevRenderYawOffset = 0.0F;
        }
        if (e instanceof EntityCreature) {
            ((EntityCreature) e).setAttackTarget(null);
        }
        if (e instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) e;
            living.clearActivePotions();
            living.setHealth(living.getMaxHealth());
        }
    }

    /** 老版本 Entity 没有 setInvulnerable，直接改字段。 */
    private static void setInvulnerable(Entity e) {
        try {
            java.lang.reflect.Field f = Entity.class.getDeclaredField("invulnerable");
            f.setAccessible(true);
            f.setBoolean(e, true);
        } catch (Throwable ignored) {
        }
    }

    private void ensureTargetAlive(WorldServer level, EntityPlayerMP owner) {
        Entity target = findServerEntity(level, spawnedEntityId);
        if (target != null && !target.isDead) {
            protectTarget(target, owner);
            return;
        }
        if (respawns >= MAX_RESPAWNS) {
            fail(current, "target keeps dying");
            return;
        }
        respawns++;
        ExporterLog.LOG.warn("[VoidCap] target vanished, respawn #{} ({})", respawns, current);
        spawnTarget(level, owner);
    }

    /**
     * 清掉虚空维度里除目标实体（含其乘客）和玩家以外的所有实体。
     * 实体出场时可能召唤仆从、生成区域效果云或闪电，这些都会进入画面污染图标。
     */
    private void clearStrayEntities(WorldServer level, UUID targetId) {
        Entity target = findServerEntity(level, spawnedEntityId);
        Entity targetRoot = target == null ? null : rootVehicle(target);
        List<Entity> extras = new ArrayList<>();
        for (Object obj : new ArrayList<>(level.loadedEntityList)) {
            Entity e = (Entity) obj;
            if (e instanceof EntityPlayer) {
                continue;
            }
            // 保留目标本身、目标的乘客链，以及目标自己骑着的载具
            if (target != null && (e == target || rootVehicle(e) == target
                    || e == targetRoot || rootVehicle(e) == targetRoot)) {
                continue;
            }
            if (target == null && targetId != null && targetId.equals(rootVehicle(e).getUniqueID())) {
                continue;
            }
            extras.add(e);
        }
        for (Entity e : extras) {
            level.removeEntity(e);
        }
        if (!extras.isEmpty()) {
            ExporterLog.LOG.info("[VoidCap] cleared {} stray entities", extras.size());
        }
    }

    private static Entity rootVehicle(Entity e) {
        Entity root = e;
        while (root.ridingEntity != null) {
            root = root.ridingEntity;
        }
        return root;
    }

    /**
     * 下落方块实体的方块状态在无参构造器里是空的，模组子类也一样。
     * 直接写父类字段（1.7.10 是 Block + metadata），保留子类类型；
     * 反射失败时对原版类用带方块参数的构造器重建兜底。
     */
    private static Entity fixFallingBlockState(WorldServer level, Entity e) {
        if (!(e instanceof EntityFallingBlock)) {
            return e;
        }
        EntityFallingBlock fb = (EntityFallingBlock) e;
        if (fb.func_145805_f() != null) {
            return e;
        }
        for (String name : new String[]{"fallTile", "field_145811_e"}) {
            try {
                java.lang.reflect.Field f = EntityFallingBlock.class.getDeclaredField(name);
                f.setAccessible(true);
                f.set(fb, Blocks.sand);
                for (String meta : new String[]{"metadata", "field_145809_g"}) {
                    try {
                        java.lang.reflect.Field m = EntityFallingBlock.class.getDeclaredField(meta);
                        m.setAccessible(true);
                        m.setInt(fb, 0);
                    } catch (Throwable ignored) {
                    }
                }
                return e;
            } catch (Throwable ignored) {
            }
        }
        if (e.getClass() == EntityFallingBlock.class) {
            return new EntityFallingBlock(level, SPAWN_X, SPAWN_Y, SPAWN_Z, Blocks.sand);
        }
        return e;
    }

    /** 让目标坐标所在区块真正进入世界缓存（World.chunkExists 依赖它）。 */
    private static void ensureChunkLoaded(WorldServer level, double x, double z) {
        int chunkX = ((int) Math.floor(x)) >> 4;
        int chunkZ = ((int) Math.floor(z)) >> 4;
        level.getChunkFromChunkCoords(chunkX, chunkZ);
    }

    private static Entity findServerEntity(WorldServer level, int id) {
        if (id < 0) {
            return null;
        }
        for (Object obj : new ArrayList<>(level.loadedEntityList)) {
            Entity e = (Entity) obj;
            if (e.getEntityId() == id) {
                return e;
            }
        }
        return null;
    }

    private static Entity findClientEntity(World world, int id) {
        if (id < 0) {
            return null;
        }
        for (Object obj : new ArrayList<>(world.loadedEntityList)) {
            Entity e = (Entity) obj;
            if (e.getEntityId() == id) {
                return e;
            }
        }
        return null;
    }

    private static EntityPlayerMP findPlayer(MinecraftServer server, UUID id) {
        if (server == null || id == null) {
            return null;
        }
        for (Object obj : server.getConfigurationManager().playerEntityList) {
            EntityPlayerMP p = (EntityPlayerMP) obj;
            if (id.equals(p.getUniqueID())) {
                return p;
            }
        }
        return null;
    }

    /** 导出结束：清空虚空维度里残留的临时实体，并关闭降水。 */
    private void clearSceneNow() {
        final int token = session;
        submitServer(() -> {
            if (token != session) {
                return;
            }
            WorldServer level = VoidDimension.world(MinecraftServer.getServer());
            if (level == null) {
                return;
            }
            List<Entity> extras = new ArrayList<>();
            for (Object obj : new ArrayList<>(level.loadedEntityList)) {
                Entity e = (Entity) obj;
                if (!(e instanceof EntityPlayer)) {
                    extras.add(e);
                }
            }
            for (Entity e : extras) {
                level.removeEntity(e);
            }
            level.getWorldInfo().setRaining(false);
            level.getWorldInfo().setThundering(false);
        });
    }

    private void clearClientPollution(Minecraft mc) {
        try {
            mc.effectRenderer.clearEffects(mc.theWorld);
            if (mc.theWorld.weatherEffects != null) {
                mc.theWorld.weatherEffects.clear();
            }
            mc.theWorld.getWorldInfo().setRaining(false);
            mc.theWorld.getWorldInfo().setThundering(false);
        } catch (Throwable ignored) {
        }
    }

    private void discardSpawned() {
        final UUID id = spawnedId;
        spawnedId = null;
        spawnedEntityId = -1;
        if (id == null) {
            return;
        }
        submitServer(() -> {
            try {
                WorldServer level = VoidDimension.world(MinecraftServer.getServer());
                if (level == null) {
                    return;
                }
                for (Object obj : new ArrayList<>(level.loadedEntityList)) {
                    Entity e = (Entity) obj;
                    if (id.equals(e.getUniqueID())) {
                        level.removeEntity(e);
                        return;
                    }
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private void movePlayer(EntityPlayerMP sp, WorldServer level) {
        sp.capabilities.allowFlying = true;
        sp.capabilities.isFlying = true;
        sp.playerNetServerHandler.sendPacket(new S39PacketPlayerAbilities(sp.capabilities));
        sp.playerNetServerHandler.setPlayerLocation(camX, camY, camZ, camYaw, camPitch);
    }

    private void restorePlayer() {
        if (!playerSaved && !abilitiesSaved) {
            return;
        }
        playerSaved = false;
        final int dim = playerDim;
        final double x = playerX;
        final double y = playerY;
        final double z = playerZ;
        final float yaw = playerYaw;
        final float pitch = playerPitch;
        final boolean restoreAbilities = abilitiesSaved;
        final boolean mayFly = prevMayFly;
        final boolean flying = prevFlying;
        abilitiesSaved = false;
        // 还原任务不做 session 校验：即使紧接着开始下一次导出，也必须先把玩家送回原维度
        submitServer(() -> {
            try {
                MinecraftServer server = MinecraftServer.getServer();
                if (server == null) {
                    return;
                }
                EntityPlayerMP sp = findPlayer(server, camPlayerId);
                if (sp == null) {
                    return;
                }
                WorldServer back = server.worldServerForDimension(dim);
                if (back != null && sp.dimension != dim) {
                    server.getConfigurationManager().transferPlayerToDimension(
                            sp, dim, new VoidTeleporter(back));
                }
                sp.playerNetServerHandler.setPlayerLocation(x, y, z, yaw, pitch);
                if (restoreAbilities) {
                    sp.capabilities.allowFlying = mayFly;
                    sp.capabilities.isFlying = flying;
                    sp.playerNetServerHandler.sendPacket(new S39PacketPlayerAbilities(sp.capabilities));
                }
                ExporterLog.LOG.info("[VoidCap] player restored");
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] restore failed: {}", t.toString());
            }
        });
    }

    // ==================== 服务端任务队列 ====================

    private static void submitServer(Runnable task) {
        SERVER_TASKS.add(task);
    }

    /** 由 ServerTickEvent 转发，在服务端主线程执行排队的任务。 */
    public static void drainServerTasks() {
        for (int i = 0; i < 32; i++) {
            Runnable task = SERVER_TASKS.poll();
            if (task == null) {
                return;
            }
            try {
                task.run();
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] server task failed: {}", t.toString());
            }
        }
    }
}
