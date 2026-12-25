package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.DerivedLevelData;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.WorldData;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 按需补建辅助维度（{@code meowarchive:meow_world}、{@code meowarchive:meow_structure}）。
 *
 * <p>1.19.2 新建世界时 {@code WorldGenSettings.dimensions} 只含世界预设里的三个原版维度，
 * 模组数据包里的维度要等下一次重新载入存档时才会被合并进去。刚创建的新世界里
 * {@code server.getLevel(...)} 拿不到辅助维度，虚空拍照和结构抓取就会整批失败。
 * 这里在缺失时直接按数据包里的维度定义补建一个 {@code ServerLevel} 并登记到服务端维度表，
 * 存档里已有该维度时直接复用。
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

    /**
     * 确保辅助维度可用；已有则直接返回，缺失时尝试动态创建。
     * 创建必须在服务端线程执行，非服务端线程会自动调度过去。
     */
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
            LevelStem stem = loadStem(server, key.location());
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
            long seed = BiomeManager.obfuscateSeed(worldData.worldGenSettings().seed());
            ServerLevel level = new ServerLevel(server, Util.backgroundExecutor(), storage, levelData,
                    key, stem, NO_PROGRESS, false, seed, List.of(), false);
            levels.put(key, level);
            ExporterLog.LOG.info("已补建辅助维度：{}", key.location());
            return level;
        } catch (Throwable t) {
            ExporterLog.LOG.warn("补建辅助维度失败 {}: {}", key.location(), t.toString());
            return null;
        }
    }

    /** 从数据包（模组 jar 的 data/&lt;ns&gt;/dimension/&lt;name&gt;.json）解码维度定义。 */
    private static LevelStem loadStem(MinecraftServer server, ResourceLocation id) throws Exception {
        ResourceLocation file = new ResourceLocation(id.getNamespace(), "dimension/" + id.getPath() + ".json");
        Optional<Resource> resource = server.getResourceManager().getResource(file);
        if (!resource.isPresent()) {
            return null;
        }
        JsonElement json;
        try (InputStream in = resource.get().open()) {
            json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        return LevelStem.CODEC.parse(ops, json).getOrThrow(false,
                message -> ExporterLog.LOG.warn("解析辅助维度失败 {}: {}", id, message));
    }

    /** 服务端存档访问器：按字段类型查找，避免依赖各加载器的字段混淆名。 */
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

    /** 服务端维度表：按泛型类型 Map&lt;ResourceKey&lt;Level&gt;, ServerLevel&gt; 定位，不依赖字段名。 */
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
