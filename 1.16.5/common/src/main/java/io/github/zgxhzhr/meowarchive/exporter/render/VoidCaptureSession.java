package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/** 同一批次共用的服务端现场。玩家和时间快照都只在原服务端线程上读写。 */
final class VoidCaptureSession {
    final MinecraftServer server;
    final UUID playerId;
    private ServerLevel scene;
    private long dayTime;
    private PlayerSnapshot original;
    volatile boolean ready;

    private static final class PlayerSnapshot {
        final ResourceKey<Level> dimension;
        final Vec3 position;
        final float yaw;
        final float pitch;
        final boolean noGravity;
        final boolean mayFly;
        final boolean flying;
        final Vec3 movement;
        final float fallDistance;

        PlayerSnapshot(ResourceKey<Level> dimension, Vec3 position, float yaw, float pitch, boolean noGravity, boolean mayFly, boolean flying, Vec3 movement, float fallDistance) {
            this.dimension = dimension;
            this.position = position;
            this.yaw = yaw;
            this.pitch = pitch;
            this.noGravity = noGravity;
            this.mayFly = mayFly;
            this.flying = flying;
            this.movement = movement;
            this.fallDistance = fallDistance;
        }

        PlayerSnapshot(ServerPlayer player) {
            this(player.getLevel().dimension(), player.position(), player.yRot, player.xRot,
                    player.isNoGravity(), player.abilities.mayfly, player.abilities.flying,
                    player.getDeltaMovement(), player.fallDistance);
        }
    }

    VoidCaptureSession(MinecraftServer server, UUID playerId) {
        this.server = server;
        this.playerId = playerId;
    }

    void prepare(ServerLevel level) {
        if (scene == null) {
            dayTime = level.getDayTime();
            scene = level;
        }
        level.setDayTime(6000L);
    }

    void position(ServerPlayer player, Vec3 feet, float yaw, float pitch) {
        if (original == null) original = new PlayerSnapshot(player);
        player.setNoGravity(true);
        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0;
        player.abilities.mayfly = true;
        player.abilities.flying = true;
        player.teleportTo(scene, feet.x, feet.y, feet.z, yaw, pitch);
        player.onUpdateAbilities();
        ready = true;
    }

    /** 在本批次所有生成、重定位和清理任务之后执行。即使生成失败也可能已修改时间。 */
    void restore() {
        try {
            if (scene != null) scene.setDayTime(dayTime);
        } finally {
            if (original != null) restorePlayer(original);
        }
    }

    private void restorePlayer(PlayerSnapshot saved) {
        ServerPlayer player = server.getPlayerList().getPlayer(playerId);
        if (player == null) {
            ExporterLog.LOG.warn("[VoidCap] player no longer connected: {}", playerId);
            return;
        }
        try {
            ServerLevel back = server.getLevel(saved.dimension);
            if (back != null) {
                Vec3 pos = saved.position;
                player.teleportTo(back, pos.x, pos.y, pos.z, saved.yaw, saved.pitch);
                player.setDeltaMovement(saved.movement);
                player.fallDistance = saved.fallDistance;
            }
        } finally {
            player.setNoGravity(saved.noGravity);
            player.abilities.mayfly = saved.mayFly;
            player.abilities.flying = saved.flying;
            player.onUpdateAbilities();
        }
    }
}
