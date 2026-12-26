package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportFiles;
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
import java.util.Set;
import java.util.UUID;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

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
    private static final float CAM_YAW = 180.0F;
    /** 虚空生成渲染实体图标时的斜视角与俯视角度，避免只看到正面。 */
    private static final float LIVE_RENDER_YAW_DEG = 40.0F;
    private static final float LIVE_RENDER_PITCH_DEG = 20.0F;
    private static final double CAM_YAW_OFFSET_DEG = 25.0;
    private static final double CAM_ELEVATION_DEG = 15.0;
    private static final int WAIT_DIMENSION = 30;
    private static final int WAIT_ENTITY = 3;
    private static final int FAILSAFE = 160;
    private static final int MAX_RESPAWNS = 8;

    private enum Phase { IDLE, WAIT_SYNC, READY, DONE, FAILED }

    private volatile Phase phase = Phase.IDLE;
    private volatile Target current;
    private Target failedFor;
    private int ticksLeft;
    private int failsafe;
    private volatile UUID spawnedId;
    /** 服务端实体 id，用来检查客户端世界是否已收到该实体。 */
    private volatile int spawnedEntityId = -1;
    /** 客户端同步轮数。 */
    private int syncWaits;
    /** 抓拍完成、等待下落 3 秒后再清理的实体。 */
    private final List<Disposal> disposals = new ArrayList<>();
    /** 本次运行召唤过的临时实体，导出结束时连同 End 兜底一起清理。 */
    private final Set<UUID> tempIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 启动崩溃恢复是否已执行（等集成服务器可用后再跑）。 */
    private boolean startupChecked;
    private volatile UUID camPlayerId;
    private int respawns;
    private int cleanCooldown;
    private BufferedImage hiRes;
    private BufferedImage bestImg;
    private int bestScore = -1;
    private int bestSemi;
    /** 当前虚空实体同步后是否已经等过 2 tick 的初始化缓冲。 */
    private boolean liveSettlePending;
    /** 当前实体渲染器是否响应原版水平朝向；null 表示还没探测。 */
    private Boolean liveOrientationResponsive;
    private final Map<Integer, BufferedImage> cache = new HashMap<>();

    private boolean sceneReady;
    private Entity clientTarget;
    /** 当前这次拍照的实体站位；质量优先时每次拍照都会换到新的槽位。 */
    private volatile Vec3d spawnPos = SPAWN;

    private int prevClouds = -1;

    /** 拍照期间需要临时关掉的 F3+B 碰撞箱开关，null 表示未改动。 */
    private Boolean prevHitboxes;

    private volatile Vec3d camPos;
    private volatile float camPitch;
    private volatile float camYaw = CAM_YAW;
    private int reteleports;
    /** 抓拍期间临时锁定的相机模式、FOV、视角摇晃和鼠标捕获，结束还原。 */
    private Integer prevThirdPersonView;
    private Double prevFov;
    private Boolean prevViewBobbing;
    private Boolean prevMouseGrabbed;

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
                if (sameTarget(current, target)) {
                    BufferedImage cached = cache.get(size);
                    if (cached != null) {
                        return cached;
                    }
                    BufferedImage image = renderLive(target, size);
                    if (image == null && phase != Phase.FAILED) {
                        fail(target, "live render failed");
                    }
                    return image;
                }
                // 上一个实体已经渲染完，切到新实体前清掉现场
                discardSpawned();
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
            case READY:
                if (sameTarget(current, target)) {
                    BufferedImage image = renderLive(target, size);
                    if (image != null) {
                        phase = Phase.DONE;
                        return image;
                    }
                    if (phase != Phase.FAILED) {
                        fail(target, "live render failed");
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
    private BufferedImage renderLive(Target target, int size) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.world == null || spawnedEntityId < 0) {
            return null;
        }
        Entity entity = mc.world.getEntityByID(spawnedEntityId);
        if (entity == null) {
            fail(target, "client entity missing at render");
            return null;
        }
        EntityIconRenderer.clearLastError();
        // 斜俯视参数只对响应原版朝向字段的实体生效；渲染器自己算旋转、无视 yaw 的实体
        // 套固定角度会出现异常俯视，探测到不响应后回退到默认视角。
        if (liveOrientationResponsive == null) {
            EntityRenderOptions desired = new EntityRenderOptions();
            desired.yaw = LIVE_RENDER_YAW_DEG;
            desired.pitch = LIVE_RENDER_PITCH_DEG;
            BufferedImage first = renderLiveOnce(target, entity, size, desired);
            if (first != null) {
                EntityRenderOptions rotated = desired.copy();
                rotated.yaw = desired.yaw + 90.0F;
                BufferedImage other = renderLiveOnce(target, entity, size, rotated);
                if (other != null && !imagesSimilar(first, other)) {
                    liveOrientationResponsive = true;
                    cache.put(size, first);
                    return first;
                }
                liveOrientationResponsive = false;
                ExporterLog.LOG.info("[VoidCap] entity ignores yaw, fallback default view: {}",
                        target == null ? null : target.id);
            }
        }
        EntityRenderOptions options = new EntityRenderOptions();
        if (Boolean.TRUE.equals(liveOrientationResponsive)) {
            options.yaw = LIVE_RENDER_YAW_DEG;
            options.pitch = LIVE_RENDER_PITCH_DEG;
        }
        BufferedImage image = renderLiveOnce(target, entity, size, options);
        if (image != null) {
            cache.put(size, image);
        }
        return image;
    }

    /** 渲染一次真实实体，所有异常都转成 null，避免影响按尺寸重试。 */
    private static BufferedImage renderLiveOnce(Target target, Entity entity, int size,
                                               EntityRenderOptions options) {
        EntityIconRenderer.clearLastError();
        try {
            return EntityIconRenderer.render(entity, size, options);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] live render failed {} {}px: {}",
                    target == null ? null : target.id, size, t.toString());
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
    public synchronized boolean isFailed(Target target) {
        return phase == Phase.FAILED && sameTarget(failedFor, target);
    }

    @Override
    public synchronized void reset() {
        discardAllPending();
        discardSpawned();
        scheduleClearVoidScene();
        restorePlayer();
        restoreView();
        restoreClouds();
        restoreHitboxes();
        clearSessionMarker();
        spawnedEntityId = -1;
        syncWaits = 0;
        sceneReady = false;
        clientTarget = null;
        phase = Phase.IDLE;
        current = null;
        failedFor = null;
        hiRes = null;
        liveSettlePending = false;
        liveOrientationResponsive = null;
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
        if (!ExporterConfig.get().voidCapture) {
            fail(target, "void capture disabled");
            return;
        }
        if (target.entityClass == null) {
            fail(target, "entity class missing");
            return;
        }
        if (isQuarantined(target.entityClass)) {
            fail(target, "quarantined after previous crash");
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
        syncWaits = 0;
        spawnedEntityId = -1;
        clientTarget = null;
        liveSettlePending = true;
        liveOrientationResponsive = null;
        suppressClouds();
        suppressHitboxes();
        // 速度优先固定在基准点；质量优先每次换一个槽位
        spawnPos = nextSpawnPos();
        ticksLeft = (!ExporterConfig.get().voidCaptureQuality && sceneReady)
                ? WAIT_ENTITY : WAIT_DIMENSION;
        phase = Phase.WAIT_SYNC;
        // 抓拍期间锁定第一人称/FOV/视角摇晃并释放鼠标，避免玩家设置改变构图
        lockView();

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
                double centerY = spawnPos.y + h * 0.5D;
                double yawRad = Math.toRadians(CAM_YAW_OFFSET_DEG);
                double camX = spawnPos.x + dist * Math.sin(yawRad);
                double camZ = spawnPos.z + dist * Math.cos(yawRad);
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
        spawnedEntityId = -1;
        Minecraft.getInstance().addScheduledTask(this::restoreView);
    }

    // ==================== tick ====================

    public void onClientTick() {
        // 崩溃恢复与延迟清理不依赖当前抓拍状态，必须在 phase 判断之前执行
        if (!startupChecked) {
            startupChecked = recoverInterruptedCapture();
        }
        processDisposals();
        if (phase != Phase.WAIT_SYNC) {
            return;
        }
        clearClientPollution();
        // 速度优先沿用旧节奏每 2 tick 清一次；质量优先每只换槽位，逐 tick 清更稳
        if (ExporterConfig.get().voidCaptureQuality || ++cleanCooldown % 2 == 0) {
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
                // 服务端已生成不代表客户端已收到；没收到就每 5 tick 再等，最多 6 轮
                if (spawnedEntityId < 0) {
                    fail(current, "target never spawned");
                    return;
                }
                if (mc.world.getEntityByID(spawnedEntityId) == null) {
                    if (syncWaits < MAX_SYNC_WAITS) {
                        syncWaits++;
                        ticksLeft = 5;
                        ExporterLog.LOG.info("[VoidCap] waiting client entity sync {}/{} (id={})",
                                syncWaits, MAX_SYNC_WAITS, spawnedEntityId);
                        return;
                    }
                    // 瀹㈡埛绔缁堟病鏀跺埌鐩爣瀹炰綋锛氭鏃舵姄鍒扮殑蹇呯劧鏄満鏅畫鐣欙紝鐩存帴鏀惧純
                    fail(current, "client entity missing");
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
                // 实体刚同步到客户端，再等 2 tick 让模组的首帧/延迟初始化跑完
                if (liveSettlePending) {
                    liveSettlePending = false;
                    ticksLeft = 2;
                    ExporterLog.LOG.info("[VoidCap] entity synced, settle 2 ticks {}",
                            current == null ? null : current.id);
                    return;
                }
                phase = Phase.READY;
                ExporterLog.LOG.info("[VoidCap] ready to render live entity {}",
                        current == null ? null : current.id);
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
            double d = e.getDistanceSq(spawnPos.x, spawnPos.y, spawnPos.z);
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

    /** 抓拍期间锁定玩家视角相关设置，避免玩家设置改变构图。 */
    private void lockView() {
        Minecraft mc = Minecraft.getInstance();
        if (prevThirdPersonView == null) {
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
            prevMouseGrabbed = mc.mouseHelper.isMouseGrabbed();
            if (prevMouseGrabbed) {
                try {
                    mc.mouseHelper.ungrabMouse();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 恢复抓拍前的视角设置。 */
    private void restoreView() {
        Minecraft mc = Minecraft.getInstance();
        if (prevThirdPersonView != null) {
            mc.gameSettings.thirdPersonView = prevThirdPersonView;
            prevThirdPersonView = null;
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
                    mc.mouseHelper.grabMouse();
                } catch (Throwable ignored) {
                }
            }
            prevMouseGrabbed = null;
        }
    }

    /** 读取并推进槽位号，返回本次拍照的新站位。速度优先固定在基准点；质量优先才换槽位。 */
    private Vec3d nextSpawnPos() {
        if (!ExporterConfig.get().voidCaptureQuality) {
            return SPAWN;
        }
        int slot = readSlot();
        writeSlot(slot + 1);
        double x = 0.5D + (slot % 32) * SLOT_SPACING;
        double z = 0.5D + (slot / 32) * SLOT_SPACING;
        double y = SPAWN.y + (slot % 4) * 16.0D;
        return new Vec3d(x, y, z);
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

    // ==================== 渲染阶段 ====================

    /** 由 Forge 的 RenderWorldLastEvent 转发；保留签名以兼容加载器，不再读取游戏主画面。 */
    public void onRenderWorldLast(float partialTicks) {
        // 旧方案是在这个阶段抓主帧缓冲（虚空拍照）。
        // 现在改为虚空真实生成 + 单实体离屏渲染，不再读取游戏主画面。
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
        // 鐩爣瀹炰綋蹇呴』鍦ㄥ満锛氫笉鍦ㄥ満鏃惰繖涓€甯у彧鍙兘鏄満鏅畫鐣欙紙涓婁竴鍙疄浣?绌鸿儗鏅級
        if (spawnedId == null) {
            fail(current, "target not spawned");
            return;
        }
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
        // 拍完不立刻删除：留在虚空让实体自然下落 3 秒，再按槽位清理；
        // 玩家继续留在虚空，下一只直接换机位，只有导出结束/取消/失败才回主世界
        releaseForDisposal();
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
            fail(current, "create entity failed: " + t);
            return null;
        }
        if (e == null) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {}", target.id);
            fail(current, "create entity failed");
            return null;
        }
        // 1.13.2 的 EntityFallingBlock(World) 构造器不初始化方块状态，加入世界后
        // 同步 spawn 数据时会因状态为空 NPE；模组子类同样受影响，不能只判断精确类。
        e = fixFallingBlockState(level, e);
        e.setLocationAndAngles(spawnPos.x, spawnPos.y, spawnPos.z, 0.0F, 0.0F);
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
        // 通用初始化钩子：部分模组实体不在构造器里准备核心数据，而是提供无参 initData()，
        // 必须调用后才能安全 tick（例如载具的 OBB/部件结构）。
        invokeInitDataHook(e);
        // 模组实体的无参构造器可能留下必填字段为空，一进世界 tick 就 NPE。
        // 先 try/catch 预 tick 一次，异常则放弃虚空拍照，交给离屏渲染兜底。
        try {
            e.tick();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] pre-tick failed: {} ({})", target.id, t.toString());
            fail(current, "pre-tick failed: " + t);
            return null;
        }
        // FML 会用实体 NBT 生成跨端 spawn 消息，写入即抛异常会导致消息截断。
        try {
            e.writeWithoutTypeId(new net.minecraft.nbt.NBTTagCompound());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] NBT probe failed: {} ({})", target.id, t.toString());
            fail(current, "NBT probe failed: " + t);
            return null;
        }
        e.setLocationAndAngles(spawnPos.x, spawnPos.y, spawnPos.z, 0.0F, 0.0F);
        // 召唤前先落盘会话标记：若接下来客户端崩溃，下次启动就能隔离该类型并清理残留
        writeSessionMarker(target.entityClass.getName(), e);
        if (!level.spawnEntity(e)) {
            clearSessionMarkerFor(e.getUniqueID());
            ExporterLog.LOG.warn("[VoidCap] spawnEntity refused: {}", target.id);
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

    /**
     * 下落方块实体的方块状态在无参构造器里是空的，模组子类也一样。
     * 直接写父类字段，保留子类类型；反射失败时对原版类用带状态的构造器重建兜底。
     */
    private Entity fixFallingBlockState(WorldServer level, Entity e) {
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
            return new EntityFallingBlock(level, spawnPos.x, spawnPos.y, spawnPos.z,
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

    /** 导出结束：把虚空维度和 End 兜底里残留的临时实体全部清掉。 */
    private void scheduleClearVoidScene() {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getIntegratedServer();
        if (server == null) {
            return;
        }
        final Set<UUID> ids = new HashSet<>(tempIds);
        server.addScheduledTask(() -> {
            try {
                WorldServer level = VoidDimension.world(server);
                if (level != null) {
                    clearTempEntities(level);
                }
                // End 兜底：只清本次运行记录过的 UUID，绝不扫玩家可能路过的 End
                WorldServer end = server.getWorld(DimensionType.THE_END);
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
        spawnedEntityId = -1;
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getIntegratedServer();
        if (id == null || server == null) {
            clearSessionMarker();
            return;
        }
        tempIds.remove(id);
        clearSessionMarkerFor(id);
        server.addScheduledTask(() -> {
            try {
                discardEntityEverywhere(server, id);
            } catch (Throwable ignored) {
            }
        });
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
        final MinecraftServer server = Minecraft.getInstance().getIntegratedServer();
        if (server != null) {
            server.addScheduledTask(() -> {
                try {
                    WorldServer level = VoidDimension.world(server);
                    Entity e = level == null ? null : level.getEntityFromUuid(id);
                    if (e != null) {
                        e.setNoGravity(false);
                        e.setInvulnerable(false);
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
                    spawnPos.x, spawnPos.y, spawnPos.z));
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
        final MinecraftServer server = Minecraft.getInstance().getIntegratedServer();
        if (server == null) {
            synchronized (disposals) {
                disposals.addAll(due);
            }
            return;
        }
        for (final Disposal d : due) {
            server.addScheduledTask(() -> {
                try {
                    discardSlot(server, d);
                } catch (Throwable ignored) {
                }
                tempIds.remove(d.id);
                clearSessionMarkerFor(d.id);
            });
        }
    }

    /** 3 秒后按槽位清理：删除该 UUID，并清掉半径 128 内残留的非玩家实体。 */
    private static void discardSlot(MinecraftServer server, Disposal d) {
        WorldServer level = VoidDimension.world(server);
        if (level != null) {
            removeEntityByUuid(level, d.id);
            purgeNear(level, d.id, d.x, d.y, d.z);
        }
        WorldServer end = server.getWorld(DimensionType.THE_END);
        if (end != null) {
            removeEntityByUuid(end, d.id);
        }
    }

    /** 清理槽位附近除玩家外的实体；只用于虚空/End 兜底，不会扫主世界。 */
    private static void purgeNear(WorldServer level, UUID keep, double x, double y, double z) {
        double radiusSq = CLEAN_RADIUS * CLEAN_RADIUS;
        List<Entity> extras = new ArrayList<>();
        for (Entity e : new ArrayList<>(level.loadedEntityList)) {
            if (e instanceof EntityPlayerMP) {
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
            e.remove();
        }
    }

    /** 导出结束/取消/失败时立刻处理所有未到期的延迟清理。 */
    private void discardAllPending() {
        List<Disposal> pending;
        synchronized (disposals) {
            pending = new ArrayList<>(disposals);
            disposals.clear();
        }
        final MinecraftServer server = Minecraft.getInstance().getIntegratedServer();
        if (server == null) {
            for (Disposal d : pending) {
                tempIds.remove(d.id);
                clearSessionMarkerFor(d.id);
            }
            return;
        }
        for (final Disposal d : pending) {
            tempIds.remove(d.id);
            clearSessionMarkerFor(d.id);
            server.addScheduledTask(() -> {
                try {
                    discardEntityEverywhere(server, d.id);
                } catch (Throwable ignored) {
                }
            });
        }
    }

    private static void discardEntityEverywhere(MinecraftServer server, UUID id) {
        WorldServer level = VoidDimension.world(server);
        if (level != null) {
            removeEntityByUuid(level, id);
        }
        WorldServer end = server.getWorld(DimensionType.THE_END);
        if (end != null) {
            removeEntityByUuid(end, id);
        }
    }

    private static void removeEntityByUuid(WorldServer level, UUID id) {
        Entity e = level.getEntityFromUuid(id);
        if (e != null) {
            e.remove();
            return;
        }
        for (Entity candidate : new ArrayList<>(level.loadedEntityList)) {
            if (id.equals(candidate.getUniqueID())) {
                candidate.remove();
                return;
            }
        }
    }

    private static void clearTempEntities(WorldServer level) {
        List<Entity> extras = new ArrayList<>();
        for (Entity e : new ArrayList<>(level.loadedEntityList)) {
            if (!(e instanceof EntityPlayerMP)) {
                extras.add(e);
            }
        }
        for (Entity e : extras) {
            e.remove();
        }
    }

    /** 启动时若发现上次会话标记：隔离该实体类型，并按记录位置清理虚空/End 残留。 */
    private boolean recoverInterruptedCapture() {
        final MinecraftServer server = Minecraft.getInstance().getIntegratedServer();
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
        server.addScheduledTask(() -> {
            try {
                WorldServer level = VoidDimension.world(server);
                if (level != null) {
                    purgeNear(level, entityType, x, y, z);
                    if (markerId != null) {
                        removeEntityByUuid(level, markerId);
                    }
                }
                WorldServer end = server.getWorld(DimensionType.THE_END);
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
        for (Entity e : new ArrayList<>(level.loadedEntityList)) {
            if (e instanceof EntityPlayerMP) {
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
            e.remove();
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
