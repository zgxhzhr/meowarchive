package io.github.zgxhzhr.meowarchive.exporter.render;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.CameraType;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;

/**
 * 虚空实体拍照：把目标实体真正生成在自建虚空维度的固定机位前，
 * 由游戏完整渲染管线绘制，然后在世界渲染阶段读回帧缓冲。
 *
 * <p>Forge 1.17.1 没有“实体渲染后”的阶段事件，只有 {@code RenderWorldLastEvent}。
 * 该帧里天空/雾已经画进缓冲，直接读会把它们一起抠出来，所以这一版额外提供
 * “清屏后手动重绘目标实体”的兜底路径：只要本帧没有经历过实体前的清屏
 * （Fabric 会经历，Forge 不会），就在 AFTER_LEVEL 里清空颜色/深度缓冲，
 * 再用事件提供的矩阵手动画一次目标实体。
 */
public final class VoidEntityCapture implements EntityCapture.Backend {

    public static final VoidEntityCapture INSTANCE = new VoidEntityCapture();

    private static final ResourceKey<Level> VOID_KEY =
            ResourceKey.create(Registry.DIMENSION_REGISTRY, new ResourceLocation("meowarchive", "meow_world"));
    private static final ResourceKey<Level> END_FALLBACK_KEY =
            ResourceKey.create(Registry.DIMENSION_REGISTRY, new ResourceLocation("minecraft", "the_end"));

    /** 实体站位（虚空维度内固定点）。 */
    private static final Vec3 SPAWN = new Vec3(0.5, 129.0, 0.5);
    /** 相机基准朝向：面向 -Z（实体在正前方）。 */
    private static final float CAM_YAW = 180.0F;
    /** 虚空生成渲染实体图标时的斜视角与俯视角度，避免只看到正面。 */
    private static final float LIVE_RENDER_YAW_DEG = 40.0F;
    private static final float LIVE_RENDER_PITCH_DEG = -20.0F;
    /** 水平偏角：绕实体转一点，避免完全正对，侧面细节更清楚。 */
    private static final double CAM_YAW_OFFSET_DEG = 25.0;
    /** 俯视角度：镜头抬高一点，能看到顶面细节。 */
    private static final double CAM_ELEVATION_DEG = 15.0;
    /** 首次进入维度的等待 tick 数（等维度切换+区块）。 */
    private static final int WAIT_DIMENSION = 30;
    /** 后续实体的等待 tick 数（等实体同步）。 */
    private static final int WAIT_ENTITY = 3;
    /** 捕获超时（tick），超时后放弃并回退离屏渲染。 */
    private static final int FAILSAFE = 160;
    /** 目标实体出场即死时，最多重新召唤的次数。 */
    private static final int MAX_RESPAWNS = 8;
    /** 客户端还没收到目标实体时，每次多等 5 tick，最多再等 MAX_SYNC_WAITS 轮。 */
    private static final int MAX_SYNC_WAITS = 6;
    /** 抓拍时锁定的 FOV，避免玩家 FOV 设置改变构图。 */
    private static final int CAPTURE_FOV = 70;
    private static final String POSITION_FILE = "meowarchive-void-position.json";
    private static final String SESSION_FILE = "meowarchive-void.json";
    private static final String QUARANTINE_FILE = "meowarchive-void-quarantine.json";
    /** 临时实体统一标签：即使实体误入其它维度，也只清理由虚空拍摄生成的实体。 */
    private static final String TEMP_TAG = "meowarchive_void_temp";
    /** 每次拍照使用新的水平位置，避免复用上次可能残留坏实体的区块。 */
    private static final double SLOT_SPACING = 512.0;
    /** 拍完先让实体掉落一段时间，再尝试清除。 */
    private static final long DISPOSE_DELAY_MS = 3000L;
    /** 场景清理半径；小于槽位间距，避免误删其它槽位正在掉落的实体。 */
    private static final double CLEAN_RADIUS = 128.0;

    /** 已拍完、等待掉落后再清理的实体。 */
    private static final class Disposal {
        final UUID id;
        final long dueAt;
        final Vec3 pos;

        Disposal(UUID id, long dueAt, Vec3 pos) {
            this.id = id;
            this.dueAt = dueAt;
            this.pos = pos;
        }
    }

    private enum Phase { IDLE, WAIT_SYNC, READY, DONE, FAILED }

    private volatile Phase phase = Phase.IDLE;
    private volatile EntityType<?> current;
    private EntityType<?> failedFor;
    private int ticksLeft;
    private int failsafe;
    private volatile UUID spawnedId;
    /** 服务端实体网络 id，用来确认客户端已经收到目标实体再抓帧。 */
    private volatile int spawnedNetId = -1;
    private int syncWaits;
    /** 抓拍所用玩家：认主类实体需要它当主人，否则会自毁。 */
    private volatile UUID camPlayerId;
    /** 目标实体消失后的重新召唤次数。 */
    private int respawns;
    /** 场景清理节流计数（每 2 tick 清一次非目标实体）。 */
    private int cleanCooldown;
    /** 已拍完、等待掉落后再清理的实体。 */
    private final List<Disposal> pendingDisposals = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** 启动恢复只尝试一次；服务端未就绪时保持 false，下一 tick 重试。 */
    private boolean startupChecked;
    private BufferedImage hiRes;
    /** 当前虚空实体同步后是否已经等过 2 tick 的初始化缓冲。 */
    private boolean liveSettlePending;
    /** 当前实体渲染器是否响应原版水平朝向；null 表示还没探测。 */
    private Boolean liveOrientationResponsive;
    /** 候选图：取“含半透明像素优先、面积次之”的最佳一张。 */
    private BufferedImage bestImg;
    private int bestScore = -1;
    private int bestSemi;
    private final Map<Integer, BufferedImage> cache = new HashMap<>();

    /** 是否已经切到虚空维度并把玩家机位摆好。 */
    private boolean sceneReady;

    /** 当前这次拍照的实体站位；每次拍照都会换到新的槽位。 */
    private volatile Vec3 spawnPos = SPAWN;
    /** 客户端侧的目标实体引用，供 Forge 的“手动重绘”使用。 */
    private Entity clientTarget;

