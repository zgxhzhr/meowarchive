package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.RegistryWriteOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 群系与维度的导出：注册表元数据 + 一块真实地形切片。
 *
 * <p>群系/维度本身没有「形状」，能导出的只有两样东西：
 * <ul>
 *   <li>定义 JSON：{@link Biome#DIRECT_CODEC} / {@link LevelStem#CODEC} 原样编码，
 *       温度、颜色、生成物、维度类型全在里面；</li>
 *   <li>地形切片：在专用采样维度里按该群系真实生成 2×2 区块，取地表上下的一段
 *       读成 {@link StructureData}，这样预览页和结构页共用同一套 3D 渲染。</li>
 * </ul>
 *
 * <p>采样维度是三个与原版生成器一致的镜像维度（主世界/下界/末地），
 * 默认没有结构覆盖，避免在玩家自己的存档里生成区块。
 * 群系位置靠扫多噪声采样器得到，每个维度只扫一次，结果在同一次导出里复用。
 */
public final class WorldCapture {
    /** 地形切片取 2×2 区块，32×32 格。 */
    private static final int SAMPLE_CHUNKS = 2;
    /** 切片在地表上下各留多少格。 */
    private static final int ABOVE_SURFACE = 8;
    private static final int BELOW_SURFACE = 24;
    /** 找群系位置：以 0 为中心按 quart 坐标扫描，步长 8 格、半径 1024 格。 */
    private static final int SCAN_RADIUS = 1024;
    private static final int SCAN_STEP = 8;
    /** 维度切片的固定兜底取样点（块坐标），选点失败时用它。 */
    private static final int DIMENSION_SAMPLE_X = 0;
    private static final int DIMENSION_SAMPLE_Z = 0;
    /** 维度切片选点网格：±4096 格、步长 512 格。 */
    private static final int SPOT_RADIUS = 4096;
    private static final int SPOT_STEP = 512;

    private static final ResourceKey<Level> TERRAIN = dimension("meow_terrain");
    private static final ResourceKey<Level> TERRAIN_NETHER = dimension("meow_terrain_nether");
    private static final ResourceKey<Level> TERRAIN_END = dimension("meow_terrain_end");
    private static final ResourceKey<Level> OVERWORLD = Level.OVERWORLD;
    private static final ResourceKey<Level> NETHER = Level.NETHER;
    private static final ResourceKey<Level> END = Level.END;

    /** 每个群系第一次被扫到时的位置；同一次运行里复用，不重复扫描。 */
    private static final Map<ResourceLocation, Spot> SPOTS = new HashMap<>();
    /** 已扫描过的采样维度。 */
    private static final Set<ResourceLocation> SCANNED = new HashSet<>();

    private static final class Spot {
        final ResourceKey<Level> dimension;
        final int x;
        final int z;

        Spot(ResourceKey<Level> dimension, int x, int z) {
            this.dimension = dimension;
            this.x = x;
            this.z = z;
        }
    }

    private WorldCapture() {
    }

    private static ResourceKey<Level> dimension(String path) {
        return ResourceKey.create(Registry.DIMENSION_REGISTRY,
                new ResourceLocation("meowarchive", path));
    }

    /** 列出命名空间里的群系。 */
    public static List<ResourceLocation> listBiomes(MinecraftServer server, String namespace) {
        Registry<Biome> registry = server.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY);
        List<ResourceLocation> out = new ArrayList<>();
        for (ResourceLocation id : registry.keySet()) {
            if (namespace == null || namespace.trim().isEmpty() || id.getNamespace().equals(namespace)) {
                out.add(id);
            }
        }
        out.sort(Comparator.comparing(ResourceLocation::toString));
        return out;
    }

    /** 列出命名空间里的维度；本模组自己的采样维度不算玩家可见内容，跳过。 */
    public static List<ResourceLocation> listDimensions(MinecraftServer server, String namespace) {
        // 1.16.5 的 LevelStem 不在 server.registryAccess() 里，而是存在 WorldGenSettings.dimensions；
        // 旧存档还缺少之后新增的模组数据包维度，所以再补上数据包 dimension/*.json 里的定义。
        java.util.Set<ResourceLocation> ids = new java.util.LinkedHashSet<>();
        ids.addAll(AuxiliaryLevels.dataPackDimensionIds(server));
        try {
            for (java.util.Map.Entry<ResourceKey<LevelStem>, LevelStem> entry :
                    server.getWorldData().worldGenSettings().dimensions().entrySet()) {
                ids.add(entry.getKey().location());
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("枚举存档维度失败: {}", t.toString());
        }
        List<ResourceLocation> out = new ArrayList<>();
        for (ResourceLocation id : ids) {
            if (id.getNamespace().equals("meowarchive")) {
                continue;
            }
            if (namespace == null || namespace.trim().isEmpty() || id.getNamespace().equals(namespace)) {
                out.add(id);
            }
        }
        out.sort(Comparator.comparing(ResourceLocation::toString));
        return out;
    }

    public static StructureData captureBiome(MinecraftServer server, ResourceLocation id) {
        Registry<Biome> registry = server.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY);
        Biome biome = registry.get(id);
        if (biome == null) {
            throw new IllegalStateException("群系不存在：" + id);
        }
        JsonObject meta = new JsonObject();
        DynamicOps<JsonElement> ops = RegistryWriteOps.create(JsonOps.INSTANCE, server.registryAccess());
        encode(meta, "definition", Biome.DIRECT_CODEC, biome, ops);
        JsonObject colors = colors(biome.getSpecialEffects());

        StructureData data;
        Spot spot = spotFor(server, id);
        if (spot == null) {
            // 采样维度里扫不到（一般只属于其它维度的群系），只导元数据
            data = empty(id);
            meta.addProperty("terrain", "未在采样维度里找到该群系");
            ExporterLog.LOG.info("群系 {}：没找到地形样本，只导出元数据", id);
        } else {
            ServerLevel level = server.getLevel(spot.dimension);
            if (level == null) {
                level = AuxiliaryLevels.ensure(server, spot.dimension);
            }
            if (level == null) {
                throw new IllegalStateException("采样维度不可用：" + spot.dimension.location());
            }
            data = slice(level, id, new BlockPos(spot.x, 0, spot.z));
        }
        data.meta = meta;
        data.colors = colors;
        return data;
    }

    public static StructureData captureDimension(MinecraftServer server, ResourceLocation id) {
        LevelStem stem = AuxiliaryLevels.stem(server, id);
        if (stem == null) {
            throw new IllegalStateException("维度不存在：" + id);
        }
        JsonObject meta = new JsonObject();
        DynamicOps<JsonElement> ops = RegistryWriteOps.create(JsonOps.INSTANCE, server.registryAccess());
        encode(meta, "definition", LevelStem.CODEC, stem, ops);
        encode(meta, "dimensionType", DimensionType.CODEC, stem.typeSupplier(), ops);

        ResourceKey<Level> key = ResourceKey.create(Registry.DIMENSION_REGISTRY, id);
        // 维度切片直接用真实维度：地形、群系分布、模组对生成器的改动都和游戏里一致；
        // 旧存档缺少的模组数据包维度按 JSON 现场补建
        ServerLevel level = AuxiliaryLevels.ensure(server, key);
        if (level == null) {
            level = server.overworld();
        }
        StructureData data;
        try {
            data = slice(level, id, dimensionSpot(level));
        } catch (Throwable t) {
            data = empty(id);
            meta.addProperty("terrain", "地形生成失败：" + t.getMessage());
            ExporterLog.LOG.warn("维度 {} 地形切片失败: {}", id, t.toString());
        }
        data.meta = meta;
        return data;
    }

    /**
     * 维度切片的取样点。
     *
     * <p>只用生成器自己的两份数据挑点，不靠群系名字猜：先用 {@code getBaseHeight}
     * （WORLD_SURFACE_WG，不生成区块就能拿到近似地表高度）筛掉海面和低洼，
     * 再取离原点最近的那个点。优先避开原点 1024 格以内，免得截到出生点平台或玩家建筑。
     */
    private static BlockPos dimensionSpot(ServerLevel level) {
        try {
            ChunkGenerator generator = level.getChunkSource().getGenerator();
            int seaLevel = generator.getSeaLevel();
            BlockPos spot = scanSpot(generator, level, seaLevel, 1024);
            if (spot == null) {
                spot = scanSpot(generator, level, seaLevel, 0);
            }
            if (spot != null) {
                return spot;
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("维度取样点选择失败 {}: {}", level.dimension().location(), t.toString());
        }
        return new BlockPos(DIMENSION_SAMPLE_X, 0, DIMENSION_SAMPLE_Z);
    }

    /** 在 512 格网格上找最近的一个「地表高于海平面」的候选点。 */
    private static BlockPos scanSpot(ChunkGenerator generator,
                                     ServerLevel level, int seaLevel, int minDistance) {
        BlockPos best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (int x = -SPOT_RADIUS; x <= SPOT_RADIUS; x += SPOT_STEP) {
            for (int z = -SPOT_RADIUS; z <= SPOT_RADIUS; z += SPOT_STEP) {
                int distance = Math.abs(x) + Math.abs(z);
                if (distance < minDistance || distance >= bestDistance) {
                    continue;
                }
                int height;
                try {
                    height = generator.getBaseHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG);
                } catch (Throwable t) {
                    continue;
                }
                if (height <= seaLevel + 2) {
                    continue;
                }
                best = new BlockPos(x, 0, z);
                bestDistance = distance;
            }
        }
        return best;
    }

    /** 找群系位置：先扫三个原版采样维度，再扫所有模组维度自己的群系源。 */
    private static Spot spotFor(MinecraftServer server, ResourceLocation biome) {
        Spot known = SPOTS.get(biome);
        if (known != null) {
            return known;
        }
        for (ResourceKey<Level> key : sampleDimensions(server)) {
            ServerLevel level = server.getLevel(key);
            if (level == null) {
                level = AuxiliaryLevels.ensure(server, key);
            }
            if (level == null) {
                continue;
            }
            scan(level);
            Spot found = SPOTS.get(biome);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /**
     * 需要扫描的维度：三个原版采样维度 + 注册表里其它维度（模组维度）。
     * 原版三维度用镜像维度采样，避免在玩家存档里生成区块；模组维度只能用它自己。
     */
    private static List<ResourceKey<Level>> sampleDimensions(MinecraftServer server) {
        java.util.Set<ResourceKey<Level>> keys = new java.util.LinkedHashSet<>();
        keys.add(TERRAIN);
        keys.add(TERRAIN_NETHER);
        keys.add(TERRAIN_END);
        try {
            for (java.util.Map.Entry<ResourceKey<LevelStem>, LevelStem> entry :
                    server.getWorldData().worldGenSettings().dimensions().entrySet()) {
                ResourceLocation id = entry.getKey().location();
                if (id.getNamespace().equals("meowarchive")) {
                    continue;
                }
                if (id.equals(OVERWORLD.location()) || id.equals(NETHER.location())
                        || id.equals(END.location())) {
                    continue;
                }
                keys.add(ResourceKey.create(Registry.DIMENSION_REGISTRY, id));
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("枚举存档采样维度失败: {}", t.toString());
        }
        try {
            for (ResourceLocation id : AuxiliaryLevels.dataPackDimensionIds(server)) {
                if (id.getNamespace().equals("meowarchive")) {
                    continue;
                }
                if (id.equals(OVERWORLD.location()) || id.equals(NETHER.location())
                        || id.equals(END.location())) {
                    continue;
                }
                keys.add(ResourceKey.create(Registry.DIMENSION_REGISTRY, id));
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("枚举数据包采样维度失败: {}", t.toString());
        }
        return new ArrayList<>(keys);
    }

    /** 扫一遍该采样维度的多噪声采样器，记录每个群系第一次出现的位置。 */
    private static void scan(ServerLevel level) {
        ResourceLocation dimensionId = level.dimension().location();
        if (!SCANNED.add(dimensionId)) {
            return;
        }
        long startedAt = System.currentTimeMillis();
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        BiomeSource source = generator.getBiomeSource();
        Registry<Biome> biomeRegistry = level.getServer().registryAccess()
                .registryOrThrow(Registry.BIOME_REGISTRY);
        int found = 0;
        // 用 quart 坐标采样：正好是群系噪声的分辨率，和区块生成用的是同一套
        try {
            for (int qx = -SCAN_RADIUS; qx <= SCAN_RADIUS; qx += SCAN_STEP) {
                for (int qz = -SCAN_RADIUS; qz <= SCAN_RADIUS; qz += SCAN_STEP) {
                    Biome biome = source.getNoiseBiome(qx, 16, qz);
                    ResourceLocation key = biomeRegistry.getKey(biome);
                    if (key == null) {
                        continue;
                    }
                    if (SPOTS.putIfAbsent(key,
                            new Spot(level.dimension(), qx << 2, qz << 2)) == null) {
                        found++;
                    }
                }
            }
        } catch (Throwable t) {
            // 个别模组群系源不支持噪声采样，退回只导元数据
            ExporterLog.LOG.warn("地形采样失败 {}: {}", dimensionId, t.toString());
        }
        ExporterLog.LOG.info("地形采样：{} 扫到 {} 个群系，耗时 {} ms", dimensionId, found,
                System.currentTimeMillis() - startedAt);
    }

    /** 在指定位置生成 2×2 区块，截取地表上下的一段读成结构数据。 */
    private static StructureData slice(ServerLevel level, ResourceLocation id, BlockPos spot) {
        int chunkX = spot.getX() >> 4;
        int chunkZ = spot.getZ() >> 4;
        for (int dx = 0; dx < SAMPLE_CHUNKS; dx++) {
            for (int dz = 0; dz < SAMPLE_CHUNKS; dz++) {
                level.getChunk(chunkX + dx, chunkZ + dz, ChunkStatus.FULL, true);
            }
        }
        int blockX = chunkX << 4;
        int blockZ = chunkZ << 4;
        int span = SAMPLE_CHUNKS * 16;
        int top = 0;
        for (int x = 0; x < span; x++) {
            for (int z = 0; z < span; z++) {
                int height = level.getHeight(Heightmap.Types.WORLD_SURFACE, blockX + x, blockZ + z);
                if (height > top) {
                    top = height;
                }
            }
        }
        int minY = Math.max(0, top - BELOW_SURFACE);
        int maxY = Math.min(255, top + ABOVE_SURFACE);
        int height = Math.max(1, maxY - minY + 1);
        StructureData data = new StructureData(id, span, height, span);
        StructureCapture.readRegion(level, new BlockPos(blockX, minY, blockZ), span, height, span,
                data, new ArrayList<>());
        return StructureCapture.compact(data);
    }

    /** 只有元数据、没有地形时的占位数据（1×1×1 空体素，预览页只显示信息卡）。 */
    private static StructureData empty(ResourceLocation id) {
        StructureData data = new StructureData(id, 1, 1, 1);
        data.terrainMissing = true;
        return data;
    }

    /** 群系色卡：天空、雾、水、水雾、草、树叶，供预览页画小色块。 */
    private static JsonObject colors(BiomeSpecialEffects effects) {
        JsonObject colors = new JsonObject();
        colors.addProperty("天空", hex(effects.getSkyColor()));
        colors.addProperty("雾", hex(effects.getFogColor()));
        colors.addProperty("水", hex(effects.getWaterColor()));
        colors.addProperty("水雾", hex(effects.getWaterFogColor()));
        colors.addProperty("草", hex(effects.getGrassColorOverride().orElse(0x79C05A)));
        colors.addProperty("树叶", hex(effects.getFoliageColorOverride().orElse(0x59AE30)));
        return colors;
    }

    private static String hex(int rgb) {
        return String.format("#%06X", rgb & 0xFFFFFF);
    }

    private static <T> void encode(JsonObject target, String key, Codec<T> codec, T value,
                                   DynamicOps<JsonElement> ops) {
        try {
            codec.encodeStart(ops, value).result().ifPresent(json -> target.add(key, json));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("元数据编码失败 {}: {}", key, t.toString());
        }
    }
}
