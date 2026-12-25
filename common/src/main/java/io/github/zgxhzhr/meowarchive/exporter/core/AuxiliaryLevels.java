package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.Util;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.DerivedLevelData;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.WorldData;
import net.minecraft.world.RandomSequences;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;

/**
 * 按需补建辅助维度：旧存档或新建存档里可能没有加载数据包新增的维度
 * （例如本模组的地形采样维度、虚空拍照维度），这里直接按当前维度注册表补建 ServerLevel
 * 并登记到服务端维度表，避免导出群系/结构时整批找不到维度。
 */
public final class AuxiliaryLevels {
    private static final ChunkProgressListener NO_PROGRESS = new ChunkProgressListener() {
        @Override
        public void updateSpawnPos(ChunkPos chunkPos) {
        }

        @Override
        public void onStatusChange(ChunkPos chunkPos, ChunkStatus chunkStatus) {
        }

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }
    };

    private AuxiliaryLevels() {
    }

    public static ServerLevel ensure(MinecraftServer server, ResourceKey<Level> key) {
        if (server == null || key == null) {
            return null;
        }
        ServerLevel existing = server.getLevel(key);
        if (existing != null) {
            return existing;
        }
        if (server.isSameThread()) {
            return create(server, key);
        }
        try {
            return server.submit(() -> create(server, key)).join();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("调度创建辅助维度失败 {}: {}", key.location(), t.toString());
            return null;
        }
    }

    private static synchronized ServerLevel create(MinecraftServer server, ResourceKey<Level> key) {
        ServerLevel existing = server.getLevel(key);
        if (existing != null) {
            return existing;
        }
        try {
            LevelStem stem = server.registryAccess().registryOrThrow(Registries.LEVEL_STEM)
                    .get(key.location());
            if (stem == null) {
                ExporterLog.LOG.warn("辅助维度定义缺失：{}", key.location());
                return null;
            }
            LevelStorageSource.LevelStorageAccess storage = storageAccess(server);
            Map<ResourceKey<Level>, ServerLevel> levels = levelsMap(server);
            if (storage == null || levels == null) {
                ExporterLog.LOG.warn("无法访问服务端存档/维度表，无法补建辅助维度：{}", key.location());
                return null;
            }
            WorldData worldData = server.getWorldData();
            DerivedLevelData levelData = new DerivedLevelData(worldData, worldData.overworldData());
            long seed = BiomeManager.obfuscateSeed(worldData.worldGenOptions().seed());
            ServerLevel level = new ServerLevel(server, Util.backgroundExecutor(), storage, levelData, key,
                    stem, NO_PROGRESS, false, seed, List.of(), false, new RandomSequences(seed));
            levels.put(key, level);
            ExporterLog.LOG.info("已补建辅助维度：{}", key.location());
            return level;
        } catch (Throwable t) {
            ExporterLog.LOG.warn("补建辅助维度失败 {}: {}", key.location(), t.toString());
            return null;
        }
    }

    private static LevelStorageSource.LevelStorageAccess storageAccess(MinecraftServer server) {
        for (Field field : MinecraftServer.class.getDeclaredFields()) {
            if (LevelStorageSource.LevelStorageAccess.class.isAssignableFrom(field.getType())) {
                try {
                    field.setAccessible(true);
                    return (LevelStorageSource.LevelStorageAccess) field.get(server);
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<ResourceKey<Level>, ServerLevel> levelsMap(MinecraftServer server) {
        for (Field field : MinecraftServer.class.getDeclaredFields()) {
            Type type = field.getGenericType();
            if (!(type instanceof ParameterizedType)) {
                continue;
            }
            ParameterizedType parameterized = (ParameterizedType) type;
            if (parameterized.getRawType() != Map.class) {
                continue;
            }
            Type[] arguments = parameterized.getActualTypeArguments();
            if (arguments.length == 2 && arguments[0] == ResourceKey.class && arguments[1] == ServerLevel.class) {
                try {
                    field.setAccessible(true);
                    return (Map<ResourceKey<Level>, ServerLevel>) field.get(server);
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return null;
    }
}