    /** 拍照期间临时关闭的云设置，拍完还原。 */
    private CloudStatus prevClouds;

    /** 拍照期间临时把画面模式降到 Fancy，拍完还原。 */
    private GraphicsStatus prevGraphics;
    /** 拍照期间需要临时关掉的 F3+B 碰撞箱开关，null 表示未改动。 */
    private Boolean prevHitboxes;

    /** 机位（脚底坐标）与俯仰，供重新传送时复用。 */
    private volatile Vec3 camPos;
    private volatile float camPitch;
    private volatile float camYaw = CAM_YAW;
    /** 机位漂移后重新传送的次数上限。 */
    private int reteleports;

    /** 抓拍期间临时锁定的相机类型、FOV、动态 FOV 和视角摇晃，结束还原。 */
    private CameraType prevCameraType;
    private Double prevFov;
    private Float prevFovEffectScale;
    private Boolean prevBobView;
    private Boolean prevMouseGrabbed;

    private static final Gson GSON = new Gson();

    /** 临时开启飞行前保存的玩家能力，用于还原。 */
    private boolean abilitiesSaved;
    private boolean prevMayFly;
    private boolean prevFlying;

    /** 玩家原始状态，用于 reset() 还原。 */
    private boolean playerSaved;
    private Vec3 playerPos = new Vec3(0.0, 0.0, 0.0);
    private float playerYaw;
    private float playerPitch;
    private ResourceKey<Level> playerDim;

    /** 抓拍时把虚空维度固定为白天，reset 时还原原时间。 */
    private boolean dayTimeSaved;
    private long prevDayTime;

    private VoidEntityCapture() {
    }

    // ==================== Backend ====================

    @Override
    public synchronized BufferedImage poll(EntityType<?> type, int size) {
        if (phase == Phase.DONE) {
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
        }
        if (phase == Phase.FAILED) {
            if (Objects.equals(failedFor, type)) {
                return null; // 已判定失败：交给上层回退离屏渲染
            }
            begin(type);
            return null;
        }
        if (phase == Phase.IDLE) {
            begin(type);
            return null;
        }
        if (phase == Phase.READY) {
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
        }
        return null; // WAIT_SYNC：还在等实体同步到客户端
    }

