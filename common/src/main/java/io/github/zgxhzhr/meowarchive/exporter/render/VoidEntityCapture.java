package io.github.zgxhzhr.meowarchive.exporter.render;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportFiles;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;

import net.minecraft.nbt.CompoundTag;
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
import net.minecraft.world.phys.Vec3;

import java.awt.image.BufferedImage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 在专用维度生成真实实体，等待同步完成后由 EntityIconRenderer 单独离屏绘制。
 * 客户端管理状态与图标缓存，服务端管理实体和玩家现场。
 */
public final class VoidEntityCapture implements EntityCapture.Backend {

    public static final VoidEntityCapture INSTANCE = new VoidEntityCapture();

    /** 实体站位（虚空维度内固定点）。 */
    private static final Vec3 SPAWN = new Vec3(0.5, 129.0, 0.5);
    /** 相机基准朝向：面向 -Z（实体在正前方）。 */
    private static final float CAM_YAW = 180.0F;
    /** 虚空生成渲染实体图标时的斜视角与俯视角度，避免只看到正面。 */
    private static final float LIVE_RENDER_YAW_DEG = 40.0F;
    private static final float LIVE_RENDER_PITCH_DEG = 20.0F;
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
    /** 客户端还没收到目标实体时，每次多等 5 tick，最多再等 MAX_SYNC_WAITS 轮。 */
    private static final int MAX_SYNC_WAITS = 6;
    /** 目标实体出场即死时，最多重新召唤的次数。 */
    private static final int MAX_RESPAWNS = 8;

    private static final Gson GSON = new Gson();
    /** 临时实体统一标签：即使实体误入其它维度，也只清理由虚空拍摄生成的实体。 */
    private static final String TEMP_TAG = "meowarchive_void_temp";
    private static final String SESSION_FILE = "meowarchive-void.json";
    private static final String QUARANTINE_FILE = "meowarchive-void-quarantine.json";
    private static final String POSITION_FILE = "meowarchive-void-position.json";
    /** 每次拍照使用新的水平位置，避免复用上次可能残留坏实体的区块。 */
    private static final double SLOT_SPACING = 512.0;
    /** 场景清理半径；小于槽位间距，避免误删其它槽位正在掉落的实体。 */
    private static final double CLEAN_RADIUS = 128.0;

    private enum Phase { IDLE, WAIT_SYNC, READY, DONE, FAILED }

    private Phase phase = Phase.IDLE;
    private EntityType<?> current;
    private EntityType<?> failedFor;
    private int ticksLeft;
    private int failsafe;
    private int cleanCooldown;
    private int reteleports;
    private int syncWaits;
    private VoidCaptureSession session;
    private Attempt active;

    private static final class Camera {
        final Vec3 position;
        final float yaw;
        final float pitch;

        Camera(Vec3 position, float yaw, float pitch) {
            this.position = position;
            this.yaw = yaw;
            this.pitch = pitch;
        }
        Vec3 position() { return position; }
        float yaw() { return yaw; }
        float pitch() { return pitch; }
    }

    /** 每次生成独占自己的坐标、实体 ID 和异步任务，切换目标时不复用。 */
    private static final class Attempt {
        final VoidCaptureSession session;
        final CaptureTasks tasks;
        final EntityType<?> type;
        final Vec3 pos;
        volatile int networkId = -1;
        volatile UUID id;
        volatile Camera camera;
        // 仅服务端访问。记录进场前已存在的实体，清理时跳过。
        Set<UUID> existing;
        int respawns;

        Attempt(VoidCaptureSession session, Minecraft mc, EntityType<?> type, Vec3 pos) {
            this.session = session;
            this.tasks = new CaptureTasks(session.server, mc);
            this.type = type;
            this.pos = pos;
        }
    }

    /** 启动恢复只尝试一次；服务端未就绪时保持 false，下一 tick 重试。 */
    private boolean startupChecked;

