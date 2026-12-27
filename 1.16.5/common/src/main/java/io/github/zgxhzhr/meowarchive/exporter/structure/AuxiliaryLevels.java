package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.RegistryReadOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerResources;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.DerivedLevelData;
import net.minecraft.world.level.storage.ServerLevelData;
import net.minecraft.world.level.storage.WorldData;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 1.16.5 的存档创建时会把当时的维度（LevelStem）表写进 level.dat；之后模组新增的数据包
 * 维度（例如本模组的 meow_terrain*）不会自动补进旧存档的 WorldGenSettings，导致
 * {@code server.getLevel(key)} 一直返回 null。
 *
 * <p>这里在需要时按数据包里的 {@code dimension/<name>.json} 现场补建对应的 ServerLevel，
 * 并挂进服务端的维度表；采样用的维度不写盘，也不会影响玩家。
 */
public final class AuxiliaryLevels {
    private static final ChunkProgressListener NO_PROGRESS = new ChunkProgressListener() {
        @Override
        public void updateSpawnPos(ChunkPos pos) {
        }

        @Override
        public void onStatusChange(ChunkPos pos, ChunkStatus status) {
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
        if (!server.isSameThread()) {
            return server.submit(() -> ensureNow(server, key)).join();
        }
        return ensureNow(server, key);
    }

    private static synchronized ServerLevel ensureNow(MinecraftServer server, ResourceKey<Level> key) {
        ServerLevel existing = server.getLevel(key);
        if (existing != null) {
            return existing;
        }
        try {
            LevelStem stem = loadStem(server, key.location());
            if (stem == null) {
                return null;
            }
            ServerLevel level = createLevel(server, key, stem);
            if (level == null) {
                return null;
            }
            level.noSave = true;
            putLevel(server, key, level);
            return level;
        } catch (Throwable t) {
            ExporterLog.LOG.warn("补建维度 {} 失败: {}", key.location(), t.toString());
            return null;
        }
    }

    /** 先在存档已记录的维度表里找定义，找不到再按数据包 JSON 解析。 */
    public static LevelStem stem(MinecraftServer server, ResourceLocation id) {
        if (server == null || id == null) {
            return null;
        }
        try {
            for (Map.Entry<ResourceKey<LevelStem>, LevelStem> entry :
                    server.getWorldData().worldGenSettings().dimensions().entrySet()) {
                if (entry.getKey().location().equals(id)) {
                    return entry.getValue();
                }
            }
            return loadStem(server, id);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("读取维度定义失败 {}: {}", id, t.toString());
            return null;
        }
    }

    /** 列出数据包里所有 {@code data/<ns>/dimension/*.json} 的维度 ID。 */
    public static List<ResourceLocation> dataPackDimensionIds(MinecraftServer server) {
        List<ResourceLocation> out = new ArrayList<>();
        try {
            ResourceManager resources = resourceManager(server);
            if (resources == null) {
                return out;
            }
            for (ResourceLocation file : resources.listResources("dimension",
                    path -> path.endsWith(".json"))) {
                String path = file.getPath();
                if (!path.startsWith("dimension/") || !path.endsWith(".json")) {
                    continue;
                }
                String name = path.substring("dimension/".length(), path.length() - ".json".length());
                out.add(new ResourceLocation(file.getNamespace(), name));
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("枚举数据包维度失败: {}", t.toString());
        }
        return out;
    }

    private static LevelStem loadStem(MinecraftServer server, ResourceLocation id) throws Exception {
        ResourceManager resources = resourceManager(server);
        if (resources == null) {
            return null;
        }
        ResourceLocation file = new ResourceLocation(id.getNamespace(),
                "dimension/" + id.getPath() + ".json");
        if (!resources.hasResource(file)) {
            return null;
        }
        JsonElement json;
        try (Resource resource = resources.getResource(file);
             InputStream in = resource.getInputStream();
             InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            json = new JsonParser().parse(reader);
        }
        RegistryReadOps<JsonElement> ops = RegistryReadOps.create(JsonOps.INSTANCE, resources,
                registryHolder(server));
        DataResult<LevelStem> result = LevelStem.CODEC.parse(ops, json);
        LevelStem stem = result.result().orElse(null);
        if (stem == null) {
            ExporterLog.LOG.warn("维度定义解析失败：{}", id);
        }
        return stem;
    }

    private static ServerLevel createLevel(MinecraftServer server, ResourceKey<Level> key,
                                           LevelStem stem) throws Exception {
        WorldData worldData = server.getWorldData();
        ServerLevelData levelData = new DerivedLevelData(worldData, worldData.overworldData());
        Executor executor = typedField(server, Executor.class);
        net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess storage = typedField(server,
                net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess.class);
        long seed = BiomeManager.obfuscateSeed(worldData.worldGenSettings().seed());
        return new ServerLevel(server, executor, storage, levelData, key, stem.type(),
                NO_PROGRESS, stem.generator(), worldData.worldGenSettings().isDebug(), seed,
                Collections.emptyList(), false);
    }

    private static void putLevel(MinecraftServer server, ResourceKey<Level> key,
                                 ServerLevel level) throws Exception {
        Object overworld = server.getLevel(Level.OVERWORLD);
        for (Field field : MinecraftServer.class.getDeclaredFields()) {
            if (!Map.class.isAssignableFrom(field.getType())) {
                continue;
            }
            field.setAccessible(true);
            Object raw = field.get(server);
            if (!(raw instanceof Map)) {
                continue;
            }
            Map map = (Map) raw;
            if (overworld == null || map.containsValue(overworld)) {
                map.put(key, level);
                return;
            }
        }
        throw new IllegalStateException("找不到服务端维度表");
    }

    /** 读取服务端资源管理器；1.16.5 的 MinecraftServer 没有公开入口，沿用反射查找。 */
    public static ResourceManager resourceManager(MinecraftServer server) {
        if (server == null) {
            return null;
        }
        try {
            return resourceManagerChecked(server);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("读取服务端资源管理器失败: {}", t.toString());
            return null;
        }
    }

    private static ResourceManager resourceManagerChecked(MinecraftServer server) throws Exception {
        for (Field field : MinecraftServer.class.getDeclaredFields()) {
            if (ServerResources.class.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                ServerResources resources = (ServerResources) field.get(server);
                return resources == null ? null : resources.getResourceManager();
            }
        }
        return null;
    }

    private static net.minecraft.core.RegistryAccess.RegistryHolder registryHolder(MinecraftServer server) throws Exception {
        for (Field field : MinecraftServer.class.getDeclaredFields()) {
            if (net.minecraft.core.RegistryAccess.RegistryHolder.class.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                return (net.minecraft.core.RegistryAccess.RegistryHolder) field.get(server);
            }
        }
        RegistryAccess access = server.registryAccess();
        if (access instanceof net.minecraft.core.RegistryAccess.RegistryHolder) {
            return (net.minecraft.core.RegistryAccess.RegistryHolder) access;
        }
        throw new IllegalStateException("找不到注册表容器");
    }

    @SuppressWarnings("unchecked")
    private static <T> T typedField(MinecraftServer server, Class<T> type) throws Exception {
        for (Field field : MinecraftServer.class.getDeclaredFields()) {
            if (type.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                return (T) field.get(server);
            }
        }
        throw new IllegalStateException("找不到服务端字段：" + type.getSimpleName());
    }
}