    /**
     * 虚空生成 + 单实体导出逻辑：直接对客户端已经同步到的真实实体调用离屏渲染。
     * 这样模组的实体生成/同步初始化都会正常执行（模型实例、部件、显示数据等）。
     */
    private BufferedImage renderLive(EntityType<?> type, int size) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || spawnedNetId < 0) {
            return null;
        }
        Entity entity = mc.level.getEntity(spawnedNetId);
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
    private static BufferedImage renderLiveOnce(EntityType<?> type, Entity entity, int size,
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
    public synchronized boolean isFailed(EntityType<?> type) {
        return phase == Phase.FAILED && Objects.equals(failedFor, type);
    }

    @Override
    public synchronized void reset() {
        restoreView();
        discardSpawned();
        discardPendingNow();
        scheduleClearVoidScene();
        restoreDayTime();
        restorePlayer();
        restoreClouds();
        restoreGraphics();
        restoreHitboxes();
        sceneReady = false;
        clientTarget = null;
        phase = Phase.IDLE;
        current = null;
        failedFor = null;
        hiRes = null;
        cache.clear();
    }

    // ==================== 启动一次捕获 ====================

    private void begin(EntityType<?> type) {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null || mc.level == null || mc.player == null) {
            fail(type, "no server/level/player");
            return;
        }
        if (server.getLevel(VOID_KEY) == null) {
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
            Entity probe = type.create(mc.level);
            if (probe == null) {
                fail(type, "probe create returned null");
                return;
            }
            if (mc.getEntityRenderDispatcher().getRenderer(probe) == null) {
                fail(type, "no client renderer");
                return;
            }
        } catch (Throwable t) {
            fail(type, "probe failed: " + t);
            return;
        }
        // 不再用裸实体离屏预渲染当探针：很多模组实体裸建时渲染必失败
        // （如载具要等真实生成同步后才初始化模型），但它们真实生成后能正常渲染。
        // 这里只保留上面的客户端渲染器存在性检查，渲染失败会在真实生成后的渲染阶段处理。
        current = type;
        hiRes = null;
        bestImg = null;
        bestScore = -1;
        bestSemi = 0;
        cache.clear();
        failsafe = 0;
        reteleports = 0;
        respawns = 0;
        syncWaits = 0;
        spawnedNetId = -1;
        liveSettlePending = true;
        liveOrientationResponsive = null;
        clientTarget = null;
        switchToFancy();
        suppressClouds();
        suppressHitboxes();
        // 速度优先固定在基准点；质量优先每次换一个槽位
        final Vec3 pos = nextSpawnPos();
        spawnPos = pos;
        ticksLeft = (!ExporterConfig.get().voidCaptureQuality && sceneReady)
                ? WAIT_ENTITY : WAIT_DIMENSION;
        phase = Phase.WAIT_SYNC;
        // 抓拍期间锁定第一人称/FOV/动态 FOV/bobView，避免玩家设置改变构图
        lockView();

        final UUID playerId = mc.player.getUUID();
        camPlayerId = playerId;
        final boolean needTeleport = !sceneReady;
        server.execute(() -> {
            try {
                ServerLevel voidLevel = server.getLevel(VOID_KEY);
                if (voidLevel == null) {
                    return;
                }
                ServerPlayer sp = server.getPlayerList().getPlayer(playerId);
                if (sp == null) {
                    return;
                }
                // 固定白天：部分渲染器按世界光照重设 lightmap，夜间会把实体压黑
                if (!dayTimeSaved) {
                    dayTimeSaved = true;
                    prevDayTime = voidLevel.getDayTime();
                }
                voidLevel.setDayTime(6000L);
                // 先清掉新槽位附近上次崩溃/异常退出可能残留的实体
                purgeNear(voidLevel, pos, CLEAN_RADIUS);
                // 1) 生成目标实体
                Entity e = spawnTarget(voidLevel, sp);
                if (e == null) {
                    return;
                }
                // 上一只实体或本次出场可能已经在场景里留下召唤物/区域效果云/闪电
                clearStrayEntities(voidLevel, pos, CLEAN_RADIUS);

                // 2) 首次进入时保存玩家状态与能力
                if (needTeleport && !playerSaved) {
                    playerSaved = true;
                    playerPos = sp.position();
                    playerYaw = sp.getYRot();
                    playerPitch = sp.getXRot();
                    playerDim = sp.getLevel().dimension();
                }
                if (!abilitiesSaved) {
                    abilitiesSaved = true;
                    prevMayFly = sp.getAbilities().mayfly;
                    prevFlying = sp.getAbilities().flying;
                }
                sceneReady = true;
                // 按实体尺寸算机位：保证整只实体都进画面，不会被裁掉半截
                double h = Math.max(0.6, e.getBbHeight());
                double wid = Math.max(0.6, e.getBbWidth());
                double dist = Math.max(2.4, Math.max(h, wid) * 1.9 + 0.8);
                double centerY = pos.y + h * 0.5;
                // 绕实体偏转一点 + 抬高俯视，比正对更能看清侧面与顶面细节
                double yawRad = Math.toRadians(CAM_YAW_OFFSET_DEG);
                double camX = pos.x + dist * Math.sin(yawRad);
                double camZ = pos.z + dist * Math.cos(yawRad);
                float yaw = (float) (CAM_YAW - CAM_YAW_OFFSET_DEG);
                double eyeY = centerY + dist * Math.tan(Math.toRadians(CAM_ELEVATION_DEG));
                float pitch = (float) CAM_ELEVATION_DEG;
                // teleportTo 的 y 是脚底，摄像机会落在脚底上方一个眼高的位置。
                // 必须先把眼高扣掉，否则镜头比计算位置高，大实体底部会被裁出画面。
                double feetY = eyeY - sp.getEyeHeight();
                camPos = new Vec3(camX, feetY, camZ);
                camPitch = pitch;
                camYaw = yaw;
                sp.setNoGravity(true);
                sp.setDeltaMovement(new Vec3(0.0, 0.0, 0.0));
                sp.fallDistance = 0.0F;
                // 玩家实体的 noGravity 不会同步给客户端，客户端仍按重力下坠，
                // 所以必须临时开启飞行能力，并同步给客户端。
                sp.getAbilities().mayfly = true;
                sp.getAbilities().flying = true;
                sp.teleportTo(voidLevel, camX, feetY, camZ, yaw, pitch);
                sp.onUpdateAbilities();
                ExporterLog.LOG.info("[VoidCap] camera h={} dist={} eyeY={} yaw={} pitch={}",
                        h, dist, eyeY, yaw, pitch);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] spawn runnable failed: {}", t.toString());
            }
        });
        ExporterLog.LOG.info("[VoidCap] begin {} wait={}", type, ticksLeft);
    }

    private synchronized void fail(EntityType<?> type, String reason) {
        ExporterLog.LOG.warn("[VoidCap] give up {}: {}", type, reason);
        phase = Phase.FAILED;
        failedFor = type;
        restoreView();
        discardSpawned();
    }

    // ==================== tick ====================

    public void onClientTick() {
        if (!startupChecked) {
            startupChecked = recoverFromCrash();
        }
        processPendingDisposals();
        if (phase != Phase.WAIT_SYNC) {
            return;
        }
        // 抓拍期间场景要干净：实体出场常会顺带召唤仆从、生成区域效果云/闪电，
        // 还会冒粒子。这些内容留在画面里会污染当前这张、甚至下一张图标。
        clearClientPollution();
        refreshClientTarget();
        cleanCooldown++;
        if (ExporterConfig.get().voidCaptureQuality || cleanCooldown % 2 == 0) {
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
                if (mc.level == null || !VOID_KEY.equals(mc.level.dimension())) {
                    fail(current, "not in void dimension: "
                            + (mc.level == null ? "null" : mc.level.dimension()));
                    return;
                }
                // 新槽位首次进入时，客户端可能还没收到实体。没收到就继续等，
                // 否则抓到的是一张空帧，重试也救不回来。
                if (spawnedNetId < 0) {
                    fail(current, "target never spawned");
                    return;
                }
                if (mc.level.getEntity(spawnedNetId) == null) {
                    if (syncWaits < MAX_SYNC_WAITS) {
                        syncWaits++;
                        ticksLeft = 5;
                        ExporterLog.LOG.info("[VoidCap] waiting for client entity {}/{}",
                                syncWaits, MAX_SYNC_WAITS);
                        return;
                    }
                    // 瀹㈡埛绔缁堟病鏀跺埌鐩爣瀹炰綋锛氭鏃舵姄鍒扮殑蹇呯劧鏄満鏅畫鐣欙紝鐩存帴鏀惧純
                    fail(current, "client entity missing");
                    return;
                }
                // 客户端若在传送后下坠过，机位会偏低，先拉回原点再抓帧
                Vec3 cam = camPos;
                if (cam != null && mc.player != null
                        && mc.player.position().distanceToSqr(cam) > 4.0) {
                    if (reteleports < 3) {
                        reteleports++;
                        ExporterLog.LOG.warn("[VoidCap] camera drifted ({}), re-teleport #{}",
                                mc.player.position(), reteleports);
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
                // 进入 READY 的这一帧回正一次；鼠标已释放，后续不会漂移
                if (mc.player != null) {
                    mc.player.setYRot(camYaw);
                    mc.player.setXRot(camPitch);
                    mc.player.setYHeadRot(camYaw);
                }
                ExporterLog.LOG.info("[VoidCap] ready to render live entity {}", current);
            }
        }
    }

    /** 在客户端世界里找到刚同步过来的目标实体，供手动重绘使用。 */
    private void refreshClientTarget() {
        Minecraft mc = Minecraft.getInstance();
        EntityType<?> type = current;
        if (mc.level == null || type == null) {
            return;
        }
        if (clientTarget != null && !clientTarget.isRemoved()
                && clientTarget.getType() == type) {
            return;
        }
        Entity found = null;
        double best = Double.MAX_VALUE;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e.getType() != type) {
                continue;
            }
            double d = e.position().distanceToSqr(SPAWN);
            if (d < best) {
                best = d;
                found = e;
            }
        }
        clientTarget = found;
    }

    /** 把玩家重新摆回机位（服务端执行）。 */
    private void teleportCamera() {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        Vec3 pos = camPos;
        float pitch = camPitch;
        float yaw = camYaw;
        if (server == null || mc.player == null || pos == null) {
            return;
        }
        final UUID playerId = mc.player.getUUID();
        server.execute(() -> {
            try {
                ServerLevel voidLevel = server.getLevel(VOID_KEY);
                ServerPlayer sp = server.getPlayerList().getPlayer(playerId);
                if (voidLevel == null || sp == null) {
                    return;
                }
                sp.setNoGravity(true);
                sp.setDeltaMovement(new Vec3(0.0, 0.0, 0.0));
                sp.fallDistance = 0.0F;
                sp.getAbilities().mayfly = true;
                sp.getAbilities().flying = true;
                sp.teleportTo(voidLevel, pos.x, pos.y, pos.z, yaw, pitch);
                sp.onUpdateAbilities();
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] re-teleport failed: {}", t.toString());
            }
        });
    }

    /** 抓拍期间锁定玩家视角相关设置，避免玩家设置改变构图。 */
    private void lockView() {
        Minecraft mc = Minecraft.getInstance();
        if (prevCameraType == null) {
            prevCameraType = mc.options.getCameraType();
        }
        if (prevFov == null) {
            prevFov = mc.options.fov;
        }
        if (prevFovEffectScale == null) {
            prevFovEffectScale = mc.options.fovEffectScale;
        }
        if (prevBobView == null) {
            prevBobView = mc.options.bobView;
        }
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        mc.options.fov = CAPTURE_FOV;
        mc.options.fovEffectScale = 0.0F;
        mc.options.bobView = false;
        // 释放鼠标，彻底屏蔽视角输入；比每 tick 回正便宜，也不需要 mixin
        if (prevMouseGrabbed == null) {
            prevMouseGrabbed = mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed();
            if (prevMouseGrabbed && mc.mouseHandler != null) {
                mc.mouseHandler.releaseMouse();
            }
        }
    }

    /** 恢复抓拍前的视角设置。 */
    private void restoreView() {
        Minecraft mc = Minecraft.getInstance();
        if (prevCameraType != null) {
            mc.options.setCameraType(prevCameraType);
            prevCameraType = null;
        }
        if (prevFov != null) {
            mc.options.fov = prevFov;
            prevFov = null;
        }
        if (prevFovEffectScale != null) {
            mc.options.fovEffectScale = prevFovEffectScale;
            prevFovEffectScale = null;
        }
        if (prevBobView != null) {
            mc.options.bobView = prevBobView;
            prevBobView = null;
        }
        if (prevMouseGrabbed != null) {
            if (prevMouseGrabbed && mc.mouseHandler != null) {
                mc.mouseHandler.grabMouse();
            }
            prevMouseGrabbed = null;
        }
    }

    // ==================== 渲染阶段 ====================

    /** 渲染阶段，由各加载器的世界渲染事件转发过来。 */
    public enum Stage { BEFORE_ENTITIES, AFTER_ENTITIES, AFTER_LEVEL }

    public void onRenderStage(Stage stage) {
        // 旧方案是在这个阶段抓主帧缓冲（虚空拍照）。
        // 现在改为虚空真实生成 + 单实体离屏渲染，不再读取游戏主画面。
    }

    public void onRenderStage(Stage stage, PoseStack pose, float partialTicks) {
        // 旧方案是在这个阶段抓主帧缓冲（虚空拍照）。
        // 现在改为虚空真实生成 + 单实体离屏渲染，不再读取游戏主画面。
    }

    /**
     * 清空颜色/深度缓冲后手动重绘目标实体（Forge 1.16.5 的兜底路径）。
     * 事件矩阵已经带好相机旋转，实体坐标按“世界坐标 - 相机坐标”传入即可。
     */
    private void renderTargetIntoCleanFrame(PoseStack pose, float partialTicks) {
        RenderSystem.clearColor(0.0F, 0.0F, 0.0F, 0.0F);
        RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT,
                Minecraft.ON_OSX);
        Entity target = clientTarget;
        if (target == null || target.isRemoved()) {
            refreshClientTarget();
            target = clientTarget;
        }
        if (pose == null || target == null || target.isRemoved()) {
            ExporterLog.LOG.warn("[VoidCap] manual re-render skipped (target={})", target);
            return;
        }
        try {
            Minecraft mc = mc();
            mc.renderBuffers().bufferSource().endBatch();
            Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
            mc.getEntityRenderDispatcher().render(target,
                    target.getX() - cam.x, target.getY() - cam.y, target.getZ() - cam.z,
                    target.getYRot(), partialTicks, pose,
                    mc.renderBuffers().bufferSource(), 0xF000F0);
            mc.renderBuffers().bufferSource().endBatch();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] manual re-render failed: {}", t.toString());
        }
    }

    private static Minecraft mc() {
        return Minecraft.getInstance();
    }

    /** 拍照期间关掉云，避免云铺满画面把包围盒撑到全屏。 */
    private void suppressClouds() {
        Minecraft mc = Minecraft.getInstance();
        if (prevClouds == null) {
            prevClouds = mc.options.renderClouds;
            if (prevClouds != CloudStatus.OFF) {
                mc.options.renderClouds = CloudStatus.OFF;
                ExporterLog.LOG.info("[VoidCap] clouds disabled during capture");
            }
        }
    }

    private void restoreClouds() {
        CloudStatus prev = prevClouds;
        prevClouds = null;
        if (prev != null) {
            Minecraft.getInstance().options.renderClouds = prev;
        }
    }

    /**
     * 关掉 F3+B 的碰撞箱：虚空拍照读的是主帧缓冲，碰撞箱线框会被当成实体像素导出，
     * 空实体也会因此被判定为“有图标”。
     */
    private void suppressHitboxes() {
        if (prevHitboxes != null) {
            return;
        }
        EntityRenderDispatcher dispatcher = Minecraft.getInstance().getEntityRenderDispatcher();
        prevHitboxes = dispatcher.shouldRenderHitBoxes();
        if (prevHitboxes) {
            dispatcher.setRenderHitBoxes(false);
            ExporterLog.LOG.info("[VoidCap] hitboxes disabled during capture");
        }
    }

    private void restoreHitboxes() {
        Boolean prev = prevHitboxes;
        prevHitboxes = null;
        if (prev != null && prev) {
            Minecraft.getInstance().getEntityRenderDispatcher().setRenderHitBoxes(true);
        }
    }

    /** 把 Fabulous 临时降到 Fancy，让实体半透明层直接进入主帧缓冲。 */
    private void switchToFancy() {
        Minecraft mc = Minecraft.getInstance();
        if (prevGraphics != null) {
            return;
        }
        if (mc.options.graphicsMode == GraphicsStatus.FABULOUS) {
            prevGraphics = GraphicsStatus.FABULOUS;
            mc.options.graphicsMode = GraphicsStatus.FANCY;
            ExporterLog.LOG.info("[VoidCap] graphics FABULOUS -> FANCY for capture");
        }
    }

    private void restoreGraphics() {
        GraphicsStatus prev = prevGraphics;
        prevGraphics = null;
        if (prev != null) {
            Minecraft.getInstance().options.graphicsMode = prev;
            ExporterLog.LOG.info("[VoidCap] graphics restored to {}", prev);
        }
    }

    /** 用当前帧缓冲尝试生成一张候选图，按“阶段优先级 + 半透明像素 + 像素数”择优。 */
    private void attempt(String stageName, int priority) {
        Minecraft mc = mc();
        try {
            int w = mc.getMainRenderTarget().width;
            int h = mc.getMainRenderTarget().height;
            ByteBuffer buf = MemoryUtil.memAlloc(w * h * 4);
            try {
                buf.clear();
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
                GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);

                // 背景是清成 alpha=0 的透明黑；读回的颜色已被 alpha 预乘过。
                // 玻璃/水这类低 alpha 图层直接看几乎不可见，所以先反预乘再把 alpha 提亮。
                BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                int minX = w, minY = h, maxX = -1, maxY = -1;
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
                        if (x < minX) minX = x;
                        if (y < minY) minY = y;
                        if (x > maxX) maxX = x;
                        if (y > maxY) maxY = y;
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
                int score = priority * 1_000_000_000
                        + (semiCount > 0 ? 500_000_000 : 0) + nonZero;
                if (score > bestScore) {
                    bestScore = score;
                    bestImg = img.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1);
                    bestSemi = semiCount;
                }
            } finally {
                MemoryUtil.memFree(buf);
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
        // 鐩爣瀹炰綋蹇呴』鍦ㄥ満锛氫笉鍦ㄥ満鏃惰繖涓€甯у彧鍙兘鏄満鏅畫鐣欙紙涓婁竴鍙疄浣?绌鸿儗鏅級
        if (spawnedId == null) {
            fail(current, "target not spawned");
            return;
        }
        phase = Phase.DONE;
        if (bestImg == null) {
            ExporterLog.LOG.warn("[VoidCap] no usable frame for {}", current);
            fail(current, "empty frame");
            return;
        }
        hiRes = bestImg;
        bestImg = null;
        ExporterLog.LOG.info("[VoidCap] captured {} bbox={}x{} semi={}", current,
                hiRes.getWidth(), hiRes.getHeight(), bestSemi);
        releaseForDisposal();
    }

    /** 把裁剪后的高清图按等比缩放放进 size×size 透明画布（四周留 6% 边距）。 */
    private synchronized BufferedImage scaleTo(int size) {
        BufferedImage src = hiRes;
        if (src == null || size <= 0) {
            return null;
        }
        double margin = size * 0.06;
        double box = size - margin * 2;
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

    /** 读取并推进槽位号，返回本次拍照的新站位。速度优先固定在基准点；质量优先才换槽位。 */
    private Vec3 nextSpawnPos() {
        if (!ExporterConfig.get().voidCaptureQuality) {
            return SPAWN;
        }
        int slot = readSlot();
        writeSlot(slot + 1);
        double x = 0.5 + (slot % 32) * SLOT_SPACING;
        double z = 0.5 + (slot / 32) * SLOT_SPACING;
        double y = SPAWN.y + (slot % 4) * 16.0;
        return new Vec3(x, y, z);
    }

    private int readSlot() {
        Path path = configDir().resolve(POSITION_FILE);
        if (!Files.isRegularFile(path)) {
            return 0;
        }
        try {
            JsonObject json = GSON.fromJson(
                    new String(Files.readAllBytes(path), StandardCharsets.UTF_8), JsonObject.class);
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
            Path path = configDir().resolve(POSITION_FILE);
            Files.createDirectories(path.getParent());
            Files.write(path, GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write position counter failed: {}", t.toString());
        }
    }

    // ==================== 拍后掉落 / 延迟清理 ====================

    /** 拍完不立刻删除，先让实体自然掉落 3 秒，再按槽位清理。 */
    private void releaseForDisposal() {
        UUID id = spawnedId;
        spawnedId = null;
        spawnedNetId = -1;
        if (id == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }
        final Vec3 pos = spawnPos;
        server.execute(() -> {
            ServerLevel level = server.getLevel(VOID_KEY);
            if (level == null) {
                return;
            }
            Entity e = level.getEntity(id);
            if (e == null) {
                clearSessionMarkerIf(id);
                return;
            }
            e.setInvulnerable(false);
            e.setNoGravity(false);
            e.setDeltaMovement(Vec3.ZERO);
            pendingDisposals.add(new Disposal(id, System.currentTimeMillis() + DISPOSE_DELAY_MS, pos));
        });
    }

    private void processPendingDisposals() {
        if (pendingDisposals.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }
        long now = System.currentTimeMillis();
        List<Disposal> due = new ArrayList<>();
        for (Disposal d : pendingDisposals) {
            if (now >= d.dueAt) {
                due.add(d);
            }
        }
        if (due.isEmpty()) {
            return;
        }
        server.execute(() -> {
            for (Disposal d : due) {
                if (!pendingDisposals.remove(d)) {
                    continue;
                }
                ServerLevel level = server.getLevel(VOID_KEY);
                if (level != null) {
                    Entity e = level.getEntity(d.id);
                    if (e != null) {
                        e.discard();
                    }
                    // 延迟到期后按原槽位再清一次附近实体
                    purgeNear(level, d.pos, CLEAN_RADIUS);
                }
                clearSessionMarkerIf(d.id);
            }
        });
    }

    /** 导出结束 / 取消 / 失败时立刻清掉所有待清理实体。 */
    private void discardPendingNow() {
        if (pendingDisposals.isEmpty()) {
            return;
        }
        List<Disposal> all = new ArrayList<>(pendingDisposals);
        pendingDisposals.clear();
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            ServerLevel level = server.getLevel(VOID_KEY);
            if (level == null) {
                return;
            }
            for (Disposal d : all) {
                Entity e = level.getEntity(d.id);
                if (e != null) {
                    e.discard();
                }
            }
        });
    }

    private boolean isPendingDisposal(UUID id) {
        for (Disposal d : pendingDisposals) {
            if (d.id.equals(id)) {
                return true;
            }
        }
        return false;
    }

    // ==================== 崩溃恢复 / 会话标记 ====================

    /** 启动时发现上次会话标记：隔离该实体类型，清掉虚空和 End 里的残留。 */
    private boolean recoverFromCrash() {
        Path path = configDir().resolve(SESSION_FILE);
        if (!Files.isRegularFile(path)) {
            return true;
        }
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return false;
        }
        try {
            JsonObject json = GSON.fromJson(
                    new String(Files.readAllBytes(path), StandardCharsets.UTF_8), JsonObject.class);
            Vec3 center = spawnPos;
            if (json != null && json.has("entity")) {
                String entity = json.get("entity").getAsString();
                quarantine(entity);
                ExporterLog.LOG.warn("[VoidCap] previous session crashed while capturing {}; quarantined", entity);
            }
            if (json != null && json.has("x") && json.has("y") && json.has("z")) {
                center = new Vec3(json.get("x").getAsDouble(), json.get("y").getAsDouble(),
                        json.get("z").getAsDouble());
            }
            final Vec3 at = center;
            server.execute(() -> {
                ServerLevel level = server.getLevel(VOID_KEY);
                if (level != null) {
                    purgeNear(level, at, CLEAN_RADIUS);
                    purgeVoidScene(level);
                }
                ServerLevel end = server.getLevel(END_FALLBACK_KEY);
                if (end != null) {
                    List<Entity> extras = new ArrayList<>();
                    for (Entity e : end.getAllEntities()) {
                        if (!(e instanceof ServerPlayer) && e.getTags().contains(TEMP_TAG)) {
                            extras.add(e);
                        }
                    }
                    for (Entity e : extras) {
                        e.discard();
                    }
                }
            });
            Files.deleteIfExists(path);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] recover from crash failed: {}", t.toString());
            try {
                Files.deleteIfExists(path);
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    private void writeSessionMarker(EntityType<?> type, UUID id, Vec3 pos) {
        try {
            JsonObject json = new JsonObject();
            json.addProperty("entity", typeKey(type));
            json.addProperty("uuid", id.toString());
            json.addProperty("x", pos.x);
            json.addProperty("y", pos.y);
            json.addProperty("z", pos.z);
            json.addProperty("at", System.currentTimeMillis());
            Path path = configDir().resolve(SESSION_FILE);
            Files.createDirectories(path.getParent());
            Files.write(path, GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write session marker failed: {}", t.toString());
        }
    }

    private void clearSessionMarker() {
        try {
            Files.deleteIfExists(configDir().resolve(SESSION_FILE));
        } catch (Throwable ignored) {
        }
    }

    private void clearSessionMarkerIf(UUID id) {
        Path path = configDir().resolve(SESSION_FILE);
        if (!Files.isRegularFile(path)) {
            return;
        }
        try {
            JsonObject json = GSON.fromJson(
                    new String(Files.readAllBytes(path), StandardCharsets.UTF_8), JsonObject.class);
            if (json != null && json.has("uuid") && id.toString().equals(json.get("uuid").getAsString())) {
                Files.deleteIfExists(path);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean isQuarantined(EntityType<?> type) {
        String key = typeKey(type);
        for (String id : readQuarantine()) {
            if (id.equalsIgnoreCase(key)) {
                return true;
            }
        }
        return false;
    }

    private void quarantine(String entity) {
        try {
            List<String> ids = readQuarantine();
            for (String id : ids) {
                if (id.equalsIgnoreCase(entity)) {
                    return;
                }
            }
            ids.add(entity);
            JsonArray array = new JsonArray();
            for (String id : ids) {
                array.add(id);
            }
            Path path = configDir().resolve(QUARANTINE_FILE);
            Files.createDirectories(path.getParent());
            Files.write(path, GSON.toJson(array).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write quarantine failed: {}", t.toString());
        }
    }

    private List<String> readQuarantine() {
        List<String> ids = new ArrayList<>();
        Path path = configDir().resolve(QUARANTINE_FILE);
        if (!Files.isRegularFile(path)) {
            return ids;
        }
        try {
            JsonElement parsed = GSON.fromJson(
                    new String(Files.readAllBytes(path), StandardCharsets.UTF_8), JsonElement.class);
            if (parsed != null && parsed.isJsonArray()) {
                for (JsonElement element : parsed.getAsJsonArray()) {
                    if (element != null && !element.isJsonNull()) {
                        ids.add(element.getAsString());
                    }
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] read quarantine failed: {}", t.toString());
        }
        return ids;
    }

    private static String typeKey(EntityType<?> type) {
        return EntityType.getKey(type).toString();
    }

    private void purgeVoidScene(ServerLevel level) {
        List<Entity> extras = new ArrayList<>();
        for (Entity e : level.getAllEntities()) {
            if (!(e instanceof ServerPlayer)) {
                extras.add(e);
            }
        }
        for (Entity e : extras) {
            e.discard();
        }
    }

    private void purgeNear(ServerLevel level, Vec3 center, double radius) {
        UUID targetId = spawnedId;
        double r2 = radius * radius;
        List<Entity> extras = new ArrayList<>();
        for (Entity e : level.getAllEntities()) {
            if (e instanceof ServerPlayer) {
                continue;
            }
            if (e.position().distanceToSqr(center) > r2) {
                continue;
            }

            if (targetId != null && targetId.equals(e.getRootVehicle().getUUID())) {
                continue;
            }
            extras.add(e);
        }
        for (Entity e : extras) {
            e.discard();
        }
    }

    private static Path configDir() {
        return Services.PLATFORM.gameDir().resolve("config");
    }

    // ==================== 场景清理 / 保活 ====================

    /** 按原版召唤流程生成目标实体，并套上通用保活处理。 */
    private Entity spawnTarget(ServerLevel level, ServerPlayer owner) {
        EntityType<?> type = current;
        if (type == null) {
            return null;
        }
        Entity e;
        try {
            e = type.create(level);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {} ({})", type, t.toString());
            fail(current, "create entity failed: " + t);
            return null;
        }
        if (e == null) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {}", type);
            fail(current, "create entity failed");
            return null;
        }
        e = fixFallingBlockState(level, e);
        e.setPos(spawnPos.x, spawnPos.y, spawnPos.z);
        // 必须补上原版召唤流程里的 finalizeSpawn：很多模组实体在它里面初始化
        // 生命数/变体等状态（守护者使魔就在这里随机 1~5 条命），
        // 不调用的话实体带着默认 0 值出场，第一个 tick 就自杀。
        if (e instanceof Mob) {
            Mob mob = (Mob) e;
            try {
                mob.finalizeSpawn(level,
                        level.getCurrentDifficultyAt(e.blockPosition()),
                        MobSpawnType.COMMAND, null, null);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] finalizeSpawn failed: {}", t.toString());
            }
        }
        protectTarget(e, owner);
        // 通用初始化钩子：部分模组实体不在构造器里准备核心数据，而是提供无参 initData()，
        // 必须调用后才能安全 tick（例如载具的 OBB/部件结构）。
        invokeInitDataHook(e);
        // 有些模组实体的无参构造器会留下必填字段为空，一进世界 tick 就 NPE。
        // 先 try/catch 预 tick 一次，抛异常就放弃虚空拍照，交给离屏渲染兜底。
        try {
            e.tick();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] pre-tick failed: {} ({})", type, t.toString());
            return null;
        }
        // 跨端 spawn 消息由实体 NBT 生成，写入即抛异常会导致消息截断、客户端解包崩溃。
        try {
            e.saveWithoutId(new CompoundTag());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] NBT probe failed: {} ({})", type, t.toString());
            return null;
        }
        // 预 tick 可能移动/转向过实体，加入世界前复位
        e.setPos(spawnPos.x, spawnPos.y, spawnPos.z);
        e.setYRot(0.0F);
        e.setXRot(0.0F);
        e.setDeltaMovement(Vec3.ZERO);
        e.setOldPosAndRot();
        e.addTag(TEMP_TAG);
        // 先落标记再进世界：崩溃后下次启动能据此隔离类型并清理残留
        writeSessionMarker(type, e.getUUID(), spawnPos);
        if (!level.addFreshEntity(e)) {
            clearSessionMarker();
            ExporterLog.LOG.warn("[VoidCap] addFreshEntity refused: {}", type);
            // 瀹炰綋娌¤繘涓栫晫灏卞繀椤讳腑姝紝鍚﹀垯浼氭姄鍒板満鏅噷娈嬬暀鐨勫叾瀹冨疄浣?            fail(current, "addFreshEntity refused");
            return null;
        }
        spawnedId = e.getUUID();
        spawnedNetId = e.getId();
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
                ExporterLog.LOG.warn("[VoidCap] initData hook failed: {} ({})", e.getType(), t.toString());
                return;
            }
        }
    }

    /**
     * 下落方块实体的方块状态在无参构造器里可能是空的，模组子类也一样。
     * 直接写父类字段，保留子类类型；反射失败时对原版类用带方块状态的构造器重建兜底。
     */
    private Entity fixFallingBlockState(ServerLevel level, Entity e) {
        if (!(e instanceof FallingBlockEntity)) {
            return e;
        }
        FallingBlockEntity fb = (FallingBlockEntity) e;
        if (fb.getBlockState() != null) {
            return e;
        }
        for (String name : new String[]{"blockState", "field_175132_d"}) {
            try {
                Field f = FallingBlockEntity.class.getDeclaredField(name);
                f.setAccessible(true);
                f.set(fb, Blocks.SAND.defaultBlockState());
                return e;
            } catch (Throwable ignored) {
            }
        }
        if (e.getClass() == FallingBlockEntity.class) {
            try {
                Constructor<FallingBlockEntity> ctor = FallingBlockEntity.class.getDeclaredConstructor(
                        Level.class, double.class, double.class, double.class, BlockState.class);
                ctor.setAccessible(true);
                return ctor.newInstance(level, spawnPos.x, spawnPos.y, spawnPos.z,
                        Blocks.SAND.defaultBlockState());
            } catch (Throwable ignored) {
            }
        }
        return e;
    }

    /**
     * 抓拍期间让目标实体活着、不动、不消失、不带伤害效果。
     * 全部基于原版通用机制（Mob / LivingEntity），不针对任何模组。
     */
    private void protectTarget(Entity e, ServerPlayer owner) {
        e.setNoGravity(true);
        e.setPos(e.getX(), e.getY(), e.getZ());
        e.setDeltaMovement(new Vec3(0.0, 0.0, 0.0));
        e.setInvulnerable(true);
        e.clearFire();
        e.setRemainingFireTicks(0);
        if (e instanceof Mob) {
            Mob mob = (Mob) e;
            mob.setNoAi(true);
            mob.setPersistenceRequired();
            mob.setTarget(null);
        }
        if (e instanceof LivingEntity) {
            LivingEntity living = (LivingEntity) e;
            living.removeAllEffects();
            living.setHealth(living.getMaxHealth());
        }
    }

    /** 目标实体若在抓拍前就死了/消失了，立即补一只；超过上限则判定失败回退离屏。 */
    private void ensureTargetAlive(ServerLevel level, ServerPlayer owner) {
        UUID id = spawnedId;
        Entity target = id == null ? null : level.getEntity(id);
        if (target != null && !target.isRemoved() && target.isAlive()) {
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
    private void clearStrayEntities(ServerLevel level, Vec3 center, double radius) {
        UUID targetId = spawnedId;
        double r2 = radius * radius;
        List<Entity> extras = new ArrayList<>();
        for (Entity e : level.getAllEntities()) {
            if (e instanceof ServerPlayer) {
                continue;
            }
            if (e.position().distanceToSqr(center) > r2) {
                continue;
            }

            // getRootVehicle 对普通实体返回自身，对乘客返回载具根；
            // 这样目标实体自己的多部件/乘客不会被误删。
            if (targetId != null && targetId.equals(e.getRootVehicle().getUUID())) {
                continue;
            }
            extras.add(e);
        }
        for (Entity e : extras) {
            e.discard();
        }
        if (!extras.isEmpty()) {
            ExporterLog.LOG.info("[VoidCap] cleared {} stray entities near {}", extras.size(), center);
        }
    }

    private void scheduleCleanVoidEntities() {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            ServerLevel level = server.getLevel(VOID_KEY);
            if (level == null) {
                return;
            }
            clearStrayEntities(level, spawnPos, CLEAN_RADIUS);
            // 初始召唤任务可能还没执行，此时不要抢着补一只，避免双生
            if (spawnedId == null) {
                return;
            }
            ServerPlayer sp = camPlayerId == null ? null
                    : server.getPlayerList().getPlayer(camPlayerId);
            ensureTargetAlive(level, sp);
        });
    }

    /** 导出结束：把虚空维度里残留的临时实体全部清掉。 */
    private void scheduleClearVoidScene() {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            ServerLevel level = server.getLevel(VOID_KEY);
            if (level != null) {
                purgeVoidScene(level);
            }
            ServerLevel end = server.getLevel(END_FALLBACK_KEY);
            if (end != null) {
                List<Entity> extras = new ArrayList<>();
                for (Entity e : end.getAllEntities()) {
                    if (!(e instanceof ServerPlayer) && e.getTags().contains(TEMP_TAG)) {
                        extras.add(e);
                    }
                }
                for (Entity e : extras) {
                    e.discard();
                }
            }
            clearSessionMarker();
        });
    }

    /**
     * 清客户端粒子和闪电天光闪烁，避免污染抓拍画面。
     * 1.16.5 的 ParticleManager 没有清空入口，只能反射清内部队列。
     */
    private void clearClientPollution() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        try {
            clearParticles(mc.particleEngine);
            mc.level.setSkyFlashTime(0);
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private static void clearParticles(ParticleEngine engine) {
        try {
            Method m = ParticleEngine.class.getDeclaredMethod("clearParticles");
            m.setAccessible(true);
            m.invoke(engine);
            return;
        } catch (Throwable ignored) {
        }
        // 1.17.1：没有 clearParticles，直接清空内部粒子队列
        for (String name : new String[]{"particles", "particlesToAdd", "trackingEmitters"}) {
            try {
                Field field = ParticleEngine.class.getDeclaredField(name);
                field.setAccessible(true);
                Object value = field.get(engine);
                if (value instanceof Map) {
                    for (Object queue : ((Map<?, ?>) value).values()) {
                        if (queue instanceof Queue) {
                            ((Queue<?>) queue).clear();
                        }
                    }
                } else if (value instanceof Queue) {
                    ((Queue<?>) value).clear();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void discardSpawned() {
        UUID id = spawnedId;
        spawnedId = null;
        spawnedNetId = -1;
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (id == null) {
            // 没有本次召唤的实体；保留可能存在的崩溃标记，交给启动恢复处理
            return;
        }
        if (server == null) {
            // 服务端不可用，保留标记，下次启动由 recoverFromCrash 清理
            return;
        }
        server.execute(() -> {
            boolean cleared = false;
            try {
                ServerLevel lvl = server.getLevel(VOID_KEY);
                if (lvl != null) {
                    Entity e = lvl.getEntity(id);
                    if (e != null) {
                        e.discard();
                    }
                    cleared = true;
                } else {
                    ServerLevel end = server.getLevel(END_FALLBACK_KEY);
                    if (end != null) {
                        Entity e = end.getEntity(id);
                        if (e != null && e.getTags().contains(TEMP_TAG)) {
                            e.discard();
                        }
                        cleared = true;
                    }
                }
            } catch (Throwable ignored) {
            }
            if (cleared) {
                clearSessionMarkerIf(id);
            }
        });
    }

    /** 还原抓拍前虚空维度的时间。 */
    private void restoreDayTime() {
        if (!dayTimeSaved) {
            return;
        }
        dayTimeSaved = false;
        final long prev = prevDayTime;
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            try {
                ServerLevel level = server.getLevel(VOID_KEY);
                if (level != null) {
                    level.setDayTime(prev);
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
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) {
            return;
        }
        Vec3 pos = playerPos;
        float yaw = playerYaw;
        float pitch = playerPitch;
        ResourceKey<Level> dim = playerDim;
        UUID playerId = mc.player.getUUID();
        server.execute(() -> {
            try {
                ServerPlayer sp = server.getPlayerList().getPlayer(playerId);
                if (sp == null) {
                    return;
                }
                ServerLevel back = dim == null ? null : server.getLevel(dim);
                if (back != null) {
                    sp.teleportTo(back, pos.x, pos.y, pos.z, yaw, pitch);
                }
                sp.setNoGravity(false);
                if (restoreAbilities) {
                    sp.getAbilities().mayfly = mayFly;
                    sp.getAbilities().flying = flying;
                    sp.onUpdateAbilities();
                }
                ExporterLog.LOG.info("[VoidCap] player restored");
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] restore failed: {}", t.toString());
            }
        });
    }
}