    /** 当前虚空实体同步后是否已经等过 2 tick 的初始化缓冲。 */
    private boolean liveSettlePending;
    /** 当前实体渲染器是否响应原版水平朝向；null 表示还没探测。 */
    private Boolean liveOrientationResponsive;
    private final Map<Integer, BufferedImage> cache = new HashMap<>();

    private boolean mouseReleased;
    private boolean hitboxesDisabled;

    private VoidEntityCapture() {
    }

    // ==================== Backend ====================

    @Override
    public synchronized BufferedImage poll(EntityType<?> type, int size) {
        if (active != null && active.type != type && phase == Phase.READY) {
            discardSpawned();
            begin(type);
            return null;
        }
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
        if (mc.level == null || active == null || active.networkId < 0) {
            return null;
        }
        Entity entity = mc.level.getEntity(active.networkId);
        if (entity == null || !entity.getUUID().equals(active.id)) {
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
        VoidCaptureSession previous = session;
        session = null;
        phase = Phase.IDLE;
        current = null;
        failedFor = null;
        cache.clear();
        try {
            discardSpawned();
        } finally {
            try {
                if (previous != null) previous.server.execute(() -> {
                    try {
                        previous.restore();
                    } catch (Throwable t) {
                        ExporterLog.LOG.warn("[VoidCap] restore failed", t);
                    }
                });
            } finally {
                restoreView();
            }
        }
    }

    // ==================== 启动一次捕获 ====================

    private void begin(EntityType<?> type) {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null || mc.level == null || mc.player == null) {
            fail(type, "no server/level/player");
            return;
        }
        // 维度是否存在要到服务端线程再判断（1.14/1.15 的维度查询不能在客户端线程调用）
        if (!ExporterConfig.get().voidCapture) {
            fail(type, "void capture disabled");
            return;
        }
        if (!startupChecked) startupChecked = recoverFromCrash();
        if (isQuarantined(type)) {
            fail(type, "quarantined after previous crash");
            return;
        }
        // 有些模组实体没有注册客户端渲染器。这类实体一旦被召唤进世界，
        // 原版在实体渲染阶段取 renderer 会得到 null 并抛 NPE，直接崩掉整个客户端。
        // 所以召唤前先检查，缺失就判定失败，交给离屏渲染兜底（其内部会吞掉异常返回 null）。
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
        cache.clear();
        failsafe = 0;
        reteleports = 0;
        syncWaits = 0;
        liveSettlePending = true;
        liveOrientationResponsive = null;
        UUID playerId = mc.player.getUUID();
        if (session == null) session = new VoidCaptureSession(server, playerId);
        if (session.server != server || !session.playerId.equals(playerId)) {
            fail(type, "capture world changed");
            return;
        }
        Attempt attempt = new Attempt(session, mc, type, nextSpawnPos());
        active = attempt;
        ticksLeft = !ExporterConfig.get().voidCaptureQuality && session.ready ? WAIT_ENTITY : WAIT_DIMENSION;
        phase = Phase.WAIT_SYNC;
        try {
            lockView(mc);
            submit(attempt, () -> prepare(attempt));
        } catch (Throwable t) {
            fail(type, "capture setup failed: " + t);
        }
    }

    private void submit(Attempt attempt, Runnable action) {
        attempt.tasks.submit(() -> {
            try {
                action.run();
            } catch (Throwable t) {
                reportFailure(attempt, t.toString());
            }
        });
    }

    private void reportFailure(Attempt attempt, String reason) {
        attempt.tasks.report(() -> {
            if (active == attempt) fail(attempt.type, reason);
        });
    }

