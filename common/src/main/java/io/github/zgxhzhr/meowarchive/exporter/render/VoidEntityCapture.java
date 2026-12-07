package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 虚空实体拍照：把目标实体真正生成在自建虚空维度的固定机位前，
 * 由游戏完整渲染管线绘制，然后在世界渲染阶段读回帧缓冲。
 *
 * <p>逐帧状态机：
 * <pre>
 * IDLE/DONE --poll--> 生成实体+摆好机位 --WAIT_SYNC(3 tick)--> READY
 * READY --after_sky(清背景)--> READY --after_translucent(读像素)--> DONE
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
    private volatile EntityType<?> current;
    private EntityType<?> failedFor;
    private int ticksLeft;
    private int failsafe;
    private volatile UUID spawnedId;
    /** 抓拍所用玩家：认主类实体需要它当主人，否则会自毁。 */
    private volatile UUID camPlayerId;
    /** 目标实体消失后的重新召唤次数。 */
    private int respawns;
    /** 场景清理节流计数（每 2 tick 清一次非目标实体）。 */
    private int cleanCooldown;
    /** clearParticles 在该版本仍是私有方法，只能反射调用。 */
    private static final Method CLEAR_PARTICLES = findClearParticles();
    private BufferedImage hiRes;
    /** 候选图：取“含半透明像素优先、面积次之”的最佳一张。 */
    private BufferedImage bestImg;
    private int bestScore = -1;
    private int bestSemi;
    private final Map<Integer, BufferedImage> cache = new HashMap<>();

    /** 是否已经切到虚空维度并把玩家机位摆好。 */
    private boolean sceneReady;

    /**
     * 拍照期间临时关闭的云设置，拍完还原。
     * 云画在世界帧里，铺满画面上方，会把包围盒撑到全屏。
     */
    private CloudStatus prevClouds;

    /**
     * 拍照期间临时把画面模式降到 Fancy。
     * Fabulous 下实体的半透明部分最后由后处理合成，合成阶段会把整屏 alpha 写成 1，
     * 既读不到玻璃/水的真实 alpha，背景也不再透明。
     */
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

    private VoidEntityCapture() {
    }

    // ==================== Backend ====================

    @Override
    public synchronized BufferedImage poll(EntityType<?> type, int size) {
        switch (phase) {
            case DONE -> {
                if (Objects.equals(current, type) && hiRes != null) {
                    return cache.computeIfAbsent(size, this::scaleTo);
                }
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
            default -> {
                return null; // WAIT_SYNC / READY：还在进行中
            }
        }
    }

    @Override
    public synchronized boolean isPending() {
        return phase == Phase.WAIT_SYNC || phase == Phase.READY;
    }

    @Override
    public synchronized boolean isFailed(EntityType<?> type) {
        return phase == Phase.FAILED && Objects.equals(failedFor, type);
    }

    @Override
    public synchronized void reset() {
        discardSpawned();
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
        // 渲染器探针：部分模组实体只有被正确投掷/放置后才有完整状态，
        // 直接放进世界渲染会在客户端渲染阶段 NPE 崩游戏。离屏渲染会吞异常，
        // 借它试渲染一次，吞到异常就放弃虚空拍照，回退到离屏路径。
        EntityIconRenderer.clearLastError();
        EntityIconRenderer.render(type, 32);
        Throwable probeError = EntityIconRenderer.getLastError();
        if (probeError != null) {
            fail(type, "renderer probe failed: " + probeError);
            return;
        }

        current = type;
        hiRes = null;
        bestImg = null;
        bestScore = -1;
        bestSemi = 0;
        cache.clear();
        failsafe = 0;
        reteleports = 0;
        respawns = 0;
        switchToFancy();
        suppressClouds();
        suppressHitboxes();
        suppressReach();
        ticksLeft = sceneReady ? WAIT_ENTITY : WAIT_DIMENSION;
        phase = Phase.WAIT_SYNC;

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
                // 1) 生成目标实体
                Entity e = spawnTarget(voidLevel, sp);
                if (e == null) {
                    return;
                }
                // 上一只实体或本次出场可能已经在场景里留下召唤物/区域效果云/闪电
                clearStrayEntities(voidLevel);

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
                double centerY = SPAWN.y + h * 0.5;
                // 绕实体偏转一点 + 抬高俯视，比正对更能看清侧面与顶面细节
                double yawRad = Math.toRadians(CAM_YAW_OFFSET_DEG);
                double camX = SPAWN.x + dist * Math.sin(yawRad);
                double camZ = SPAWN.z + dist * Math.cos(yawRad);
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
                ExporterLog.LOG.warn("[VoidCap] spawn runnable failed: {}", t);
            }
        });
        ExporterLog.LOG.info("[VoidCap] begin {} wait={}", type, ticksLeft);
    }

    private synchronized void fail(EntityType<?> type, String reason) {
        ExporterLog.LOG.warn("[VoidCap] give up {}: {}", type, reason);
        phase = Phase.FAILED;
        failedFor = type;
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
                Minecraft mc = Minecraft.getInstance();
                if (mc.level == null || !VOID_KEY.equals(mc.level.dimension())) {
                    fail(current, "not in void dimension: "
                            + (mc.level == null ? "null" : mc.level.dimension()));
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
                phase = Phase.READY;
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

    // ==================== 渲染阶段 ====================

    /** 渲染阶段，由各加载器的世界渲染事件转发过来。 */
    public enum Stage { BEFORE_ENTITIES, AFTER_ENTITIES, AFTER_LEVEL }

    public void onRenderStage(Stage stage) {
        if (phase != Phase.READY) {
            return;
        }
        if (stage == Stage.BEFORE_ENTITIES) {
            // 抹掉天空得到透明背景；虚空维度没有方块，此刻清空不会误删实体内容
            RenderSystem.clearColor(0.0F, 0.0F, 0.0F, 0.0F);
            RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            // 清掉准星拾取结果：方块/实体选中框会在实体之后绘制，混进 AFTER_LEVEL 的兜底帧
            mc().hitResult = null;
            return;
        }
        if (stage == Stage.AFTER_ENTITIES) {
            // Fancy 下实体自身的所有几何（含玻璃/水）在这里已全部提交，是干净的一帧
            mc().renderBuffers().bufferSource().endBatch();
            attempt("entities", 1);
            return;
        }
        if (stage == Stage.AFTER_LEVEL) {
            // 兜底帧：还混有粒子/天气等世界内容，只在实体帧为空时采用
            mc().renderBuffers().bufferSource().endBatch();
            attempt("level", 0);
            commit();
        }
    }

    private static Minecraft mc() {
        return Minecraft.getInstance();
    }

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

    /** 用当前帧缓冲尝试生成一张候选图，按“阶段优先级 + 半透明像素 + 像素数”择优。 */
    private void attempt(String stageName, int priority) {
        Minecraft mc = mc();
        RenderTarget target = mc.getMainRenderTarget();
        try {
            int w = target.width;
            int h = target.height;
            ByteBuffer buf = MemoryUtil.memAlloc(w * h * 4);
            try {
                buf.clear();
                // 1.21.2+ 的世界画面由帧图渲染，读回时显式绑定主目标作为读帧缓冲，
                // 避免读到屏幕缓冲或其它后处理目标。
                target.bindRead();
                try {
                    GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
                    GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
                } finally {
                    target.unbindRead();
                }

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
                // 背景是 alpha=0 的透明；若四角被填满说明读到的是脏帧（天空/云等整屏内容）
                if (dirtyCorners(img)) {
                    ExporterLog.LOG.warn("[VoidCap] attempt[{}] discarded: dirty frame", stageName);
                    return;
                }
                int pad = Math.max(2, (maxX - minX) / 40);
                minX = Math.max(0, minX - pad);
                minY = Math.max(0, minY - pad);
                maxX = Math.min(w - 1, maxX + pad);
                maxY = Math.min(h - 1, maxY + pad);
                // 阶段优先级最高（实体帧 > 世界帧），其次半透明像素，最后像素总数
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
        discardSpawned();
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
    private Entity spawnTarget(ServerLevel level, ServerPlayer owner) {
        EntityType<?> type = current;
        if (type == null) {
            return null;
        }
        Entity e;
        try {
            e = type.create(level, EntitySpawnReason.COMMAND);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {} ({})", type, t.toString());
            return null;
        }
        if (e == null) {
            ExporterLog.LOG.warn("[VoidCap] create entity failed: {}", type);
            return null;
        }
        e.setPos(SPAWN);
        // 无参构造出来的下落方块实体（含模组子类）可能没有方块状态，tick 时会直接 NPE。
        e = fixFallingBlockState(level, e);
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
        // 客户端解包崩溃断线。先序列化到内存 NBT 一次，失败就不进虚空世界。
        try {
            e.saveWithoutId(new CompoundTag());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidCap] NBT probe failed: {} ({})", type, t.toString());
            fail(current, "NBT probe failed: " + t);
            return null;
        }
        // 预 tick / 序列化可能改动姿态，重新摆回机位
        e.setPos(SPAWN);
        e.setOldPosAndRot();
        e.setYRot(0.0F);
        e.setXRot(0.0F);
        e.setDeltaMovement(Vec3.ZERO);
        if (!level.addFreshEntity(e)) {
            ExporterLog.LOG.warn("[VoidCap] addFreshEntity refused: {}", type);
            return null;
        }
        spawnedId = e.getUUID();
        return e;
    }

    /**
     * 下落方块实体的方块状态在无参构造/模组子类里可能为空，tick 会直接读父类字段而 NPE。
     * 直接写父类字段保留子类类型；反射失败时仅对原版类用带方块状态的构造器重建兜底。
     */
    private static Entity fixFallingBlockState(ServerLevel level, Entity e) {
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
                return ctor.newInstance(level, SPAWN.x, SPAWN.y, SPAWN.z,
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
        spawnTarget(level, owner);
    }

    /**
     * 清掉虚空维度里除目标实体（含其乘客）和玩家以外的所有实体。
     * 实体出场时可能召唤仆从、生成区域效果云或闪电，这些都会进入画面污染图标。
     */
    private void clearStrayEntities(ServerLevel level) {
        UUID targetId = spawnedId;
        List<Entity> extras = new ArrayList<>();
        for (Entity e : level.getAllEntities()) {
            if (e instanceof ServerPlayer) {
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
            clearStrayEntities(level);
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
            if (level == null) {
                return;
            }
            List<Entity> extras = new ArrayList<>();
            for (Entity e : level.getAllEntities()) {
                if (!(e instanceof ServerPlayer)) {
                    extras.add(e);
                }
            }
            for (Entity e : extras) {
                e.discard();
            }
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
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (id == null || server == null) {
            return;
        }
        server.execute(() -> {
            try {
                ServerLevel lvl = server.getLevel(VOID_KEY);
                if (lvl == null) {
                    lvl = server.getLevel(END_FALLBACK_KEY);
                }
                if (lvl == null) {
                    return;
                }
                Entity e = lvl.getEntity(id);
                if (e != null) {
                    e.discard();
                }
            } catch (Throwable ignored) {
            }
        });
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
                ExporterLog.LOG.warn("[VoidCap] restore failed: {}", t);
            }
        });
    }
}
