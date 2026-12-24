package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.CameraType;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 虚空实体拍照：把目标实体真正生成在自建虚空维度的固定机位前，
 * 由游戏完整渲染管线绘制，然后在世界渲染阶段回读到 CPU。
 *
 * <p>1.21.5 起世界画面由帧图（FrameGraph）绘制到主渲染目标，颜色回读走
 * {@link CommandEncoder#copyTextureToBuffer}，结果通过 GPU 回调交付，
 * 所以 {@link #poll} 在回调就绪前返回 null，调用方需要跳过本帧、不推进下一条。
 *
 * <p>逐帧状态机：
 * <pre>
 * IDLE/DONE --poll--> 生成实体+摆好机位 --WAIT_SYNC(若干 tick)--> READY
 * READY --after_sky(清背景)--> READY --after_entities/after_level(GPU 回读)--> DONE
 * </pre>
 */
public final class VoidEntityCapture implements EntityCapture.Backend {

    public static final VoidEntityCapture INSTANCE = new VoidEntityCapture();

    private static final ResourceKey<Level> VOID_KEY =
            ResourceKey.create(Registries.DIMENSION,
                    ResourceLocation.fromNamespaceAndPath("meowarchive", "meow_world"));
    private static final ResourceKey<Level> END_FALLBACK_KEY =
            ResourceKey.create(Registries.DIMENSION,
                    ResourceLocation.fromNamespaceAndPath("minecraft", "the_end"));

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
    /** 抓拍时锁定的 FOV，避免玩家 FOV 设置改变构图。 */
    private static final int CAPTURE_FOV = 70;
    /** 首次进入维度的等待 tick 数（等维度切换+区块）。 */
    private static final int WAIT_DIMENSION = 30;
    /** 后续实体的等待 tick 数（等实体同步）。 */
    private static final int WAIT_ENTITY = 3;
    /** 捕获超时（tick），超时后放弃并回退离屏渲染。 */
    private static final int FAILSAFE = 160;
    /** 客户端还没收到目标实体时，每次多等 5 tick，最多再等 MAX_SYNC_WAITS 轮。 */
    private static final int MAX_SYNC_WAITS = 6;
    /** 空帧/脏帧的最多重拍次数。 */
    private static final int MAX_ATTEMPTS = 6;
    /** 目标实体出场即死时，最多重新召唤的次数。 */
    private static final int MAX_RESPAWNS = 8;

    /** 一个像素固定 4 字节（RGBA8）。 */
    private static final int BYTES_PER_PIXEL = 4;

    private static final Gson GSON = new Gson();
    /** 临时实体统一标签：即使实体误入其它维度，也只清理由虚空拍摄生成的实体。 */
    private static final String TEMP_TAG = "meowarchive_void_temp";
    private static final String SESSION_FILE = "meowarchive-void.json";
    private static final String QUARANTINE_FILE = "meowarchive-void-quarantine.json";
    private static final String POSITION_FILE = "meowarchive-void-position.json";
    /** 每次拍照使用新的水平位置，避免复用上次可能残留坏实体的区块。 */
    private static final double SLOT_SPACING = 512.0;
    /** 拍完先让实体掉落一段时间，再尝试清除。 */
    private static final long DISPOSE_DELAY_MS = 3000L;
    /** 场景清理半径；小于槽位间距，避免误删其它槽位正在掉落的实体。 */
    private static final double CLEAN_RADIUS = 128.0;

    private enum Phase { IDLE, WAIT_SYNC, READY, CAPTURING, DONE, FAILED }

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

    /** 渲染阶段，由各加载器的世界渲染事件转发过来。 */
    public enum Stage { BEFORE_ENTITIES, AFTER_ENTITIES, AFTER_LEVEL }

    private volatile Phase phase = Phase.IDLE;
    private volatile EntityType<?> current;
    private EntityType<?> failedFor;
    /** 抓拍所用玩家：用于定位服务端玩家并摆放机位。 */
    private volatile UUID camPlayerId;
    /** 目标实体消失后的重新召唤次数。 */
    private int respawns;
    private int ticksLeft;
    private int failsafe;
    private int attempts;
    /** 速度优先沿用的清理节流计数。 */
    private int cleanCooldown;
    private volatile UUID spawnedId;
    /** 服务端实体网络 id，用来确认客户端已经收到目标实体再抓帧。 */
    private volatile int spawnedNetId = -1;
    private int syncWaits;
    /** clearParticles 在该版本已不存在，只能反射尝试。 */
    private static final Method CLEAR_PARTICLES = findClearParticles();
    private BufferedImage hiRes;
    /** 当前虚空实体同步后是否已经等过 2 tick 的初始化缓冲。 */
    private boolean liveSettlePending;
    /** 当前实体渲染器是否响应原版水平朝向；null 表示还没探测。 */
    private Boolean liveOrientationResponsive;
    /** 当前正在异步渲染的尺寸；-1 表示没有进行中的渲染。 */
    private int liveRenderSize = -1;
    /** 当前正在渲染的客户端真实实体引用（高版本 renderAsync 可能改动实体 id）。 */
    private Entity liveEntity;
    /** 异步实时渲染代号；切换实体或重置后旧回调直接丢弃。 */
    private long liveGen;
    /** 最近一次导出请求的图标尺寸，供 READY 状态启动渲染。 */
    private int lastRequestedSize = 128;
    private final Map<Integer, BufferedImage> cache = new HashMap<>();

    /** 是否已经切到虚空维度并把玩家机位摆好。 */
    private boolean sceneReady;

    /** 当前这次拍照的实体站位；每次拍照都会换到新的槽位。 */
    private volatile Vec3 spawnPos = SPAWN;

    /** 已拍完、等待掉落后再清理的实体。 */
    private final List<Disposal> pendingDisposals = new ArrayList<>();

    /** 启动恢复只尝试一次；服务端未就绪时保持 false，下一 tick 重试。 */
    private boolean startupChecked;

    /** 拍照期间临时关闭的云设置，拍完还原。 */
    private CloudStatus prevClouds;

    /** 拍照期间临时把画面模式降到 Fancy，让半透明层直接进入主帧缓冲。 */
    private GraphicsStatus prevGraphics;

    /** 拍照期间需要临时关掉的 F3+B 碰撞箱开关，null 表示未改动。 */
    private Boolean prevHitboxes;
    /** 拍照期间临时清零的交互距离，避免准星选中框混进帧里。 */
    private Double prevBlockReach;
    private Double prevEntityReach;

    /** 机位（脚底坐标）与俯仰，供重新传送时复用。 */
    private volatile Vec3 camPos;
    private volatile float camPitch;
    private volatile float camYaw = CAM_YAW;
    /** 机位漂移后重新传送的次数上限。 */
    private int reteleports;
    /** 抓拍期间临时锁定的相机类型、FOV、动态 FOV 和视角摇晃，结束还原。 */
    private CameraType prevCameraType;
    private Integer prevFov;
    private Double prevFovEffectScale;
    private Boolean prevBobView;
    private Boolean prevMouseGrabbed;

    /** 临时开启飞行前保存的玩家能力，用于还原。 */
    private boolean abilitiesSaved;
    private boolean prevMayFly;
    private boolean prevFlying;

    /** 玩家原始状态，用于 reset() 还原。 */
    private boolean playerSaved;
    private Vec3 playerPos = Vec3.ZERO;
    private float playerYaw;
    private float playerPitch;
    private ResourceKey<Level> playerDim;

    /** 抓拍时固定白天的原世界时间，reset 时还原。 */
    private boolean dayTimeSaved;
    private long prevDayTime;

    /** 当前这次 GPU 回读的代号；reset 后旧回调直接丢弃。 */
    private long captureGen;

    private VoidEntityCapture() {
    }

    // ==================== Backend ====================

        public synchronized BufferedImage poll(EntityType<?> type, int size) {
        lastRequestedSize = size;
        switch (phase) {
            case DONE -> {
                if (Objects.equals(current, type)) {
                    BufferedImage cached = cache.get(size);
                    if (cached != null) {
                        return cached;
                    }
                    startLiveRender(type, size);
                    return cache.get(size);
                }
                // 上一个实体已经渲染完，切到新实体前清掉现场
                discardSpawned();
                begin(type);
                return null;
            }
            case FAILED -> {
                if (Objects.equals(failedFor, type)) {
                    return null; // 已判定失败：交给上层回退离屏渲染
                }
                begin(type);
                return null;
            }
            case IDLE -> {
                begin(type);
                return null;
            }
            case READY -> {
                if (Objects.equals(current, type)) {
                    startLiveRender(type, size);
                    return cache.get(size);
                }
                return null;
            }
            case CAPTURING -> {
                if (Objects.equals(current, type)) {
                    startLiveRender(type, size);
                    return cache.get(size);
                }
                return null;
            }
            default -> {
                return null; // WAIT_SYNC：还在等实体同步到客户端
            }
        }
    }

        public synchronized boolean isPending() {
        return phase == Phase.WAIT_SYNC || phase == Phase.CAPTURING;
    }

    @Override
    public synchronized boolean isFailed(EntityType<?> type) {
        return phase == Phase.FAILED && Objects.equals(failedFor, type);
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

    /**
     * 虚空生成 + 单实体导出逻辑：对客户端已经同步到的真实实体异步离屏渲染。
     * 这样模组的实体生成/同步初始化都会正常执行（模型实例、部件、显示数据等）。
     */
    private void startLiveRender(EntityType<?> type, int size) {
        if (type == null || size <= 0 || !Objects.equals(current, type)) {
            return;
        }
        if (cache.containsKey(size)) {
            if (phase != Phase.FAILED) {
                phase = Phase.DONE;
            }
            return;
        }
        if (phase == Phase.CAPTURING && liveRenderSize == size) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        // 高版本单实体渲染可能会临时修改实体 id / 坐标，后续尺寸直接复用同一客户端实体引用
        Entity entity = liveEntity;
        if (entity == null || entity.isRemoved()) {
            if (mc.level == null || spawnedNetId < 0) {
                fail(type, "client entity missing at render");
                return;
            }
            entity = mc.level.getEntity(spawnedNetId);
            if (entity == null) {
                fail(type, "client entity missing at render");
                return;
            }
            liveEntity = entity;
        }
        final Entity renderEntity = entity;
        EntityIconRenderer.clearLastError();
        phase = Phase.CAPTURING;
        liveRenderSize = size;
        final long gen = ++liveGen;
        if (liveOrientationResponsive == null) {
            EntityRenderOptions desired = new EntityRenderOptions();
            desired.yaw = LIVE_RENDER_YAW_DEG;
            desired.pitch = LIVE_RENDER_PITCH_DEG;
            try {
                EntityIconRenderer.renderAsync(entity, size, desired, first ->
                        onLiveProbeFirst(gen, type, size, renderEntity, desired, first));
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] live render failed {} {}px: {}", type, size, t.toString());
                fail(type, "live render failed");
            }
        } else {
            renderLiveFinalAsync(gen, type, size, entity, liveOrientationResponsive);
        }
    }

    private void onLiveProbeFirst(long gen, EntityType<?> type, int size, Entity entity,
                                  EntityRenderOptions desired, BufferedImage first) {
        synchronized (this) {
            if (gen != liveGen || phase != Phase.CAPTURING || !Objects.equals(current, type)) {
                return;
            }
        }
        if (first != null) {
            EntityRenderOptions rotated = desired.copy();
            rotated.yaw = desired.yaw + 90.0F;
            try {
                EntityIconRenderer.renderAsync(entity, size, rotated, other ->
                        onLiveProbeSecond(gen, type, size, entity, first, other));
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] live render failed {} {}px: {}", type, size, t.toString());
                synchronized (this) {
                    if (gen == liveGen) {
                        fail(type, "live render failed");
                    }
                }
            }
            return;
        }
        synchronized (this) {
            if (gen != liveGen || phase != Phase.CAPTURING || !Objects.equals(current, type)) {
                return;
            }
            liveOrientationResponsive = false;
            ExporterLog.LOG.info("[VoidCap] live probe failed, fallback default view: {}", type);
        }
        renderLiveFinalAsync(gen, type, size, entity, false);
    }

    private void onLiveProbeSecond(long gen, EntityType<?> type, int size, Entity entity,
                                   BufferedImage first, BufferedImage other) {
        synchronized (this) {
            if (gen != liveGen || phase != Phase.CAPTURING || !Objects.equals(current, type)) {
                return;
            }
            if (other != null && !imagesSimilar(first, other)) {
                liveOrientationResponsive = true;
                liveRenderSize = -1;
                cache.put(size, first);
                if (phase != Phase.FAILED) {
                    phase = Phase.DONE;
                }
                ExporterLog.LOG.info("[VoidCap] rendered live {} {}px (yaw responsive)", type, size);
                return;
            }
            liveOrientationResponsive = false;
            ExporterLog.LOG.info("[VoidCap] entity ignores yaw, fallback default view: {}", type);
        }
        renderLiveFinalAsync(gen, type, size, entity, false);
    }

    private void renderLiveFinalAsync(long gen, EntityType<?> type, int size, Entity entity,
                                      Boolean responsive) {
        EntityRenderOptions options = new EntityRenderOptions();
        if (Boolean.TRUE.equals(responsive)) {
            options.yaw = LIVE_RENDER_YAW_DEG;
            options.pitch = LIVE_RENDER_PITCH_DEG;
        }
        try {
            EntityIconRenderer.renderAsync(entity, size, options, image ->
                    onLiveFinal(gen, type, size, image));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] live render failed {} {}px: {}", type, size, t.toString());
            synchronized (this) {
                if (gen == liveGen) {
                    fail(type, "live render failed");
                }
            }
        }
    }

    private void onLiveFinal(long gen, EntityType<?> type, int size, BufferedImage image) {
        synchronized (this) {
            if (gen != liveGen || phase != Phase.CAPTURING || !Objects.equals(current, type)) {
                return;
            }
            liveRenderSize = -1;
            if (image != null) {
                cache.put(size, image);
                phase = Phase.DONE;
                ExporterLog.LOG.info("[VoidCap] rendered live {} {}px", type, size);
            } else {
                fail(type, "live render failed");
            }
        }
    }

    @Override
    public synchronized void reset() {
        captureGen++;
        restoreView();
        discardSpawned();
        discardPendingNow();
        scheduleClearVoidScene();
        restoreDayTime();
        restorePlayer();
        restoreClouds();
        restoreGraphics();
        restoreHitboxes();
        restoreReach();
        sceneReady = false;
        phase = Phase.IDLE;
        current = null;
        failedFor = null;
        hiRes = null;
        cache.clear();
        liveGen++;
        liveRenderSize = -1;
        liveOrientationResponsive = null;
        liveSettlePending = false;
        liveEntity = null;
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
        // 所以召唤前先检查，缺失就判定失败，交给离屏渲染兜底（其内部会吞掉异常返回 null）。
        try {
            Entity probe = type.create(mc.level, EntitySpawnReason.COMMAND);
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

        current = type;
        hiRes = null;
        cache.clear();
        liveGen++;
        liveRenderSize = -1;
        liveOrientationResponsive = null;
        liveSettlePending = true;
        liveEntity = null;
        attempts = 0;
        failsafe = 0;
        respawns = 0;
        syncWaits = 0;
        spawnedNetId = -1;
        reteleports = 0;
        // 速度优先固定在基准点；质量优先每次换一个槽位
        final Vec3 pos = nextSpawnPos();
        spawnPos = pos;
        switchToFancy();
        suppressClouds();
        suppressHitboxes();
        suppressReach();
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
                // 固定白天：部分渲染器会按世界光照自己重设 lightmap，夜间会压黑实体
                if (!dayTimeSaved) {
                    dayTimeSaved = true;
                    prevDayTime = voidLevel.getDayTime();
                }
                voidLevel.setDayTime(6000L);
                // 先清掉新槽位附近上次崩溃/异常退出可能残留的实体，避免旧实体在新一轮里 tick 崩溃
                purgeNear(voidLevel, pos, CLEAN_RADIUS);
                // 1) 生成目标实体
                Entity e = spawnTarget(voidLevel, sp, pos);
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
                    playerDim = sp.level().dimension();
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
                sp.setDeltaMovement(Vec3.ZERO);
                sp.resetFallDistance();
                // 玩家实体的 noGravity 不会同步给客户端，客户端仍按重力下坠，
                // 所以必须临时开启飞行能力，并同步给客户端。
                sp.getAbilities().mayfly = true;
                sp.getAbilities().flying = true;
                sp.teleportTo(voidLevel, camX, feetY, camZ,
                        Collections.emptySet(), yaw, pitch, true);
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
        Minecraft.getInstance().execute(this::restoreView);
        discardSpawned();
    }

    // ==================== tick ====================

    public synchronized void onClientTick() {
        if (!startupChecked) {
            startupChecked = recoverFromCrash();
        }
        processPendingDisposals();
        Phase p = phase;
        if (p == Phase.IDLE || p == Phase.DONE || p == Phase.FAILED) {
            return;
        }
        // 抓拍期间场景要干净：实体出场常会顺带召唤仆从、生成区域效果云/闪电，
        // 还会冒粒子。这些内容留在画面里会污染当前这张、甚至下一张图标。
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
        if (p != Phase.WAIT_SYNC) {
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
                ExporterLog.LOG.info("[VoidCap] ready to capture {}", current);
            }
        }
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
                sp.setDeltaMovement(Vec3.ZERO);
                sp.resetFallDistance();
                sp.getAbilities().mayfly = true;
                sp.getAbilities().flying = true;
                sp.teleportTo(voidLevel, pos.x, pos.y, pos.z,
                        Collections.emptySet(), yaw, pitch, true);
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
            prevFov = mc.options.fov().get();
        }
        if (prevFovEffectScale == null) {
            prevFovEffectScale = mc.options.fovEffectScale().get();
        }
        if (prevBobView == null) {
            prevBobView = mc.options.bobView().get();
        }
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        mc.options.fov().set(CAPTURE_FOV);
        mc.options.fovEffectScale().set(0.0);
        mc.options.bobView().set(false);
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
            mc.options.fov().set(prevFov);
            prevFov = null;
        }
        if (prevFovEffectScale != null) {
            mc.options.fovEffectScale().set(prevFovEffectScale);
            prevFovEffectScale = null;
        }
        if (prevBobView != null) {
            mc.options.bobView().set(prevBobView);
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

        public synchronized void onRenderStage(Stage stage) {
        // 旧方案是在这个阶段抓主帧缓冲（虚空拍照）。
        // 现在改为虚空真实生成 + 单实体离屏渲染，不再读取游戏主画面。
    }

    /** 清空主渲染目标的颜色（透明黑）与深度，得到透明背景。 */
    private void clearMainTarget() {
        Minecraft mc = Minecraft.getInstance();
        RenderTarget target = mc.getMainRenderTarget();
        if (target == null || target.getColorTexture() == null) {
            return;
        }
        try {
            GpuDevice device = RenderSystem.getDevice();
            device.createCommandEncoder().clearColorAndDepthTextures(
                    target.getColorTexture(), 0, target.getDepthTexture(), 1.0);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] clear target failed: {}", t.toString());
        }
    }

    /** 把主渲染目标的颜色纹理异步回读到 CPU。priority 1=实体帧，0=世界帧兜底。 */
    private void beginCopy(int priority) {
        Minecraft mc = Minecraft.getInstance();
        RenderTarget target = mc.getMainRenderTarget();
        if (target == null) {
            return;
        }
        GpuTexture color = target.getColorTexture();
        if (color == null || target.width <= 0 || target.height <= 0) {
            return;
        }
        final int w = target.width;
        final int h = target.height;
        final GpuDevice device = RenderSystem.getDevice();
        final GpuBuffer buffer;
        final long gen;
        try {
            buffer = device.createBuffer(() -> "meowarchive void capture",
                    GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ, w * h * BYTES_PER_PIXEL);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] create buffer failed: {}", t.toString());
            return;
        }
        gen = ++captureGen;
        phase = Phase.CAPTURING;
        try {
            CommandEncoder encoder = device.createCommandEncoder();
            encoder.copyTextureToBuffer(color, buffer, 0, () -> onCaptured(encoder, buffer, w, h, gen, priority), 0);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] copyTextureToBuffer failed: {}", t.toString());
            buffer.close();
            if (gen == captureGen) {
                phase = Phase.READY;
            }
        }
    }

    /** GPU 回读完成：转成图片、裁掉透明边，脏帧则重拍。 */
    private void onCaptured(CommandEncoder encoder, GpuBuffer buffer, int w, int h, long gen, int priority) {
        BufferedImage img = null;
        try {
            img = toImage(encoder, buffer, w, h);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] decode frame failed: {}", t.toString());
        } finally {
            try {
                buffer.close();
            } catch (Throwable ignored) {
            }
        }
        synchronized (this) {
            if (gen != captureGen || phase != Phase.CAPTURING) {
                return;
            }
            BufferedImage cropped = img == null ? null : analyze(img, priority);
            if (cropped == null) {
                if (++attempts >= MAX_ATTEMPTS) {
                    fail(current, "empty or dirty frame");
                } else {
                    ExporterLog.LOG.warn("[VoidCap] retry {} ({})", attempts, current);
                    phase = Phase.READY;
                }
                return;
            }
            if (spawnedId == null) {
                if (++attempts >= MAX_ATTEMPTS) {
                    fail(current, "target not spawned");
                } else {
                    ExporterLog.LOG.warn("[VoidCap] retry {} ({})", attempts, current);
                    phase = Phase.READY;
                }
                return;
            }
            hiRes = cropped;
            phase = Phase.DONE;
            ExporterLog.LOG.info("[VoidCap] captured {} bbox={}x{}", current,
                    hiRes.getWidth(), hiRes.getHeight());
            releaseForDisposal();
        }
    }

    /** 背景清成 alpha=0 的透明黑；去预乘、提亮低 alpha。 */
    private static BufferedImage toImage(CommandEncoder encoder, GpuBuffer buffer, int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        try (GpuBuffer.MappedView view = encoder.mapBuffer(buffer, true, false)) {
            java.nio.ByteBuffer data = view.data();
            for (int y = 0; y < h; y++) {
                int srcRow = (h - 1 - y) * w * BYTES_PER_PIXEL;
                for (int x = 0; x < w; x++) {
                    int i = srcRow + x * BYTES_PER_PIXEL;
                    int r = data.get(i) & 0xFF;
                    int g = data.get(i + 1) & 0xFF;
                    int b = data.get(i + 2) & 0xFF;
                    int a = data.get(i + 3) & 0xFF;
                    if (a == 0) {
                        continue;
                    }
                    int r2 = Math.min(255, (r * 255 + a / 2) / a);
                    int g2 = Math.min(255, (g * 255 + a / 2) / a);
                    int b2 = Math.min(255, (b * 255 + a / 2) / a);
                    int a2 = a >= 244 ? 255 : Math.min(255, a * 3);
                    img.setRGB(x, y, (a2 << 24) | (r2 << 16) | (g2 << 8) | b2);
                }
            }
        }
        return img;
    }

    /** 统计内容包围盒；四角被填满说明读到了天空/加载遮罩等脏帧。 */
    private BufferedImage analyze(BufferedImage img, int priority) {
        int w = img.getWidth();
        int h = img.getHeight();
        int[] pixels = img.getRGB(0, 0, w, h, null, 0, w);
        int minX = w;
        int minY = h;
        int maxX = -1;
        int maxY = -1;
        int semi = 0;
        int nonZero = 0;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int argb = pixels[row + x];
                if ((argb >>> 24) == 0) {
                    continue;
                }
                if ((argb >>> 24) < 255) {
                    semi++;
                }
                nonZero++;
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
        ExporterLog.LOG.info("[VoidCap] frame p={} {}x{} semi={} px={} bbox={}x{}",
                priority, w, h, semi, nonZero,
                Math.max(0, maxX - minX + 1), Math.max(0, maxY - minY + 1));
        if (maxX < minX || maxY < minY) {
            return null;
        }
        // 场景里没有天空/方块，四角被填满只可能是读到了脏帧
        if (dirtyCorners(pixels, w, h)) {
            ExporterLog.LOG.warn("[VoidCap] discarded: dirty frame");
            return null;
        }
        int pad = Math.max(2, (maxX - minX) / 40);
        minX = Math.max(0, minX - pad);
        minY = Math.max(0, minY - pad);
        maxX = Math.min(w - 1, maxX + pad);
        maxY = Math.min(h - 1, maxY + pad);
        return img.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    /** 四角只要有像素不透明，就说明背景被整屏内容（天空/云/雾）覆盖了。 */
    private static boolean dirtyCorners(int[] pixels, int w, int h) {
        return (pixels[0] >>> 24) != 0
                || (pixels[w - 1] >>> 24) != 0
                || (pixels[(h - 1) * w] >>> 24) != 0
                || (pixels[h * w - 1] >>> 24) != 0;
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

    // ==================== 场景清理 / 保活 ====================

    /** 按原版召唤流程生成目标实体，并套上通用保活处理。 */

    /**
     * 通用模组实体初始化钩子：在实体类层次中查找无参 {@code initData()} 并调用一次。
     * 不绑定任何具体模组，找不到或调用失败都直接忽略，由后续 pre-tick 逻辑决定是否兜底。
     */
    private static void invokeInitDataHook(Entity e) {
        Class<?> c = e.getClass();
        while (c != null && c != Entity.class && c != Object.class) {
            try {
                java.lang.reflect.Method m = c.getDeclaredMethod("initData");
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

    private Entity spawnTarget(ServerLevel level, ServerPlayer owner, Vec3 pos) {
        EntityType<?> type = current;
        if (type == null) {
            return null;
        }
        Entity e;
        try {
            e = type.create(level, EntitySpawnReason.COMMAND);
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
        e.setPos(pos);
        // 无参构造出来的下落方块实体（含模组子类）可能没有方块状态，tick 时会直接 NPE。
        e = fixFallingBlockState(level, e, pos);
        // 必须补上原版召唤流程里的 finalizeSpawn：很多模组实体在它里面初始化
        // 生命数/变体等状态（守护者使魔就在这里随机 1~5 条命），
        // 不调用的话实体带着默认 0 值出场，第一个 tick 就自杀。
        if (e instanceof Mob mob) {
            try {
                mob.finalizeSpawn(level,
                        level.getCurrentDifficultyAt(e.blockPosition()),
                        EntitySpawnReason.COMMAND, null);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] finalizeSpawn failed: {}", t.toString());
            }
        }
        protectTarget(e, owner);
        invokeInitDataHook(e);
        // 有些模组实体的构造器会留下必填字段（如投掷物的物品栈）为空，一进世界 tick 就 NPE。
        // 先 try/catch 预 tick 一次，抛异常就放弃虚空拍照，交给离屏渲染兜底。
        try {
            e.tick();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] pre-tick failed: {} ({})", type, t.toString());
            fail(current, "pre-tick failed: " + t);
            return null;
        }
        // 跨端 spawn 消息由实体 NBT 生成；若实体 NBT 写入即抛异常，消息会被截断，
        // 客户端解包崩溃断线。先写入内存 NBT 一次，失败就不进虚空世界。
        try {
            e.saveWithoutId(TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] NBT probe failed: {} ({})", type, t.toString());
            fail(current, "NBT probe failed: " + t);
            return null;
        }
        // 预 tick / 序列化可能改动姿态，重新摆回机位
        e.setPos(pos);
        e.setOldPosAndRot();
        e.setYRot(0.0F);
        e.setXRot(0.0F);
        e.setDeltaMovement(Vec3.ZERO);
        e.addTag(TEMP_TAG);
        // 先落标记再进世界：崩溃后下次启动能据此隔离类型并清理残留
        writeSessionMarker(type, e.getUUID(), pos);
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
     * 下落方块实体的方块状态在无参构造/模组子类里可能为空，tick 会直接读父类字段而 NPE。
     * 直接写父类字段保留子类类型；反射失败时仅对原版类用带方块状态的构造器重建兜底。
     */
    private Entity fixFallingBlockState(ServerLevel level, Entity e, Vec3 pos) {
        if (!(e instanceof FallingBlockEntity fb)) {
            return e;
        }
        BlockState current;
        try {
            current = fb.getBlockState();
        } catch (Throwable t) {
            current = null;
        }
        if (current != null && !current.isAir()) {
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
                return ctor.newInstance(level, pos.x, pos.y, pos.z,
                        Blocks.SAND.defaultBlockState());
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] rebuild falling block failed: {}", t.toString());
            }
        }
        return e;
    }

    /**
     * 抓拍期间让目标实体活着、不动、不消失、不带伤害效果。
     * 全部基于原版通用机制（Mob / LivingEntity），不针对任何模组。
     * 严禁临时认主：狼等驯服类模型会因此变成驯服形态。
     */
    private void protectTarget(Entity e, ServerPlayer owner) {
        e.setNoGravity(true);
        e.setOldPosAndRot();
        e.setDeltaMovement(Vec3.ZERO);
        e.setInvulnerable(true);
        e.clearFire();
        e.setRemainingFireTicks(0);
        if (e instanceof Mob mob) {
            mob.setNoAi(true);
            mob.setPersistenceRequired();
            mob.setTarget(null);
        }
        if (e instanceof LivingEntity living) {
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
        spawnTarget(level, owner, spawnPos);
    }

    /**
     * 清掉当前槽位附近除目标实体（含其乘客）和玩家以外的实体。
     * 实体出场时可能召唤仆从、生成区域效果云或闪电，这些都会进入画面污染图标。
     * 只清半径内的实体，避免误删其它槽位正在掉落、等待清理的实体。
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
            // 已拍完、正在等待掉落的实体不参与清理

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
            ExporterLog.LOG.info("[VoidCap] cleared {} stray entities", extras.size());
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

    /** 清客户端粒子和闪电天光闪烁，避免污染抓拍画面。 */
    private void clearClientPollution() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        try {
            if (CLEAR_PARTICLES != null) {
                CLEAR_PARTICLES.invoke(mc.particleEngine);
            }
            mc.level.setSkyFlashTime(0);
        } catch (Throwable ignored) {
        }
    }

    private static Method findClearParticles() {
        try {
            Method m = ParticleEngine.class.getDeclaredMethod("clearParticles");
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            return null;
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
                    int cx = ((int) Math.floor(spawnPos.x)) >> 4;
                    int cz = ((int) Math.floor(spawnPos.z)) >> 4;
                    lvl.getChunk(cx, cz);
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
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] discard spawned failed: {}", t.toString());
            }
            if (cleared) {
                clearSessionMarkerIf(id);
            }
        });
    }

    /**
     * 清掉虚空维度里所有非玩家实体；先加载出生区块，
     * 确保上次崩溃残留、但区块尚未加载的实体也能被移除。
     */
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
        if (!extras.isEmpty()) {
            ExporterLog.LOG.info("[VoidCap] purged {} leftover entities", extras.size());
        }
    }

    /** 只清理指定位置附近的实体；必要时先把该区块加载出来。 */
    private void purgeNear(ServerLevel level, Vec3 center, double radius) {
        try {
            int cx = ((int) Math.floor(center.x)) >> 4;
            int cz = ((int) Math.floor(center.z)) >> 4;
            level.getChunk(cx, cz);
        } catch (Throwable ignored) {
        }
        double r2 = radius * radius;
        List<Entity> extras = new ArrayList<>();
        for (Entity e : level.getAllEntities()) {
            if (e instanceof ServerPlayer) {
                continue;
            }
            if (e.position().distanceToSqr(center) <= r2) {
                extras.add(e);
            }
        }
        for (Entity e : extras) {
            e.discard();
        }
        if (!extras.isEmpty()) {
            ExporterLog.LOG.info("[VoidCap] purged {} entities near {}", extras.size(), center);
        }
    }

    /** 拍完不立刻删除：先解除保护与反重力，让实体自己往下掉，过几秒再兜底清除。 */
    private void releaseForDisposal() {
        UUID id = spawnedId;
        spawnedId = null;
        spawnedNetId = -1;
        if (id == null) {
            return;
        }
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            try {
                ServerLevel level = server.getLevel(VOID_KEY);
                Entity e = level == null ? null : level.getEntity(id);
                if (e != null) {
                    e.setInvulnerable(false);
                    e.setNoGravity(false);
                    e.setDeltaMovement(Vec3.ZERO);
                }
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] release for disposal failed: {}", t.toString());
            }
        });
        pendingDisposals.add(new Disposal(id, System.currentTimeMillis() + DISPOSE_DELAY_MS, spawnPos));
    }

    /** 到点后尝试清除已经掉落的实体；掉出世界被原版移除时这里是空操作。 */
    private void processPendingDisposals() {
        if (pendingDisposals.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        List<Disposal> due = null;
        for (Disposal d : pendingDisposals) {
            if (now >= d.dueAt) {
                if (due == null) {
                    due = new ArrayList<>();
                }
                due.add(d);
            }
        }
        if (due == null) {
            return;
        }
        pendingDisposals.removeAll(due);
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) {
            return;
        }
        final List<Disposal> batch = due;
        server.execute(() -> {
            ServerLevel level = server.getLevel(VOID_KEY);
            if (level == null) {
                return;
            }
            for (Disposal d : batch) {
                discardAt(level, d);
            }
        });
    }

    /** 导出收尾：不再等延迟，把等待清理的实体立即处理掉。 */
    private void discardPendingNow() {
        if (pendingDisposals.isEmpty()) {
            return;
        }
        final List<Disposal> batch = new ArrayList<>(pendingDisposals);
        pendingDisposals.clear();
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            ServerLevel level = server.getLevel(VOID_KEY);
            if (level == null) {
                return;
            }
            for (Disposal d : batch) {
                discardAt(level, d);
            }
        });
    }

    /** 按记录的位置加载区块再删除，避免实体所在区块未加载时漏清。 */
    private void discardAt(ServerLevel level, Disposal d) {
        try {
            int cx = ((int) Math.floor(d.pos.x)) >> 4;
            int cz = ((int) Math.floor(d.pos.z)) >> 4;
            level.getChunk(cx, cz);
            Entity e = level.getEntity(d.id);
            if (e != null) {
                e.discard();
            }
            clearSessionMarkerIf(d.id);
        } catch (Throwable ignored) {
        }
    }

    /** 该实体是否在等待掉落后清理。 */
    private boolean isPendingDisposal(UUID id) {
        for (Disposal d : pendingDisposals) {
            if (d.id.equals(id)) {
                return true;
            }
        }
        return false;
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
            JsonObject json = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), JsonObject.class);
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
            Files.writeString(path, GSON.toJson(json), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write position counter failed: {}", t.toString());
        }
    }

    /**
     * 启动恢复：上次运行如果在虚空场景里异常退出（崩溃/强杀），标记文件会留下实体类型。
     * 这里把该类型加入隔离名单并清空虚空维度残留，避免下次进入时同一实体再次把客户端搞崩。
     *
     * @return true 表示已处理或无需处理；false 表示服务端尚未就绪，下一 tick 重试
     */
    private boolean recoverFromCrash() {
        Path marker = configDir().resolve(SESSION_FILE);
        if (!Files.isRegularFile(marker)) {
            return true;
        }
        String type = "";
        double x = 0.5;
        double y = SPAWN.y;
        double z = 0.5;
        try {
            JsonObject json = GSON.fromJson(Files.readString(marker, StandardCharsets.UTF_8), JsonObject.class);
            if (json != null) {
                if (json.has("entity")) {
                    type = json.get("entity").getAsString();
                }
                if (json.has("x")) {
                    x = json.get("x").getAsDouble();
                }
                if (json.has("y")) {
                    y = json.get("y").getAsDouble();
                }
                if (json.has("z")) {
                    z = json.get("z").getAsDouble();
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] read session marker failed: {}", t.toString());
        }
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) {
            return false;
        }
        if (!type.isEmpty()) {
            quarantine(type);
            ExporterLog.LOG.warn("[VoidCap] previous run left {} in void scene; quarantined", type);
        }
        final Vec3 sceneCenter = new Vec3(x, y, z);
        server.execute(() -> {
            try {
                ServerLevel level = server.getLevel(VOID_KEY);
                if (level != null) {
                    // 先把上次站位附近的区块加载出来，确保残留实体能被清掉
                    purgeNear(level, sceneCenter, CLEAN_RADIUS);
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
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] crash recovery failed: {}", t.toString());
            }
        });
        return true;
    }

    private static Path configDir() {
        return Services.PLATFORM.configDir();
    }

    /** 实体进世界前写会话标记；正常清理后删除，残留则说明上次运行异常结束。 */
    private void writeSessionMarker(EntityType<?> type, UUID id, Vec3 pos) {
        try {
            ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            if (key == null) {
                return;
            }
            JsonObject json = new JsonObject();
            json.addProperty("entity", key.toString());
            json.addProperty("uuid", id.toString());
            json.addProperty("x", pos.x);
            json.addProperty("y", pos.y);
            json.addProperty("z", pos.z);
            json.addProperty("ts", System.currentTimeMillis());
            Path path = configDir().resolve(SESSION_FILE);
            Files.createDirectories(path.getParent());
            Files.writeString(path, GSON.toJson(json), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write session marker failed: {}", t.toString());
        }
    }

    private void clearSessionMarker() {
        try {
            Files.deleteIfExists(configDir().resolve(SESSION_FILE));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] clear session marker failed: {}", t.toString());
        }
    }

    /** 只有标记仍指向该实体时才删除，避免误删下一次拍照的新标记。 */
    private void clearSessionMarkerIf(UUID id) {
        Path path = configDir().resolve(SESSION_FILE);
        if (!Files.isRegularFile(path)) {
            return;
        }
        try {
            JsonObject json = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), JsonObject.class);
            if (json != null && json.has("uuid") && id.toString().equals(json.get("uuid").getAsString())) {
                Files.deleteIfExists(path);
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] clear session marker failed: {}", t.toString());
        }
    }

    /** 上次崩溃涉及的实体类型；本轮直接跳过虚空拍照，回退离屏渲染。 */
    private boolean isQuarantined(EntityType<?> type) {
        ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        if (key == null) {
            return false;
        }
        String id = key.toString();
        for (String value : readQuarantine()) {
            if (value.equalsIgnoreCase(id)) {
                return true;
            }
        }
        return false;
    }

    private void quarantine(String id) {
        List<String> values = readQuarantine();
        for (String value : values) {
            if (value.equalsIgnoreCase(id)) {
                return;
            }
        }
        values.add(id);
        writeQuarantine(values);
    }

    private List<String> readQuarantine() {
        List<String> values = new ArrayList<>();
        Path path = configDir().resolve(QUARANTINE_FILE);
        if (!Files.isRegularFile(path)) {
            return values;
        }
        try {
            JsonElement root = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), JsonElement.class);
            if (root != null && root.isJsonArray()) {
                for (JsonElement element : root.getAsJsonArray()) {
                    if (element != null && !element.isJsonNull()) {
                        values.add(element.getAsString());
                    }
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] read quarantine failed: {}", t.toString());
        }
        return values;
    }

    private void writeQuarantine(List<String> values) {
        try {
            JsonArray array = new JsonArray();
            for (String value : values) {
                array.add(value);
            }
            Path path = configDir().resolve(QUARANTINE_FILE);
            Files.createDirectories(path.getParent());
            Files.writeString(path, GSON.toJson(array), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write quarantine failed: {}", t.toString());
        }
    }

    /** 导出结束：还原抓拍期间被固定成白天的世界时间。 */
    private void restoreDayTime() {
        if (!dayTimeSaved) {
            return;
        }
        dayTimeSaved = false;
        final long time = prevDayTime;
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            ServerLevel level = server.getLevel(VOID_KEY);
            if (level != null) {
                level.setDayTime(time);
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
                    sp.teleportTo(back, pos.x, pos.y, pos.z,
                            Collections.emptySet(), yaw, pitch, true);
                }
                sp.setNoGravity(false);
                if (restoreAbilities) {
                    // 还原抓拍期间临时开启的飞行，避免玩家回到原世界后悬空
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

    // ==================== 环境开关 ====================

    /** 拍照期间关掉云，避免云铺满画面把包围盒撑到全屏。 */
    private void suppressClouds() {
        Minecraft mc = Minecraft.getInstance();
        if (prevClouds == null) {
            prevClouds = mc.options.cloudStatus().get();
            if (prevClouds != CloudStatus.OFF) {
                mc.options.cloudStatus().set(CloudStatus.OFF);
                ExporterLog.LOG.info("[VoidCap] clouds disabled during capture");
            }
        }
    }

    private void restoreClouds() {
        CloudStatus prev = prevClouds;
        prevClouds = null;
        if (prev != null) {
            Minecraft.getInstance().options.cloudStatus().set(prev);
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

    /**
     * 交互距离清零：拍照时玩家准星会选中方块/实体，选中框在实体之后绘制，会混进兜底帧。
     * 距离为 0 时拾取必然落空，也就不再产生选中框。
     */
    private void suppressReach() {
        if (prevBlockReach != null || prevEntityReach != null) {
            return;
        }
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return;
        }
        AttributeInstance block = player.getAttribute(Attributes.BLOCK_INTERACTION_RANGE);
        if (block != null) {
            prevBlockReach = block.getBaseValue();
            block.setBaseValue(0.0);
        }
        AttributeInstance entity = player.getAttribute(Attributes.ENTITY_INTERACTION_RANGE);
        if (entity != null) {
            prevEntityReach = entity.getBaseValue();
            entity.setBaseValue(0.0);
        }
    }

    private void restoreReach() {
        LocalPlayer player = Minecraft.getInstance().player;
        Double block = prevBlockReach;
        Double entity = prevEntityReach;
        prevBlockReach = null;
        prevEntityReach = null;
        if (player == null) {
            return;
        }
        if (block != null) {
            AttributeInstance instance = player.getAttribute(Attributes.BLOCK_INTERACTION_RANGE);
            if (instance != null) {
                instance.setBaseValue(block);
            }
        }
        if (entity != null) {
            AttributeInstance instance = player.getAttribute(Attributes.ENTITY_INTERACTION_RANGE);
            if (instance != null) {
                instance.setBaseValue(entity);
            }
        }
    }

    /** 把 Fabulous 临时降到 Fancy，让实体半透明层直接进入主帧缓冲。 */
    private void switchToFancy() {
        Minecraft mc = Minecraft.getInstance();
        if (prevGraphics != null) {
            return;
        }
        if (mc.options.graphicsMode().get() == GraphicsStatus.FABULOUS) {
            prevGraphics = GraphicsStatus.FABULOUS;
            mc.options.graphicsMode().set(GraphicsStatus.FANCY);
            ExporterLog.LOG.info("[VoidCap] graphics FABULOUS -> FANCY for capture");
        }
    }

    private void restoreGraphics() {
        GraphicsStatus prev = prevGraphics;
        prevGraphics = null;
        if (prev != null) {
            Minecraft.getInstance().options.graphicsMode().set(prev);
            ExporterLog.LOG.info("[VoidCap] graphics restored to {}", prev);
        }
    }
}
