package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportFiles;
import io.github.zgxhzhr.meowarchive.exporter.world.VoidDimension;
import net.minecraftforge.common.DimensionManager;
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
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.lwjgl.input.Mouse;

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

    /** 实体站位（虚空维度内固定点）；质量优先时会换到新的槽位。 */
    private volatile double spawnX = 0.5D;
    private volatile double spawnY = 64.0D;
    private volatile double spawnZ = 0.5D;
    /** 抓拍时锁定的 FOV，避免玩家 FOV 设置改变构图。 */
    private static final int CAPTURE_FOV = 70;
    /** 每次拍照使用新的水平位置，避免复用上次可能残留坏实体的区块。 */
    private static final double SLOT_SPACING = 512.0D;
    private static final String POSITION_FILE = "meowarchive-void-position.json";
    /** 召唤前写会话标记；异常退出后下次启动据此隔离并清理残留实体。 */
    private static final String SESSION_FILE = "meowarchive-void.json";
    /** 崩溃后永久隔离的实体类型（类名）列表。 */
    private static final String QUARANTINE_FILE = "meowarchive-void-quarantine.json";
    /** 单只实体等待客户端同步的最多轮数，每轮 5 tick。 */
    private static final int MAX_SYNC_WAITS = 6;
    /** 清理/隔离半径。 */
    private static final double CLEAN_RADIUS = 128.0D;
    /** 抓拍完成后让实体自然下落的时间，再按槽位清理。 */
    private static final long DISPOSE_DELAY_MS = 3000L;
    private static final Gson GSON = new Gson();
    /** 相机基准朝向：面向 -Z（实体在正前方）。 */
    private static final float CAM_YAW = 180.0F;
    /** 虚空生成渲染实体图标时的斜视角与俯视角度，避免只看到正面。 */
    private static final float LIVE_RENDER_YAW_DEG = 40.0F;
    private static final float LIVE_RENDER_PITCH_DEG = 20.0F;
    /** 水平偏角：绕实体转一点，避免完全正对，侧面细节更清楚。 */
    private static final double CAM_YAW_OFFSET_DEG = 25.0D;
    /** 俯视角度：镜头抬高一点，能看到顶面细节。 */
    private static final double CAM_ELEVATION_DEG = 15.0D;
    /** 首次进入维度的等待 tick 数（等维度切换+区块）。 */
    private static final int WAIT_DIMENSION = 30;
    /** 后续实体的等待 tick 数（等实体同步）。 */
    private static final int WAIT_ENTITY = 3;
    /** 捕获超时（tick），超时后放弃并回退离屏渲染。 */
    private static final int FAILSAFE = 160;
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
    /** 客户端同步轮数。 */
    private int syncWaits;
    /** 抓拍完成、等待下落 3 秒后再清理的实体。 */
    private final List<Disposal> disposals = new ArrayList<>();
    /** 本次运行召唤过的临时实体，导出结束时连同 End 兜底一起清理。 */
    private final Set<UUID> tempIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 启动崩溃恢复是否已执行（等集成服务器可用后再跑）。 */
    private boolean startupChecked;
    /** 抓拍所用玩家：认主类实体需要它当主人，否则会自毁。 */
    private volatile UUID camPlayerId;
    private int respawns;
    private int cleanCooldown;
    /** 每次 begin 自增；reset 后旧的服务端任务据此失效。 */
    private volatile int session;

    private BufferedImage hiRes;
    /** 当前虚空实体同步后是否已经等过 2 tick 的初始化缓冲。 */
    private boolean liveSettlePending;
    /** 当前实体渲染器是否响应原版水平朝向；null 表示还没探测。 */
    private Boolean liveOrientationResponsive;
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
    /** 抓拍期间临时锁定的 FOV、视角摇晃和鼠标捕获，结束还原。 */
    private Float prevFov;
    private Boolean prevViewBobbing;
    private Boolean prevMouseGrabbed;
    /** 拍照期间临时关掉的 F3+B 碰撞箱开关，null 表示未改动。 */
    private Boolean prevHitboxes;

    private VoidEntityCapture() {
    }

    // ==================== Backend ====================

    @Override
    public synchronized BufferedImage poll(Class<? extends Entity> type, int size) {
        switch (phase) {
            case DONE:
                if (Objects.equals(current, type)) {
                    BufferedImage cached = cache.get(size);
                    if (cached != null) {
                        return cached;
                    }
                    BufferedImage image = renderLive(type, size);
                    if (image == null && phase != Phase.FAILED) {
                        fail(type, "live render failed");
                    }
                    return image;
                }
                // 上一个实体已经渲染完，切到新实体前清掉现场
                discardSpawned();
                begin(type);
                return null;
            case FAILED:
                if (Objects.equals(failedFor, type)) {
                    return null; // 已判定失败：交给上层回退离屏渲染
                }
                begin(type);
                return null;
            case IDLE:
                begin(type);
                return null;
            case READY:
                if (Objects.equals(current, type)) {
                    BufferedImage image = renderLive(type, size);
                    if (image != null) {
                        phase = Phase.DONE;
                        return image;
                    }
                    if (phase != Phase.FAILED) {
                        fail(type, "live render failed");
                    }
                }
                return null;
            default:
                return null; // WAIT_SYNC：还在等实体同步到客户端
        }
    }

    /**
     * 虚空生成 + 单实体导出逻辑：直接对客户端已经同步到的真实实体调用离屏渲染。
     * 这样模组的实体生成/同步初始化都会正常执行（模型实例、部件、显示数据等）。
     */
    private BufferedImage renderLive(Class<? extends Entity> type, int size) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || spawnedEntityId < 0) {
            return null;
        }
        Entity entity = findClientEntity(mc.theWorld, spawnedEntityId);
        if (entity == null) {
            fail(type, "client entity missing at render");
            return null;
        }
        EntityIconRenderer.clearLastError();
        // 斜俯视参数只对响应原版朝向字段的实体生效；渲染器自己算旋转、无视 yaw 的实体
        // 套固定角度会出现异常俯视，探测到不响应后回退到默认视角。
        if (liveOrientationResponsive == null) {
            EntityRenderOptions desired = new EntityRenderOptions();
            desired.yaw = LIVE_RENDER_YAW_DEG;
            desired.pitch = LIVE_RENDER_PITCH_DEG;
            BufferedImage first = renderLiveOnce(type, entity, size, desired);
            if (first != null) {
                EntityRenderOptions rotated = desired.copy();
                rotated.yaw = desired.yaw + 90.0F;
                BufferedImage other = renderLiveOnce(type, entity, size, rotated);
                if (other != null && !imagesSimilar(first, other)) {
                    liveOrientationResponsive = true;
                    cache.put(size, first);
                    return first;
                }
                liveOrientationResponsive = false;
                ExporterLog.LOG.info("[VoidCap] entity ignores yaw, fallback default view: {}", type);
            }
        }
        EntityRenderOptions options = new EntityRenderOptions();
        if (Boolean.TRUE.equals(liveOrientationResponsive)) {
            options.yaw = LIVE_RENDER_YAW_DEG;
            options.pitch = LIVE_RENDER_PITCH_DEG;
        }
        BufferedImage image = renderLiveOnce(type, entity, size, options);
        if (image != null) {
            cache.put(size, image);
        }
        return image;
    }

    /** 渲染一次真实实体，所有异常都转成 null，避免影响按尺寸重试。 */
    private static BufferedImage renderLiveOnce(Class<? extends Entity> type, Entity entity, int size,
                                               EntityRenderOptions options) {
        EntityIconRenderer.clearLastError();
        try {
            return EntityIconRenderer.render(entity, size, options);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] live render failed {} {}px: {}", type, size, t.toString());
            return null;
        }
    }

    /** 两张图差异极小，视为渲染器没有响应 yaw 变化。 */
    private static boolean imagesSimilar(BufferedImage a, BufferedImage b) {
        int w = Math.min(a.getWidth(), b.getWidth());
        int h = Math.min(a.getHeight(), b.getHeight());
        if (w <= 0 || h <= 0) {
            return true;
        }
        int total = w * h;
        int diff = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int pa = a.getRGB(x, y);
                int pb = b.getRGB(x, y);
                if (Math.abs(((pa >>> 24) & 0xFF) - ((pb >>> 24) & 0xFF)) > 12
                        || Math.abs(((pa >>> 16) & 0xFF) - ((pb >>> 16) & 0xFF)) > 12
                        || Math.abs(((pa >>> 8) & 0xFF) - ((pb >>> 8) & 0xFF)) > 12
                        || Math.abs((pa & 0xFF) - (pb & 0xFF)) > 12) {
                    diff++;
                }
            }
        }
        return diff <= Math.max(8, total / 500);
    }

    @Override
    public synchronized boolean isPending() {
        return phase == Phase.WAIT_SYNC;
    }

    @Override
    public synchronized boolean isFailed(Class<? extends Entity> type) {
        return phase == Phase.FAILED && Objects.equals(failedFor, type);
    }

    @Override
    public synchronized void reset() {
        session++;
        discardAllPending();
        discardSpawned();
        clearSceneNow();
        restorePlayer();
        restoreView();
        restoreHitboxes();
        clearSessionMarker();
        spawnedEntityId = -1;
        syncWaits = 0;
        sceneReady = false;
        phase = Phase.IDLE;
        current = null;
        failedFor = null;
        hiRes = null;
        liveSettlePending = false;
        liveOrientationResponsive = null;
        cache.clear();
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
        if (!ExporterConfig.get().voidCapture) {
            fail(type, "void capture disabled");
            return;
        }
        if (isQuarantined(type)) {
            fail(type, "quarantined after previous crash");
            return;
        }
        // 有些模组实体没有注册客户端渲染器。这类实体一旦被召唤进世界，
        // 原版在实体渲染阶段取 renderer 会得到 null 并抛 NPE，直接崩掉整个客户端。
        // 所以召唤前先检查，缺失就判定失败，交给离屏渲染兜底。
        try {
            Entity probe = type.getConstructor(World.class).newInstance(mc.theWorld);
            if (probe == null) {
                fail(type, "probe create returned null");
                return;
            }
            if (RenderManager.instance.getEntityRenderObject(probe) == null) {
                fail(type, "no client renderer");
                return;
            }
        } catch (Throwable t) {
            fail(type, "probe failed: " + t);
            return;
        }
        // 不再用裸实体离屏预渲染当探针：很多模组实体裸建时渲染必失败，
        // 但它们真实生成后能正常渲染。渲染失败会在真实生成后的渲染阶段处理。

        current = type;
        hiRes = null;
        cache.clear();
        suppressHitboxes();
        failsafe = 0;
        reteleports = 0;
        respawns = 0;
        cleanCooldown = 0;
        syncWaits = 0;
        spawnedEntityId = -1;
        liveSettlePending = true;
        liveOrientationResponsive = null;
        // 速度优先固定在基准点；质量优先每次换一个槽位
        nextSpawnPos();
        ticksLeft = (!ExporterConfig.get().voidCaptureQuality && sceneReady)
                ? WAIT_ENTITY : WAIT_DIMENSION;
        phase = Phase.WAIT_SYNC;
        // 抓拍期间锁定第一人称/FOV/视角摇晃并释放鼠标，避免玩家设置改变构图
        lockView();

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
                double centerY = spawnY + h * 0.5D;
                double yawRad = Math.toRadians(CAM_YAW_OFFSET_DEG);
                double eyeY = centerY + dist * Math.tan(Math.toRadians(CAM_ELEVATION_DEG));
                double feetY = eyeY - sp.getEyeHeight();
                camX = spawnX + dist * Math.sin(yawRad);
                camZ = spawnZ + dist * Math.cos(yawRad);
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
        spawnedEntityId = -1;
        restoreView();
    }

    // ==================== 客户端 tick ====================

    public synchronized void onClientTick() {
        // 崩溃恢复与延迟清理不依赖当前抓拍状态，必须在 phase 判断之前执行
        if (!startupChecked) {
            startupChecked = recoverInterruptedCapture();
        }
        processDisposals();
        Minecraft mc = Minecraft.getMinecraft();
        pinClientTarget(mc);
        Phase p = phase;
        if (p == Phase.IDLE || p == Phase.DONE || p == Phase.FAILED) {
            return;
        }
        if (mc.theWorld == null || mc.thePlayer == null) {
            fail(current, "client world/player missing");
            return;
        }
        clearClientPollution(mc);
        // 速度优先沿用旧节奏每 2 tick 清一次；质量优先每只换槽位，逐 tick 清更稳
        if (ExporterConfig.get().voidCaptureQuality || ++cleanCooldown % 2 == 0) {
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
        failsafe++;
        if (failsafe > FAILSAFE) {
            fail(current, "timeout");
            return;
        }
        if (p != Phase.WAIT_SYNC) {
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
        // 服务端已生成不代表客户端已收到；没收到就每 5 tick 再等，最多 6 轮
        if (spawnedEntityId < 0) {
            fail(current, "target never spawned");
            return;
        }
        if (findClientEntity(mc.theWorld, spawnedEntityId) == null) {
            if (syncWaits < MAX_SYNC_WAITS) {
                syncWaits++;
                ticksLeft = 5;
                ExporterLog.LOG.info("[VoidCap] waiting client entity sync {}/{} (id={})",
                        syncWaits, MAX_SYNC_WAITS, spawnedEntityId);
                return;
            }
            // 客户端始终没收到目标实体：此时抓到的必然是场景残留，直接放弃
            fail(current, "client entity missing");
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
        // 实体刚同步到客户端，再等 2 tick 让模组的首帧/延迟初始化跑完
        if (liveSettlePending) {
            liveSettlePending = false;
            ticksLeft = 2;
            ExporterLog.LOG.info("[VoidCap] entity synced, settle 2 ticks {}", current);
            return;
        }
        phase = Phase.READY;
        ExporterLog.LOG.info("[VoidCap] ready to render live entity {}", current);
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

    /** 抓拍期间锁定玩家视角相关设置，避免玩家设置改变构图。 */
    private void lockView() {
        Minecraft mc = Minecraft.getMinecraft();
        if (prevThirdPersonView < 0) {
            prevThirdPersonView = mc.gameSettings.thirdPersonView;
        }
        if (prevFov == null) {
            prevFov = mc.gameSettings.fovSetting;
        }
        if (prevViewBobbing == null) {
            prevViewBobbing = mc.gameSettings.viewBobbing;
        }
        mc.gameSettings.thirdPersonView = 0;
        mc.gameSettings.fovSetting = CAPTURE_FOV;
        mc.gameSettings.viewBobbing = false;
        // 释放鼠标，彻底屏蔽视角输入；比每 tick 回正便宜，也不需要 mixin
        if (prevMouseGrabbed == null) {
            prevMouseGrabbed = isMouseGrabbed();
            if (prevMouseGrabbed) {
                try {
                    mc.mouseHelper.ungrabMouseCursor();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 恢复抓拍前的视角设置。 */
    private void restoreView() {
        Minecraft mc = Minecraft.getMinecraft();
        if (prevThirdPersonView >= 0) {
            mc.gameSettings.thirdPersonView = prevThirdPersonView;
            prevThirdPersonView = -1;
        }
        if (prevFov != null) {
            mc.gameSettings.fovSetting = prevFov;
            prevFov = null;
        }
        if (prevViewBobbing != null) {
            mc.gameSettings.viewBobbing = prevViewBobbing;
            prevViewBobbing = null;
        }
        if (prevMouseGrabbed != null) {
            if (prevMouseGrabbed) {
                try {
                    mc.mouseHelper.grabMouseCursor();
                } catch (Throwable ignored) {
                }
            }
            prevMouseGrabbed = null;
        }
    }

    private static boolean isMouseGrabbed() {
        try {
            return Mouse.isGrabbed();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 读取并推进槽位号；速度优先固定在基准点，质量优先才换槽位。 */
    private void nextSpawnPos() {
        if (!ExporterConfig.get().voidCaptureQuality) {
            spawnX = 0.5D;
            spawnY = 64.0D;
            spawnZ = 0.5D;
            return;
        }
        int slot = readSlot();
        writeSlot(slot + 1);
        spawnX = 0.5D + (slot % 32) * SLOT_SPACING;
        spawnZ = 0.5D + (slot / 32) * SLOT_SPACING;
        spawnY = 64.0D + (slot % 4) * 16.0D;
    }

    private int readSlot() {
        Path path = ClientPlatform.configDir().resolve(POSITION_FILE);
        if (!Files.isRegularFile(path)) {
            return 0;
        }
        try {
            JsonObject json = GSON.fromJson(new String(Files.readAllBytes(path), StandardCharsets.UTF_8),
                    JsonObject.class);
            if (json != null && json.has("next")) {
                return Math.max(0, json.get("next").getAsInt());
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] read position counter failed: {}", t.toString());
        }
        return 0;
    }

    private void writeSlot(int slot) {
        try {
            JsonObject json = new JsonObject();
            json.addProperty("next", slot);
            Path path = ClientPlatform.configDir().resolve(POSITION_FILE);
            Files.createDirectories(path.getParent());
            ExportFiles.writeText(path, writer -> GSON.toJson(json, writer));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write position counter failed: {}", t.toString());
        }
    }

    /** 由 RenderWorldLastEvent 转发；保留签名以兼容加载器，不再读取游戏主画面。 */
    public void onRenderWorldLast(float partialTicks) {
        // 旧方案是在这个阶段抓主帧缓冲（虚空拍照）。
        // 现在改为虚空真实生成 + 单实体离屏渲染，不再读取游戏主画面。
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
        target.setPosition(spawnX, spawnY, spawnZ);
        target.prevPosX = spawnX;
        target.prevPosY = spawnY;
        target.prevPosZ = spawnZ;
        target.lastTickPosX = spawnX;
        target.lastTickPosY = spawnY;
        target.lastTickPosZ = spawnZ;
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
        // 目标实体必须在场：不在场时这一帧只可能是场景残留（上一只实体/空背景）
        if (spawnedId == null) {
            fail(current, "target not spawned");
            return;
        }
        hiRes = shot;
        cache.clear();
        phase = Phase.DONE;
        ExporterLog.LOG.info("[VoidCap] captured {} bbox={}x{}", current,
                shot.getWidth(), shot.getHeight());
        // 拍完不立刻删除：留在虚空让实体自然下落 3 秒，再按槽位清理；
        // 玩家继续留在虚空，下一只直接换机位，只有导出结束/取消/失败才回主世界
        releaseForDisposal();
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
            fail(current, "create entity failed: " + t);
            return null;
        }
        if (e == null) {
            return null;
        }
        // 1.7.10 的 EntityFallingBlock(World) 不初始化方块状态；模组子类（如 LOTR 的
        // FallingFireJar）同样受影响，而它们的 tick 会直接读父类字段，所以不能只判断精确类。
        e = fixFallingBlockState(level, e);
        e.setLocationAndAngles(spawnX, spawnY, spawnZ, 0.0F, 0.0F);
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
        // 通用初始化钩子：部分模组实体不在构造器里准备核心数据，而是提供无参 initData()，
        // 必须调用后才能安全 tick（例如载具的 OBB/部件结构）。
        invokeInitDataHook(e);
        // 有些模组实体的无参构造器会留下必填字段（如投掷物的物品栈）为空，
        // 一进世界 tick 就 NPE。先 try/catch 预 tick 一次，抛异常就放弃虚空拍照，
        // 交给离屏渲染兜底，避免把服务端/客户端线程带崩。
        try {
            e.onUpdate();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] pre-tick failed: {} ({})", type, t.toString());
            fail(current, "pre-tick failed: " + t);
            return null;
        }
        // FML 会用实体 NBT 生成跨端 spawn 消息。若实体 NBT 写入即抛异常
        //（如 LOTR 的 TraderRespawn 写空字符串），消息会被截断，客户端解包崩溃断线。
        // 先序列化一次，失败就不进虚空世界，交给离屏渲染兜底。
        try {
            e.writeToNBT(new net.minecraft.nbt.NBTTagCompound());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] NBT probe failed: {} ({})", type, t.toString());
            fail(current, "NBT probe failed: " + t);
            return null;
        }
        e.setLocationAndAngles(spawnX, spawnY, spawnZ, 0.0F, 0.0F);
        // 召唤前先落盘会话标记：若接下来客户端崩溃，下次启动就能隔离该类型并清理残留
        writeSessionMarker(type.getName(), e);
        // World.spawnEntityInWorld 只在目标点所在区块已进入 ChunkProviderServer 缓存时才允许生成。
        // 虚空维度没有玩家常驻区块加载，必须先显式加载区块，否则任何实体都会被拒绝。
        ensureChunkLoaded(level, spawnX, spawnZ);
        if (!level.spawnEntityInWorld(e)) {
            clearSessionMarkerFor(e.getUniqueID());
            ExporterLog.LOG.warn("[VoidCap] spawnEntityInWorld refused: {}", type);
            fail(current, "spawn refused");
            return null;
        }
        spawnedId = e.getUniqueID();
        spawnedEntityId = e.getEntityId();
        tempIds.add(spawnedId);
        return e;
    }

    /**
     * 通用模组实体初始化钩子：在实体类层次中查找无参 {@code initData()} 并调用一次。
     * 不绑定任何具体模组，找不到或调用失败都直接忽略，由后续 pre-tick 逻辑决定是否兜底。
     */
    private static void invokeInitDataHook(Entity e) {
        Class<?> c = e.getClass();
        while (c != null && c != Entity.class && c != Object.class) {
            try {
                Method m = c.getDeclaredMethod("initData");
                if (m.getParameterCount() != 0 || m.getReturnType() != void.class
                        || java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    return;
                }
                m.setAccessible(true);
                m.invoke(e);
                return;
            } catch (NoSuchMethodException ex) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] initData hook failed: {} ({})", e.getClass().getName(), t.toString());
                return;
            }
        }
    }

    /** 抓拍期间让目标实体活着、不动、不消失、不带伤害效果（只用原版通用机制）。 */
    private void protectTarget(Entity e, EntityPlayerMP owner) {
        e.setPosition(spawnX, spawnY, spawnZ);
        e.prevPosX = e.posX;
        e.prevPosY = e.posY;
        e.prevPosZ = e.posZ;
        e.motionX = 0.0D;
        e.motionY = 0.0D;
        e.motionZ = 0.0D;
        e.fallDistance = 0.0F;
        e.noClip = true;
        setInvulnerable(e, true);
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
    private static void setInvulnerable(Entity e, boolean value) {
        try {
            java.lang.reflect.Field f = Entity.class.getDeclaredField("invulnerable");
            f.setAccessible(true);
            f.setBoolean(e, value);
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
    private Entity fixFallingBlockState(WorldServer level, Entity e) {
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
            return new EntityFallingBlock(level, spawnX, spawnY, spawnZ, Blocks.sand);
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

    /** 导出结束：清空虚空维度和 End 兜底里残留的临时实体，并关闭降水。 */
    private void clearSceneNow() {
        final int token = session;
        final Set<UUID> ids = new HashSet<>(tempIds);
        submitServer(() -> {
            if (token != session) {
                return;
            }
            try {
                WorldServer level = VoidDimension.world(MinecraftServer.getServer());
                if (level != null) {
                    clearTempEntities(level);
                    level.getWorldInfo().setRaining(false);
                    level.getWorldInfo().setThundering(false);
                }
                // End 兜底：只清本次运行记录过的 UUID，绝不扫玩家可能路过的 End
                WorldServer end = DimensionManager.getWorld(1);
                if (end != null) {
                    for (UUID id : ids) {
                        removeEntityByUuid(end, id);
                    }
                }
                tempIds.clear();
                clearSessionMarker();
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] clear scene failed: {}", t.toString());
            }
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
            clearSessionMarker();
            return;
        }
        tempIds.remove(id);
        clearSessionMarkerFor(id);
        submitServer(() -> {
            try {
                discardEntityEverywhere(MinecraftServer.getServer(), id);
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

    // ==================== 会话标记 / 崩溃恢复 / 延迟清理 ====================

    private static final class Disposal {
        final UUID id;
        final long at;
        final double x;
        final double y;
        final double z;

        Disposal(UUID id, long at, double x, double y, double z) {
            this.id = id;
            this.at = at;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    /** 拍完不立刻删除：恢复重力，让实体在虚空里自然下落 3 秒，再按槽位清理。 */
    private void releaseForDisposal() {
        final UUID id = spawnedId;
        spawnedId = null;
        spawnedEntityId = -1;
        if (id == null) {
            clearSessionMarker();
            return;
        }
        final MinecraftServer server = MinecraftServer.getServer();
        if (server != null) {
            submitServer(() -> {
                try {
                    WorldServer level = VoidDimension.world(server);
                    Entity e = level == null ? null : findServerEntityByUuid(level, id);
                    if (e != null) {
                        e.noClip = false;
                        setInvulnerable(e, false);
                        e.motionX = 0.0D;
                        e.motionY = 0.0D;
                        e.motionZ = 0.0D;
                    }
                } catch (Throwable ignored) {
                }
            });
        }
        synchronized (disposals) {
            disposals.add(new Disposal(id, System.currentTimeMillis() + DISPOSE_DELAY_MS,
                    spawnX, spawnY, spawnZ));
        }
        ExporterLog.LOG.info("[VoidCap] released {} for {}ms fall before cleanup",
                id, DISPOSE_DELAY_MS);
    }

    /** 到期的延迟清理提交到服务端线程，并清掉对应会话标记。 */
    private void processDisposals() {
        long now = System.currentTimeMillis();
        List<Disposal> due = new ArrayList<>();
        synchronized (disposals) {
            for (int i = disposals.size() - 1; i >= 0; i--) {
                Disposal d = disposals.get(i);
                if (now >= d.at) {
                    due.add(d);
                    disposals.remove(i);
                }
            }
        }
        if (due.isEmpty()) {
            return;
        }
        for (final Disposal d : due) {
            tempIds.remove(d.id);
            clearSessionMarkerFor(d.id);
            submitServer(() -> {
                try {
                    discardSlot(MinecraftServer.getServer(), d);
                } catch (Throwable ignored) {
                }
            });
        }
    }

    /** 3 秒后按槽位清理：删除该 UUID，并清掉半径 128 内残留的非玩家实体。 */
    private static void discardSlot(MinecraftServer server, Disposal d) {
        if (server == null) {
            return;
        }
        WorldServer level = VoidDimension.world(server);
        if (level != null) {
            removeEntityByUuid(level, d.id);
            purgeNear(level, d.id, d.x, d.y, d.z);
        }
        WorldServer end = DimensionManager.getWorld(1);
        if (end != null) {
            removeEntityByUuid(end, d.id);
        }
    }

    /** 清理槽位附近除玩家外的实体；只用于虚空/End 兜底，不会扫主世界。 */
    private static void purgeNear(WorldServer level, UUID keep, double x, double y, double z) {
        double radiusSq = CLEAN_RADIUS * CLEAN_RADIUS;
        List<Entity> extras = new ArrayList<>();
        for (Object obj : new ArrayList<>(level.loadedEntityList)) {
            Entity e = (Entity) obj;
            if (e instanceof EntityPlayer) {
                continue;
            }
            if (keep != null && keep.equals(e.getUniqueID())) {
                continue;
            }
            if (e.getDistanceSq(x, y, z) <= radiusSq) {
                extras.add(e);
            }
        }
        for (Entity e : extras) {
            level.removeEntity(e);
        }
    }

    /** 导出结束/取消/失败时立刻处理所有未到期的延迟清理。 */
    private void discardAllPending() {
        List<Disposal> pending;
        synchronized (disposals) {
            pending = new ArrayList<>(disposals);
            disposals.clear();
        }
        for (final Disposal d : pending) {
            tempIds.remove(d.id);
            clearSessionMarkerFor(d.id);
            submitServer(() -> {
                try {
                    discardEntityEverywhere(MinecraftServer.getServer(), d.id);
                } catch (Throwable ignored) {
                }
            });
        }
    }

    private static void discardEntityEverywhere(MinecraftServer server, UUID id) {
        if (server == null || id == null) {
            return;
        }
        WorldServer level = VoidDimension.world(server);
        if (level != null) {
            removeEntityByUuid(level, id);
        }
        WorldServer end = DimensionManager.getWorld(1);
        if (end != null) {
            removeEntityByUuid(end, id);
        }
    }

    private static Entity findServerEntityByUuid(WorldServer level, UUID id) {
        for (Object obj : new ArrayList<>(level.loadedEntityList)) {
            Entity e = (Entity) obj;
            if (id.equals(e.getUniqueID())) {
                return e;
            }
        }
        return null;
    }

    private static void removeEntityByUuid(WorldServer level, UUID id) {
        Entity e = findServerEntityByUuid(level, id);
        if (e != null) {
            level.removeEntity(e);
        }
    }

    private static void clearTempEntities(WorldServer level) {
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
    }

    /** 启动时若发现上次会话标记：隔离该实体类型，并按记录位置清理虚空/End 残留。 */
    private boolean recoverInterruptedCapture() {
        final MinecraftServer server = MinecraftServer.getServer();
        if (server == null) {
            return false;
        }
        Path marker = sessionPath();
        if (!Files.isRegularFile(marker)) {
            return true;
        }
        JsonObject json = readJson(marker);
        if (json == null) {
            deleteQuietly(marker);
            return true;
        }
        String entity = json.has("entity") ? json.get("entity").getAsString() : "";
        UUID id = null;
        try {
            if (json.has("uuid")) {
                id = UUID.fromString(json.get("uuid").getAsString());
            }
        } catch (Throwable ignored) {
        }
        final double x = json.has("x") ? json.get("x").getAsDouble() : 0.0D;
        final double y = json.has("y") ? json.get("y").getAsDouble() : 0.0D;
        final double z = json.has("z") ? json.get("z").getAsDouble() : 0.0D;
        if (!entity.isEmpty()) {
            quarantine(entity);
        }
        final String entityType = entity;
        final UUID markerId = id;
        submitServer(() -> {
            try {
                WorldServer level = VoidDimension.world(server);
                if (level != null) {
                    purgeNear(level, entityType, x, y, z);
                    if (markerId != null) {
                        removeEntityByUuid(level, markerId);
                    }
                }
                WorldServer end = DimensionManager.getWorld(1);
                if (end != null) {
                    purgeNear(end, entityType, x, y, z);
                    if (markerId != null) {
                        removeEntityByUuid(end, markerId);
                    }
                }
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] crash recovery cleanup failed: {}", t.toString());
            }
        });
        deleteQuietly(marker);
        ExporterLog.LOG.warn("[VoidCap] recovered interrupted capture: {} (type quarantined)", entity);
        return true;
    }

    private static void purgeNear(WorldServer level, String entityType, double x, double y, double z) {
        if (entityType == null || entityType.isEmpty()) {
            return;
        }
        double radiusSq = CLEAN_RADIUS * CLEAN_RADIUS;
        List<Entity> extras = new ArrayList<>();
        for (Object obj : new ArrayList<>(level.loadedEntityList)) {
            Entity e = (Entity) obj;
            if (e instanceof EntityPlayer) {
                continue;
            }
            if (!entityType.equals(e.getClass().getName())) {
                continue;
            }
            if (e.getDistanceSq(x, y, z) <= radiusSq) {
                extras.add(e);
            }
        }
        for (Entity e : extras) {
            level.removeEntity(e);
        }
    }

    private void writeSessionMarker(String entityType, Entity e) {
        try {
            JsonObject json = new JsonObject();
            json.addProperty("entity", entityType);
            json.addProperty("uuid", e.getUniqueID().toString());
            json.addProperty("x", e.posX);
            json.addProperty("y", e.posY);
            json.addProperty("z", e.posZ);
            json.addProperty("ts", System.currentTimeMillis());
            Path path = sessionPath();
            Files.createDirectories(path.getParent());
            ExportFiles.writeText(path, writer -> GSON.toJson(json, writer));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write session marker failed: {}", t.toString());
        }
    }

    private void clearSessionMarkerFor(UUID id) {
        if (id == null) {
            return;
        }
        JsonObject json = readJson(sessionPath());
        if (json != null && json.has("uuid")) {
            try {
                if (id.toString().equals(json.get("uuid").getAsString())) {
                    clearSessionMarker();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void clearSessionMarker() {
        deleteQuietly(sessionPath());
    }

    private boolean isQuarantined(Class<?> type) {
        if (type == null) {
            return false;
        }
        com.google.gson.JsonArray array = readQuarantine();
        for (int i = 0; i < array.size(); i++) {
            try {
                if (type.getName().equals(array.get(i).getAsString())) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private void quarantine(String entityType) {
        try {
            com.google.gson.JsonArray array = readQuarantine();
            for (int i = 0; i < array.size(); i++) {
                try {
                    if (entityType.equals(array.get(i).getAsString())) {
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }
            array.add(new com.google.gson.JsonPrimitive(entityType));
            Path path = quarantinePath();
            Files.createDirectories(path.getParent());
            ExportFiles.writeText(path, writer -> GSON.toJson(array, writer));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write quarantine failed: {}", t.toString());
        }
    }

    private com.google.gson.JsonArray readQuarantine() {
        Path path = quarantinePath();
        if (!Files.isRegularFile(path)) {
            return new com.google.gson.JsonArray();
        }
        try {
            com.google.gson.JsonArray array = GSON.fromJson(
                    new String(Files.readAllBytes(path), StandardCharsets.UTF_8),
                    com.google.gson.JsonArray.class);
            return array == null ? new com.google.gson.JsonArray() : array;
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] read quarantine failed: {}", t.toString());
            return new com.google.gson.JsonArray();
        }
    }

    private static JsonObject readJson(Path path) {
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try {
            return GSON.fromJson(new String(Files.readAllBytes(path), StandardCharsets.UTF_8),
                    JsonObject.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Path sessionPath() {
        return ClientPlatform.configDir().resolve(SESSION_FILE);
    }

    private static Path quarantinePath() {
        return ClientPlatform.configDir().resolve(QUARANTINE_FILE);
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (Throwable ignored) {
        }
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