    private void prepare(Attempt attempt) {
        VoidCaptureSession owner = attempt.session;
        ServerLevel voidLevel = Services.PLATFORM.voidLevel(owner.server);
        ServerPlayer sp = owner.server.getPlayerList().getPlayer(owner.playerId);
        if (voidLevel == null || sp == null) {
            reportFailure(attempt, "missing capture level or player");
            return;
        }
        owner.prepare(voidLevel);
        Vec3 pos = attempt.pos;
        loadSlot(voidLevel, pos);
        attempt.existing = new HashSet<>();
        for (Entity entity : allEntities(voidLevel)) {
            attempt.existing.add(entity.getUUID());
        }
        Entity e = spawnTarget(voidLevel, attempt);
        if (e == null) return;
        clearStrayEntities(voidLevel, attempt, true);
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
        Vec3 feet = new Vec3(camX, feetY, camZ);
        owner.position(sp, feet, yaw, pitch);
        attempt.camera = new Camera(feet, yaw, pitch);
    }

    private void fail(EntityType<?> type, String reason) {
        ExporterLog.LOG.warn("[VoidCap] give up {}: {}", type, reason);
        phase = Phase.FAILED;
        failedFor = type;
        try {
            discardSpawned();
        } finally {
            restoreView();
        }
    }

