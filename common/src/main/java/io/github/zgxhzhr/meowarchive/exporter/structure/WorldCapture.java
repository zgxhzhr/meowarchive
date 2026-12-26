package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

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
    private static final int BELOW_SURFACE = 48;
    /** 找群系位置：以 0 为中心按 quart 坐标扫描，步长 8 格、半径 1024 格。 */
    private static final int SCAN_RADIUS = 1024;
    private static final int SCAN_STEP = 8;
    /** 稀有群系补扫：更大范围、更粗步长（quart 坐标），只在常规扫描没找到时启用。 */
    private static final int WIDE_SCAN_RADIUS = 8192;
    private static final int WIDE_SCAN_STEP = 16;
    /** 群系切片为空时回退尝试的块坐标（相对于原点），用于自定义生成器的稀疏地形。 */
    private static final int[][] EMPTY_SLICE_RETRY_SPOTS = {
            {0, 0}, {256, 0}, {-256, 0}, {0, 256}, {0, -256},
            {512, 512}, {-512, 512}, {512, -512}, {-512, -512}
    };
    /** 维度切片的固定兜底取样点（块坐标），选点失败时用它。 */
    private static final int DIMENSION_SAMPLE_X = 0;
    private static final int DIMENSION_SAMPLE_Z = 0;
    /** 维度切片选点网格：±4096 格、步长 512 格。 */
    private static final int SPOT_RADIUS = 4096;
    private static final int SPOT_STEP = 512;

    private static final ResourceKey<Level> TERRAIN = dimension("meow_terrain");
    private static final ResourceKey<Level> TERRAIN_NETHER = dimension("meow_terrain_nether");
    private static final ResourceKey<Level> TERRAIN_END = dimension("meow_terrain_end");
    private static final ResourceKey<Level> OVERWORLD = ResourceKey.create(Registries.DIMENSION,
            Identifier.withDefaultNamespace("overworld"));
    private static final ResourceKey<Level> NETHER = ResourceKey.create(Registries.DIMENSION,
            Identifier.withDefaultNamespace("the_nether"));
    private static final ResourceKey<Level> END = ResourceKey.create(Registries.DIMENSION,
            Identifier.withDefaultNamespace("the_end"));

    // 每个服务器在自己的服务端线程上扫描。值仅保存资源键和坐标，不持有世界引用。
    private static final Map<MinecraftServer, Samples> SAMPLES = new WeakHashMap<>();

    private static final class Samples {
        final Map<Identifier, Spot> spots = new HashMap<>();
        final Set<Identifier> scanned = new HashSet<>();
        final Set<Identifier> wideScanned = new HashSet<>();
    }

    private static synchronized Samples samplesFor(MinecraftServer server) {
        return SAMPLES.computeIfAbsent(server, ignored -> new Samples());
    }

    private record Spot(ResourceKey<Level> dimension, int x, int z) {
    }

    private WorldCapture() {
    }

    private static ResourceKey<Level> dimension(String path) {
        return ResourceKey.create(Registries.DIMENSION,
                Identifier.fromNamespaceAndPath("meowarchive", path));
    }

    /** 列出命名空间里的群系。 */
    public static List<Identifier> listBiomes(MinecraftServer server, String namespace) {
        Registry<Biome> registry = server.registryAccess().lookupOrThrow(Registries.BIOME);
        List<Identifier> out = new ArrayList<>();
        for (Identifier id : registry.keySet()) {
            if (namespace == null || namespace.isBlank() || id.getNamespace().equals(namespace)) {
                out.add(id);
            }
        }
        out.sort(Comparator.comparing(Identifier::toString));
        return out;
    }

    /** 列出命名空间里的维度；本模组自己的采样维度不算玩家可见内容，跳过。 */
    public static List<Identifier> listDimensions(MinecraftServer server, String namespace) {
        Registry<LevelStem> registry = server.registryAccess().lookupOrThrow(Registries.LEVEL_STEM);
        List<Identifier> out = new ArrayList<>();
        for (Identifier id : registry.keySet()) {
            if (id.getNamespace().equals("meowarchive")) {
                continue;
            }
            if (namespace == null || namespace.isBlank() || id.getNamespace().equals(namespace)) {
                out.add(id);
            }
        }
        out.sort(Comparator.comparing(Identifier::toString));
        return out;
    }

    public static StructureData captureBiome(MinecraftServer server, Identifier id) {
        Registry<Biome> registry = server.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> holder = registry.get(id)
                .orElseThrow(() -> new IllegalStateException("群系不存在：" + id));
        JsonObject meta = new JsonObject();
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        encode(meta, "definition", Biome.DIRECT_CODEC, holder.value(), ops);
        JsonObject colors = colors(holder.value());

        StructureData data;
        Spot spot = spotFor(server, id);
        if (spot == null) {
            // 采样维度里扫不到（一般只属于其它维度的群系），只导元数据
            data = empty(id);
            meta.addProperty("terrain", "未在采样维度里找到该群系");
            ExporterLog.LOG.info("群系 {}：没找到地形样本，只导出元数据", id);
        } else {
            ServerLevel level = server.getLevel(spot.dimension());
            if (level == null) {
                throw new IllegalStateException("采样维度不可用：" + spot.dimension().identifier());
            }
            StructureData sampled = sliceBiomeWithFallback(level, id, spot.x(), spot.z());
            if (sampled == null) {
                data = empty(id);
                meta.addProperty("terrain", "采样维度没有可读取的地表（可能是虚空或自定义生成器）");
                ExporterLog.LOG.info("群系 {}：采样维度无地表，只导出元数据", id);
            } else {
                data = sampled;
            }
        }
        data.meta = meta;
        data.colors = colors;
        return data;
    }

    public static StructureData captureDimension(MinecraftServer server, Identifier id) {
        Registry<LevelStem> registry = server.registryAccess().lookupOrThrow(Registries.LEVEL_STEM);
        LevelStem stem = registry.getOptional(id).orElse(null);
        if (stem == null) {
            throw new IllegalStateException("维度不存在：" + id);
        }
        JsonObject meta = new JsonObject();
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        encode(meta, "definition", LevelStem.CODEC, stem, ops);
        encode(meta, "dimensionType", DimensionType.CODEC, stem.type(), ops);

        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, id);
        // 维度切片直接用真实维度：地形、群系分布、模组对生成器的改动都和游戏里一致
        ServerLevel level = server.getLevel(key);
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
            RandomState randomState = level.getChunkSource().randomState();
            int seaLevel = generator.getSeaLevel();
            BlockPos spot = scanSpot(generator, randomState, level, seaLevel, 1024);
            if (spot == null) {
                spot = scanSpot(generator, randomState, level, seaLevel, 0);
            }
            if (spot != null) {
                return spot;
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("维度取样点选择失败 {}: {}", level.dimension().identifier(), t.toString());
        }
        return new BlockPos(DIMENSION_SAMPLE_X, 0, DIMENSION_SAMPLE_Z);
    }

    /** 在 512 格网格上找最近的一个「地表高于海平面」的候选点。 */
    private static BlockPos scanSpot(ChunkGenerator generator, RandomState randomState,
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
                    height = generator.getBaseHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, level,
                            randomState);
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
    private static Spot spotFor(MinecraftServer server, Identifier biome) {
        Samples samples = samplesFor(server);
        Spot known = samples.spots.get(biome);
        if (known != null) {
            return known;
        }
        for (ResourceKey<Level> key : sampleDimensions(server)) {
            ServerLevel level = server.getLevel(key);
            if (level == null) {
                continue;
            }
            scan(level, SCAN_RADIUS, SCAN_STEP, samples.scanned, samples.spots, "地形采样");
            Spot found = samples.spots.get(biome);
            if (found != null) {
                return found;
            }
        }
        // 常规范围没找到时，对原版三维度做一次大范围粗步长补扫，覆盖稀有群系
        for (ResourceKey<Level> key : wideSampleDimensions()) {
            ServerLevel level = server.getLevel(key);
            if (level == null) {
                continue;
            }
            scan(level, WIDE_SCAN_RADIUS, WIDE_SCAN_STEP, samples.wideScanned, samples.spots, "地形补扫");
            Spot found = samples.spots.get(biome);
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
        List<ResourceKey<Level>> keys = new ArrayList<>(List.of(TERRAIN, TERRAIN_NETHER, TERRAIN_END));
        // 真实原版维度排在镜像之后：用于发现按维度注入群系的模组（如 Lithostitched），
        // 常规镜像能扫到的群系仍优先用镜像。
        keys.add(OVERWORLD);
        keys.add(NETHER);
        keys.add(END);
        try {
            for (Identifier id : server.registryAccess()
                    .lookupOrThrow(Registries.LEVEL_STEM).keySet()) {
                if (id.getNamespace().equals("meowarchive")) {
                    continue;
                }
                if (id.equals(OVERWORLD.identifier()) || id.equals(NETHER.identifier())
                        || id.equals(END.identifier())) {
                    continue;
                }
                keys.add(ResourceKey.create(Registries.DIMENSION, id));
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("枚举采样维度失败: {}", t.toString());
        }
        return keys;
    }

    private static void scan(ServerLevel level, int radius, int step,
                             Set<Identifier> scanned, Map<Identifier, Spot> spots, String label) {
        Identifier dimensionId = level.dimension().identifier();
        if (!scanned.add(dimensionId)) {
            return;
        }
        long startedAt = System.currentTimeMillis();
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        BiomeSource source = generator.getBiomeSource();
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        int found = 0;
        // 用 quart 坐标采样：正好是群系噪声的分辨率，和区块生成用的是同一套
        try {
            for (int qx = -radius; qx <= radius; qx += step) {
                for (int qz = -radius; qz <= radius; qz += step) {
                    Holder<Biome> holder = source.getNoiseBiome(qx, 16, qz, sampler);
                    ResourceKey<Biome> key = holder.unwrapKey().orElse(null);
                    if (key == null) {
                        continue;
                    }
                    if (!spots.containsKey(key.identifier())) {
                        spots.put(key.identifier(), new Spot(level.dimension(), qx << 2, qz << 2));
                        found++;
                    }
                }
            }
        } catch (Throwable t) {
            // 个别模组群系源不支持噪声采样，退回只导元数据
            ExporterLog.LOG.warn("地形采样失败 {}: {}", dimensionId, t.toString());
        }
        ExporterLog.LOG.info("{}：{} 扫到 {} 个群系，耗时 {} ms", label, dimensionId, found,
                System.currentTimeMillis() - startedAt);
    }

    /** 大范围补扫只覆盖原版三维度的镜像与真实维度，避免对模组维度做高成本广域采样。 */
    private static List<ResourceKey<Level>> wideSampleDimensions() {
        List<ResourceKey<Level>> keys = new ArrayList<>();
        keys.add(TERRAIN);
        keys.add(TERRAIN_NETHER);
        keys.add(TERRAIN_END);
        keys.add(OVERWORLD);
        keys.add(NETHER);
        keys.add(END);
        return keys;
    }

    /** 首点为空时只在同一群系的候选点重试；仍为空则返回 null（由调用方标记为仅元数据）。 */
    private static StructureData sliceBiomeWithFallback(ServerLevel level, Identifier id, int x, int z) {
        StructureData data = slice(level, id, new BlockPos(x, 0, z));
        if (data.nonAirCount > 0) {
            return data;
        }
        BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        ResourceKey<Biome> target = ResourceKey.create(Registries.BIOME, id);
        for (int[] retry : EMPTY_SLICE_RETRY_SPOTS) {
            if (retry[0] == x && retry[1] == z) {
                continue;
            }
            try {
                if (!source.getNoiseBiome(retry[0] >> 2, 16, retry[1] >> 2, sampler).is(target)) {
                    continue;
                }
                StructureData retryData = slice(level, id, new BlockPos(retry[0], 0, retry[1]));
                if (retryData.nonAirCount > 0) {
                    return retryData;
                }
            } catch (Throwable ignored) {
                // 自定义生成器个别位置可能失败，继续尝试下一个候选点
            }
        }
        return null;
    }

    /** 在指定位置生成 2×2 区块，截取地表上下的一段读成结构数据。 */
    private static StructureData slice(ServerLevel level, Identifier id, BlockPos spot) {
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
        int top = level.getMinY();
        for (int x = 0; x < span; x++) {
            for (int z = 0; z < span; z++) {
                int height = level.getHeight(Heightmap.Types.WORLD_SURFACE, blockX + x, blockZ + z);
                if (height > top) {
                    top = height;
                }
            }
        }
        int minY = Math.max(level.getMinY(), top - BELOW_SURFACE);
        int maxY = Math.min(level.getMinY() + level.getHeight() - 1, top + ABOVE_SURFACE);
        int height = Math.max(1, maxY - minY + 1);
        StructureData data = new StructureData(id, span, height, span);
        StructureCapture.readRegion(level, new BlockPos(blockX, minY, blockZ), span, height, span,
                data, new ArrayList<>());
        return StructureVolume.compact(data);
    }

    /** 只有元数据、没有地形时的占位数据（1×1×1 空体素，预览页只显示信息卡）。 */
    private static StructureData empty(Identifier id) {
        StructureData data = new StructureData(id, 1, 1, 1);
        data.terrainMissing = true;
        return data;
    }

    /** 群系色卡：天空、雾、水、水雾、草、树叶，供预览页画小色块。 */
    private static JsonObject colors(Biome biome) {
        BiomeSpecialEffects effects = biome.getSpecialEffects();
        net.minecraft.world.attribute.EnvironmentAttributeMap attributes = biome.getAttributes();
        JsonObject colors = new JsonObject();
        colors.addProperty("天空", hex(attribute(attributes,
                net.minecraft.world.attribute.EnvironmentAttributes.SKY_COLOR)));
        colors.addProperty("雾", hex(attribute(attributes,
                net.minecraft.world.attribute.EnvironmentAttributes.FOG_COLOR)));
        colors.addProperty("水", hex(effects.waterColor()));
        colors.addProperty("水雾", hex(attribute(attributes,
                net.minecraft.world.attribute.EnvironmentAttributes.WATER_FOG_COLOR)));
        colors.addProperty("草", hex(effects.grassColorOverride().orElse(0x79C05A)));
        colors.addProperty("树叶", hex(effects.foliageColorOverride().orElse(0x59AE30)));
        return colors;
    }

    /** 1.21.11 起天空、雾等颜色搬到环境属性表里，取不到时用属性默认值。 */
    private static int attribute(net.minecraft.world.attribute.EnvironmentAttributeMap map,
                                 net.minecraft.world.attribute.EnvironmentAttribute<Integer> attribute) {
        try {
            net.minecraft.world.attribute.EnvironmentAttributeMap.Entry<Integer, ?> entry = map.get(attribute);
            return entry == null ? attribute.defaultValue() : entry.applyModifier(attribute.defaultValue());
        } catch (Throwable t) {
            return attribute.defaultValue();
        }
    }

    private static String hex(int rgb) {
        return String.format("#%06X", rgb & 0xFFFFFF);
    }

    private static <T> void encode(JsonObject target, String key, Codec<T> codec, T value,
                                   RegistryOps<JsonElement> ops) {
        try {
            codec.encodeStart(ops, value).result().ifPresent(json -> target.add(key, json));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("元数据编码失败 {}: {}", key, t.toString());
        }
    }
}
