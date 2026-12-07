package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.item.EntityFallingBlock;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.potion.PotionEffect;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.dimension.DimensionType;
import net.minecraftforge.common.util.ITeleporter;
import net.minecraftforge.registries.ForgeRegistries;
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
 * <p>1.13.2 的 Forge 只有 {@code RenderWorldLastEvent}：该帧里天空/雾已经画进缓冲，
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

    private static final Vec3d SPAWN = new Vec3d(0.5D, 129.0D, 0.5D);
    private static final float CAM_YAW = 180.0F;
    private static final double CAM_YAW_OFFSET_DEG = 25.0;
    private static final double CAM_ELEVATION_DEG = 15.0;
    private static final int WAIT_DIMENSION = 30;
    private static final int WAIT_ENTITY = 3;
    private static final int FAILSAFE = 60;
    private static final int MAX_RESPAWNS = 8;

    private enum Phase { IDLE, WAIT_SYNC, READY, DONE, FAILED }

    private volatile Phase phase = Phase.IDLE;
    private volatile Target current;
    private Target failedFor;
    private int ticksLeft;
    private int failsafe;
    private volatile UUID spawnedId;
    private volatile UUID camPlayerId;
    private int respawns;
    private int cleanCooldown;
    private BufferedImage hiRes;
    private BufferedImage bestImg;
    private int bestScore = -1;
    private int bestSemi;
    private final Map<Integer, BufferedImage> cache = new HashMap<>();

    private boolean sceneReady;
    private Entity clientTarget;

    private int prevClouds = -1;

    /** 拍照期间需要临时关掉的 F3+B 碰撞箱开关，null 表示未改动。 */
    private Boolean prevHitboxes;

    private volatile Vec3d camPos;
    private volatile float camPitch;
    private volatile float camYaw = CAM_YAW;
    private int reteleports;

    private boolean abilitiesSaved;
    private boolean prevMayFly;
    private boolean prevFlying;

    private boolean playerSaved;
    private Vec3d playerPos = new Vec3d(0.0D, 0.0D, 0.0D);
    private float playerYaw;
    private float playerPitch;
    private DimensionType playerDim;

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
                    return null;
                }
                begin(target);
                return null;
            case IDLE:
                begin(target);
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
        Minecraft mc = Minecraft.getInstance();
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
        EntityType<?> entityType = ForgeRegistries.ENTITIES.getValue(target.id);
        if (entityType == null) {
            fail(target, "entity type missing");
            return;
        }
        // 有些模组实体没有注册客户端渲染器。这类实体一旦被召唤进世界，
        // 原版在实体渲染阶段取 renderer 会得到 null 并抛 NPE，直接崩掉整个客户端。
        // 所以召唤前先检查，缺失就判定失败，交给离屏渲染兜底。
        try {
            Entity probe = entityType.create(mc.world);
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
                    prevMayFly = sp.abilities.allowFlying;
                    prevFlying = sp.abilities.isFlying;
                }
                sceneReady = true;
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
                double feetY = eyeY - sp.getEyeHeight();
                camPos = new Vec3d(camX, feetY, camZ);
                camPitch = pitch;
                camYaw = yaw;
                teleport(sp, VoidDimension.type(), camX, feetY, camZ, yaw, pitch);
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
                Minecraft mc = Minecraft.getInstance();
                if (mc.world == null || mc.world.getDimension().getType() != VoidDimension.type()) {
                    fail(current, "not in void dimension: "
                            + (mc.world == null ? "null" : mc.world.getDimension().getType()));
                    return;
                }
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

    private void refreshClientTarget() {
        Minecraft mc = Minecraft.getInstance();
        Target target = current;
        UUID id = spawnedId;
        if (mc.world == null || target == null) {
            return;
        }
        if (clientTarget != null && clientTarget.isAlive()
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

    private void reteleportCamera() {
        Minecraft mc = Minecraft.getInstance();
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

    private void teleport(EntityPlayerMP sp, DimensionType dimension, double x, double y, double z,
                          float yaw, float pitch) {
        EntityPlayerMP player = sp;
        if (sp.dimension != dimension) {
            // 必须走 PlayerList.changePlayerDimension：它会发送 respawn 包，
            // 客户端才会真正切换维度。直接 changeDimension 只改服务端，
            // 客户端仍留在原世界，导致找不到目标实体、拍照全部失败。
            sp.server.getPlayerList()
                    .changePlayerDimension(sp, dimension, new FixedTeleporter(x, y, z, yaw, pitch));
        }
        player.setNoGravity(true);
        player.motionX = 0.0D;
        player.motionY = 0.0D;
        player.motionZ = 0.0D;
        player.fallDistance = 0.0F;
        player.abilities.allowFlying = true;
        player.abilities.isFlying = true;
        player.sendPlayerAbilities();
        player.connection.setPlayerLocation(x, y, z, yaw, pitch);
    }

    // ==================== 渲染阶段 ====================

    public void onRenderWorldLast(float partialTicks) {
        if (phase != Phase.READY) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        RayTraceResult previousHit = mc.objectMouseOver;
        try {
            Entity target = clientTarget;
            if (target == null || !target.isAlive()) {
                refreshClientTarget();
                target = clientTarget;
            }
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glColorMask(true, true, true, true);
            GL11.glDepthMask(true);
            GlStateManager.clearColor(0.0F, 0.0F, 0.0F, 0.0F);
            GlStateManager.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            // 清掉准星拾取结果：选中框会在这一帧后续绘制，混进读回的像素里
            mc.objectMouseOver = null;
            if (target != null && target.isAlive()) {
                renderTarget(mc, target, partialTicks);
            } else {
                ExporterLog.LOG.warn("[VoidCap] manual re-render skipped (target={})", target);
            }
            attempt("level");
            commit();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] render capture failed: {}", t.toString());
            fail(current, "render failed: " + t);
        } finally {
            // 只在读像素这一帧屏蔽选取框，避免影响其它逻辑读取准星结果
            mc.objectMouseOver = previousHit;
        }
    }

    private void renderTarget(Minecraft mc, Entity target, float partialTicks) {
        RenderManager rm = mc.getRenderManager();
        double x = target.lastTickPosX + (target.posX - target.lastTickPosX) * partialTicks;
        double y = target.lastTickPosY + (target.posY - target.lastTickPosY) * partialTicks;
        double z = target.lastTickPosZ + (target.posZ - target.lastTickPosZ) * partialTicks;
        GlStateManager.pushMatrix();
        GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.enableRescaleNormal();
        GlStateManager.enableDepthTest();
        GlStateManager.depthFunc(GL11.GL_LEQUAL);
        GlStateManager.enableBlend();
        GlStateManager.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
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
            GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            GlStateManager.popMatrix();
        }
    }

    private void suppressClouds() {
        Minecraft mc = Minecraft.getInstance();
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
            Minecraft.getInstance().gameSettings.clouds = prev;
        }
    }

    /**
     * 关掉 F3+B 的碰撞箱：1.13.2 的 RenderManager.renderEntity 会顺带画调试包围盒，
     * 虚空拍照又是在清屏后手动重绘目标实体，线框会被当成实体像素导出，
     * 空实体也会因此被判定为“有图标”。
     */
    private void suppressHitboxes() {
        if (prevHitboxes != null) {
            return;
        }
        RenderManager dispatcher = Minecraft.getInstance().getRenderManager();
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
            Minecraft.getInstance().getRenderManager().setDebugBoundingBox(true);
        }
    }

    private void attempt(String stageName) {
        Minecraft mc = Minecraft.getInstance();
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
                    int r2 = Math.min(255, r * 255 / a);
                    int g2 = Math.min(255, g * 255 / a);
                    int b2 = Math.min(255, b * 255 / a);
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

    private Entity spawnTarget(WorldServer level, EntityPlayerMP owner) {
        Target target = current;
        if (target == null) {
            return null;
        }
        EntityType<?> entityType = ForgeRegistries.ENTITIES.getValue(target.id);
        if (entityType == null) {
            ExporterLog.LOG.warn("[VoidCap] entity type missing: {}", target.id);
            return null;
        }
        Entity e;
        try {
            e = entityType.create(level);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {} ({})", target.id, t.toString());
            return null;
        }
        if (e == null) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {}", target.id);
            return null;
        }
        // 1.13.2 的 EntityFallingBlock(World) 构造器不初始化方块状态，加入世界后
        // 同步 spawn 数据时会因状态为空 NPE；模组子类同样受影响，不能只判断精确类。
        e = fixFallingBlockState(level, e);
        e.setLocationAndAngles(SPAWN.x, SPAWN.y, SPAWN.z, 0.0F, 0.0F);
        // 补上原版召唤流程里的 onInitialSpawn：很多模组实体在它里面初始化
        // 生命数/变体等状态，不调用的话实体带着默认 0 值出场，第一个 tick 就自杀。
        if (e instanceof EntityLiving) {
            EntityLiving living = (EntityLiving) e;
            try {
                living.onInitialSpawn(level.getDifficultyForLocation(new BlockPos(e)), null, null);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] onInitialSpawn failed: {}", t.toString());
            }
        }
        protectTarget(e, owner);
        // 模组实体的无参构造器可能留下必填字段为空，一进世界 tick 就 NPE。
        // 先 try/catch 预 tick 一次，异常则放弃虚空拍照，交给离屏渲染兜底。
        try {
            e.tick();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] pre-tick failed: {} ({})", target.id, t.toString());
            return null;
        }
        // FML 会用实体 NBT 生成跨端 spawn 消息，写入即抛异常会导致消息截断。
        try {
            e.writeWithoutTypeId(new net.minecraft.nbt.NBTTagCompound());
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
     * 下落方块实体的方块状态在无参构造器里是空的，模组子类也一样。
     * 直接写父类字段，保留子类类型；反射失败时对原版类用带状态的构造器重建兜底。
     */
    private static Entity fixFallingBlockState(WorldServer level, Entity e) {
        if (!(e instanceof EntityFallingBlock)) {
            return e;
        }
        EntityFallingBlock fb = (EntityFallingBlock) e;
        if (fb.getBlockState() != null) {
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
        e.setInvulnerable(true);
        e.extinguish();
        e.setFire(0);
        if (e instanceof EntityLiving) {
            EntityLiving living = (EntityLiving) e;
            living.setNoAI(true);
            living.enablePersistence();
            living.setAttackTarget(null);
        }
        if (e instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) e;
            for (PotionEffect effect : new ArrayList<>(living.getActivePotionEffects())) {
                living.removePotionEffect(effect.getPotion());
            }
            living.setHealth(living.getMaxHealth());
        }
    }

    private void ensureTargetAlive(WorldServer level, EntityPlayerMP owner) {
        UUID id = spawnedId;
        Entity target = id == null ? null : level.getEntityFromUuid(id);
        if (target != null && target.isAlive()) {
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
            e.remove();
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
        Minecraft mc = Minecraft.getInstance();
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

    private void scheduleClearVoidScene() {
        Minecraft mc = Minecraft.getInstance();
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
                e.remove();
            }
        });
    }

    private void clearClientPollution() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.world == null) {
            return;
        }
        try {
            mc.particles.clearEffects(mc.world);
            mc.world.setLastLightningBolt(0);
        } catch (Throwable ignored) {
        }
    }

    private void discardSpawned() {
        UUID id = spawnedId;
        spawnedId = null;
        Minecraft mc = Minecraft.getInstance();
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
                    e.remove();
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
        final Minecraft mc = Minecraft.getInstance();
        final MinecraftServer server = mc.getIntegratedServer();
        if (server == null || mc.player == null) {
            return;
        }
        final Vec3d pos = playerPos;
        final float yaw = playerYaw;
        final float pitch = playerPitch;
        final DimensionType dim = playerDim;
        final UUID playerId = mc.player.getUniqueID();
        server.addScheduledTask(() -> {
            try {
                EntityPlayerMP sp = server.getPlayerList().getPlayerByUUID(playerId);
                if (sp == null) {
                    return;
                }
                if (sp.dimension != dim) {
                    sp.server.getPlayerList()
                            .changePlayerDimension(sp, dim, new FixedTeleporter(pos.x, pos.y, pos.z, yaw, pitch));
                }
                sp.setNoGravity(false);
                sp.connection.setPlayerLocation(pos.x, pos.y, pos.z, yaw, pitch);
                if (restoreAbilities) {
                    sp.abilities.allowFlying = mayFly;
                    sp.abilities.isFlying = flying;
                    sp.sendPlayerAbilities();
                }
                ExporterLog.LOG.info("[VoidCap] player restored");
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] restore failed: {}", t.toString());
            }
        });
    }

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