    public synchronized void onClientTick() {
        if (!startupChecked) {
            startupChecked = recoverFromCrash();
        }
        Phase p = phase;
        if (p == Phase.IDLE || p == Phase.DONE || p == Phase.FAILED) {
            return;
        }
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
                Attempt attempt = active;
                Minecraft mc = Minecraft.getInstance();
                Camera camera = attempt.camera;
                Entity target = mc.level == null ? null : mc.level.getEntity(attempt.networkId);
                if (camera == null || mc.level == null || !Services.PLATFORM.isVoidLevel(mc.level)
                        || target == null || !target.getUUID().equals(attempt.id)) {
                    if (syncWaits++ < MAX_SYNC_WAITS) {
                        ticksLeft = 5;
                        return;
                    }
                    fail(current, "client entity or camera not ready");
                    return;
                }
                Vec3 cam = camera.position;
                if (cam != null && mc.player != null
                        && mc.player.position().distanceToSqr(cam) > 4.0) {
                    if (reteleports < 3) {
                        reteleports++;
                        ExporterLog.LOG.warn("[VoidCap] camera drifted ({}), re-teleport #{}",
                                mc.player.position(), reteleports);
                        ticksLeft = WAIT_ENTITY + 2;
                        teleportCamera(attempt, camera);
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
                    mc.player.yRot = camera.yaw;
                    mc.player.xRot = camera.pitch;
                    mc.player.setYHeadRot(camera.yaw);
                }
                ExporterLog.LOG.info("[VoidCap] ready to render live entity {}", current);
            }
        }
    }

    private void teleportCamera(Attempt attempt, Camera camera) {
        submit(attempt, () -> {
            VoidCaptureSession owner = attempt.session;
            ServerPlayer player = owner.server.getPlayerList().getPlayer(owner.playerId);
            if (player != null) owner.position(player, camera.position, camera.yaw, camera.pitch);
        });
    }

    /** 离屏绘制无需修改 FOV、云、画质和交互距离，也无需清空玩家粒子。 */
    private void lockView(Minecraft mc) {
        net.minecraft.client.renderer.entity.EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        if (dispatcher.shouldRenderHitBoxes()) {
            hitboxesDisabled = true;
            dispatcher.setRenderHitBoxes(false);
        }
        if (mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed()) {
            mouseReleased = true;
            mc.mouseHandler.releaseMouse();
        }
    }

    private void restoreView() {
        if (!mouseReleased && !hitboxesDisabled) return;
        Minecraft mc = Minecraft.getInstance();
        if (hitboxesDisabled) {
            hitboxesDisabled = false;
            try {
                mc.getEntityRenderDispatcher().setRenderHitBoxes(true);
            } catch (RuntimeException e) {
                ExporterLog.LOG.warn("[VoidCap] restore hitboxes failed", e);
            }
        }
        if (mouseReleased) {
            mouseReleased = false;
            if (mc.mouseHandler != null && mc.screen == null && mc.player != null) mc.mouseHandler.grabMouse();
        }
    }

    private Entity spawnTarget(ServerLevel level, Attempt attempt) {
        EntityType<?> type = attempt.type;
        Vec3 pos = attempt.pos;
        Entity e;
        try {
            e = type.create(level);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {} ({})", type, t.toString());
            reportFailure(attempt, "create entity failed: " + t);
            return null;
        }
        if (e == null) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {}", type);
            reportFailure(attempt, "create entity failed");
            return null;
        }
        e.setPos(pos.x, pos.y, pos.z);
        // 无参构造出来的下落方块实体（含模组子类）可能没有方块状态，tick 时会直接 NPE。
        e = fixFallingBlockState(level, e, pos);
        // 必须补上原版召唤流程里的 finalizeSpawn：很多模组实体在它里面初始化
        // 生命数/变体等状态（守护者使魔就在这里随机 1~5 条命），
        // 不调用的话实体带着默认 0 值出场，第一个 tick 就自杀。
        if (e instanceof Mob) {
            Mob mob = (Mob) e;
            try {
                mob.finalizeSpawn(level,
                        level.getCurrentDifficultyAt(new net.minecraft.core.BlockPos(
                                e.position().x, e.position().y, e.position().z)),
                        MobSpawnType.COMMAND, null, null);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] finalizeSpawn failed: {}", t.toString());
            }
        }
        protectTarget(e);
        // 通用初始化钩子：部分模组实体不在构造器里准备核心数据，而是提供无参 initData()，
        // 必须调用后才能安全 tick（例如载具的 OBB/部件结构）。
        invokeInitDataHook(e);
        // 有些模组实体的构造器会留下必填字段（如投掷物的物品栈）为空，一进世界 tick 就 NPE。
        // 先 try/catch 预 tick 一次，抛异常就放弃虚空拍照，交给离屏渲染兜底。
        try {
            e.tick();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] pre-tick failed: {} ({})", type, t.toString());
            reportFailure(attempt, "pre-tick failed: " + t);
            return null;
        }
        // 跨端 spawn 消息由实体 NBT 生成；若实体 NBT 写入即抛异常，消息会被截断，
        // 客户端解包崩溃断线。先序列化到内存 NBT 一次，失败就不进虚空世界。
        try {
            e.saveWithoutId(new CompoundTag());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] NBT probe failed: {} ({})", type, t.toString());
            reportFailure(attempt, "NBT probe failed: " + t);
            return null;
        }
        // 预 tick / 序列化可能改动姿态，重新摆回机位
        e.setPos(pos.x, pos.y, pos.z);
        e.yRot = 0.0F;
        e.xRot = 0.0F;
        e.setDeltaMovement(Vec3.ZERO);
        e.addTag(TEMP_TAG);
        // 先落标记再进世界：崩溃后下次启动能据此隔离类型并清理残留
        attempt.id = e.getUUID();
        writeSessionMarker(type, attempt.id, pos);
        if (!level.addFreshEntity(e)) {
            clearSessionMarkerIf(e.getUUID());
            ExporterLog.LOG.warn("[VoidCap] addFreshEntity refused: {}", type);
            reportFailure(attempt, "addFreshEntity refused");
            return null;
        }
        attempt.networkId = e.getId();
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
     * 下落方块的方块状态在无参构造器里是空的，模组子类也一样。
     * 直接写父类字段，保留子类类型；反射失败时对原版类用带状态的构造器重建兜底。
     */
    private static Entity fixFallingBlockState(ServerLevel level, Entity e, Vec3 pos) {
        if (!(e instanceof FallingBlockEntity)) {
            return e;
        }
        if (((FallingBlockEntity) e).getBlockState() != null) {
            return e;
        }
        for (String name : new String[]{"blockState", "field_175132_d"}) {
            try {
                java.lang.reflect.Field f = FallingBlockEntity.class.getDeclaredField(name);
                f.setAccessible(true);
                f.set(e, Blocks.SAND.defaultBlockState());
                return e;
            } catch (Throwable ignored) {
            }
        }
        if (e.getClass() == FallingBlockEntity.class) {
            try {
                Constructor<FallingBlockEntity> ctor = FallingBlockEntity.class.getDeclaredConstructor(
                        Level.class, double.class, double.class, double.class,
                        net.minecraft.world.level.block.state.BlockState.class);
                ctor.setAccessible(true);
                return ctor.newInstance(level, pos.x, pos.y, pos.z,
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
    private void protectTarget(Entity e) {
        e.setNoGravity(true);
        e.setPos(e.position().x, e.position().y, e.position().z);
        e.setDeltaMovement(Vec3.ZERO);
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
    private void ensureTargetAlive(ServerLevel level, Attempt attempt) {
        Entity target = level.getEntity(attempt.id);
        if (target != null && !target.removed && target.isAlive()) {
            protectTarget(target);
            return;
        }
        if (attempt.respawns++ >= MAX_RESPAWNS) {
            reportFailure(attempt, "target keeps dying");
            return;
        }
        spawnTarget(level, attempt);
    }

    /** 仅清理专用槽位中新出现的附属实体。拍照期间保留目标和乘客。 */
    private void clearStrayEntities(ServerLevel level, Attempt attempt, boolean keepTarget) {
        List<Entity> extras = new ArrayList<>();
        for (Entity e : allEntities(level)) {
            if (e instanceof ServerPlayer || attempt.existing.contains(e.getUUID())) continue;
            boolean target = e.getRootVehicle().getUUID().equals(attempt.id);
            if (target ? !keepTarget : e.position().distanceToSqr(attempt.pos) <= CLEAN_RADIUS * CLEAN_RADIUS) {
                extras.add(e);
            }
        }
        extras.forEach(Entity::remove);
    }

    private void scheduleCleanVoidEntities() {
        Attempt attempt = active;
        submit(attempt, () -> {
            ServerLevel level = Services.PLATFORM.voidLevel(attempt.session.server);
            if (level == null || attempt.id == null) return;
            clearStrayEntities(level, attempt, true);
            ensureTargetAlive(level, attempt);
        });
    }

    private void discardSpawned() {
        Attempt previous = active;
        active = null;
        if (previous == null) return;
        previous.tasks.retire(() -> {
            // 生成任务有可能在取消时仍在运行。等它返回后再取最终的 ID。
            UUID id = previous.id;
            if (previous.existing == null) return;
            try {
                ServerLevel level = Services.PLATFORM.voidLevel(previous.session.server);
                if (level == null) return;
                clearStrayEntities(level, previous, false);
                if (id != null) clearSessionMarkerIf(id);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] discard spawned failed", t);
            }
        });
    }

    private static void loadSlot(ServerLevel level, Vec3 center) {
        level.getChunk(((int) Math.floor(center.x)) >> 4, ((int) Math.floor(center.z)) >> 4);
    }

    /** 崩溃后没有进场快照，只清理带导出器标签的临时实体。 */
    private static void purgeTagged(ServerLevel level) {
        if (level == null) return;
        List<Entity> extras = new ArrayList<>();
        for (Entity e : allEntities(level)) {
            if (!(e instanceof ServerPlayer) && e.getTags().contains(TEMP_TAG)) extras.add(e);
        }
        extras.forEach(Entity::remove);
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
            JsonObject json = GSON.fromJson(new String(Files.readAllBytes(path), StandardCharsets.UTF_8), JsonObject.class);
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
            ExportFiles.writeText(path, writer -> GSON.toJson(json, writer));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write position counter failed: {}", t.toString());
        }
    }

    /**
     * 启动恢复：上次运行如果在虚空场景里异常退出（崩溃/强杀），标记文件会留下实体类型。
     * 这里把该类型加入隔离名单并清理残留的临时实体，避免下次进入时同一实体再次把客户端搞崩。
     *
     * @return true 表示已处理或无需处理；false 表示服务端尚未就绪，下一 tick 重试
     */
    private boolean recoverFromCrash() {
        Path marker = configDir().resolve(SESSION_FILE);
        if (!Files.isRegularFile(marker)) {
            return true;
        }
        String type = "";
        String contents = null;
        double x = 0.5;
        double y = SPAWN.y;
        double z = 0.5;
        try {
            contents = new String(Files.readAllBytes(marker), StandardCharsets.UTF_8);
            JsonObject json = GSON.fromJson(contents, JsonObject.class);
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
        String originalMarker = contents;
        final Vec3 sceneCenter = new Vec3(x, y, z);
        server.execute(() -> {
            try {
                ServerLevel level = Services.PLATFORM.voidLevel(server);
                if (level != null) loadSlot(level, sceneCenter);
                purgeTagged(level);
                for (ServerLevel lvl : server.getAllLevels()) {
                    if (lvl == null || Services.PLATFORM.isVoidLevel(lvl)) {
                        continue;
                    }
                    purgeTagged(lvl);
                }
                if (originalMarker != null && Files.isRegularFile(marker)
                        && originalMarker.equals(new String(Files.readAllBytes(marker), StandardCharsets.UTF_8))) {
                    Files.deleteIfExists(marker);
                }
            } catch (Throwable t) {
                ExporterLog.LOG.warn("[VoidCap] crash recovery failed: {}", t.toString());
            }
        });
        return true;
    }

    /** 1.14/1.15 的 ServerLevel 没有 getAllEntities，按注册表逐类型取；虚空维度里实体很少，开销可接受。 */
    private static List<Entity> allEntities(ServerLevel level) {
        List<Entity> out = new ArrayList<>();
        for (ResourceLocation key : Registry.ENTITY_TYPE.keySet()) {
            EntityType<?> type = Registry.ENTITY_TYPE.get(key);
            if (type != null) {
                out.addAll(level.getEntities(type, e -> true));
            }
        }
        return out;
    }

    private static Path configDir() {
        return Services.PLATFORM.configDir();
    }

    /** 实体进世界前写会话标记；正常清理后删除，残留则说明上次运行异常结束。 */
    private void writeSessionMarker(EntityType<?> type, UUID id, Vec3 pos) {
        try {
            ResourceLocation key = Registry.ENTITY_TYPE.getKey(type);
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
            ExportFiles.writeText(path, writer -> GSON.toJson(json, writer));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write session marker failed: {}", t.toString());
        }
    }

    /** 只有标记仍指向该实体时才删除，避免误删下一次拍照的新标记。 */
    private void clearSessionMarkerIf(UUID id) {
        Path path = configDir().resolve(SESSION_FILE);
        if (!Files.isRegularFile(path)) {
            return;
        }
        try {
            JsonObject json = GSON.fromJson(new String(Files.readAllBytes(path), StandardCharsets.UTF_8), JsonObject.class);
            if (json != null && json.has("uuid") && id.toString().equals(json.get("uuid").getAsString())) {
                Files.deleteIfExists(path);
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] clear session marker failed: {}", t.toString());
        }
    }

    /** 上次崩溃涉及的实体类型；本轮直接跳过虚空拍照，回退离屏渲染。 */
    private boolean isQuarantined(EntityType<?> type) {
        ResourceLocation key = Registry.ENTITY_TYPE.getKey(type);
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
            JsonElement root = GSON.fromJson(new String(Files.readAllBytes(path), StandardCharsets.UTF_8), JsonElement.class);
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
            ExportFiles.writeText(path, writer -> GSON.toJson(array, writer));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] write quarantine failed: {}", t.toString());
        }
    }
}
