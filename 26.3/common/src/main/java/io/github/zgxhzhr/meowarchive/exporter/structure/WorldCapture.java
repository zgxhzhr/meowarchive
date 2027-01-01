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
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;

/**
 * 群系与维度的导出：注册表元数据 + 一块真实地形切片。
 *
 * <p>群系/维度本身没有「形状」，能导出的只有两样东西：
 * <ul>
 *   <li>定义 JSON：{@link Biome#DIRECT_CODEC} / {@link LevelStem#CODEC} 原样编码，
 *       温度、颜色、生成物、维度类型全在里面；</li>
 *   <li>地形切片：优先读取游戏内的实际维度，再尝试普通主世界与三种专用镜像；
 *       只有位置和地表都不可用时才走内存生成。</li>
 * </ul>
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

    // 与主世界使用相同的维度类型，允许检查 DimensionType 的模组在启动阶段注入群系。
    private static final ResourceKey<Level> NORMAL = dimension("meow_terrain_normal");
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
        final Map<Identifier, Map<Identifier, Spot>> byDimension = new HashMap<>();
        final Set<Identifier> scanned = new HashSet<>();
        final Set<Identifier> wideScanned = new HashSet<>();
    }

    private static synchronized Samples samplesFor(MinecraftServer server) {
        return SAMPLES.computeIfAbsent(server, ignored -> new Samples());
    }

    private record Point(int x, int y, int z, boolean surface) {}

    // 每个群系保留分布在整片搜索区的候选点，防止总选在扫描线刚擦过的边缘。
    private static final class Spot {
        private final Point[] candidates = new Point[48];
        private final java.util.Random random = new java.util.Random(1729);
        private int count;

        void accept(int x, int y, int z) {
            int slot = count < candidates.length ? count : random.nextInt(count + 1);
            count++;
            if (slot < candidates.length) candidates[slot] = new Point(x, y, z, false);
        }

        Point choose(ServerLevel level, Identifier id) {
            var generator = level.getChunkSource().getGenerator();
            var source = generator.getBiomeSource();
            var randomState = level.getChunkSource().randomState();
            var key = ResourceKey.create(Registries.BIOME, id);
            // 26.3 起群系噪声采样改由 BiomeResolver 提供，不再接受 Climate.Sampler。
            var resolver = source.createCachingResolver(randomState);
            Point best = candidates[0];
            int bestScore = -1;
            for (int i = 0; i < Math.min(count, candidates.length); i++) {
                Point point = candidates[i];
                int x = point.x(), z = point.z(), y = point.y();
                boolean surface = false;
                if (!level.dimensionType().hasCeiling()) {
                    try {
                        int top = generator.getBaseHeight(x,z,Heightmap.Types.WORLD_SURFACE_WG,level,randomState)-1;
                        surface = top >= level.getMinY() &&
                                resolver.getNoiseBiome(x>>2,top>>2,z>>2).is(key);
                        if (surface) y = top;
                    } catch (RuntimeException ignored) {
                        // 不支持高度预查询的生成器仍可按实际噪声选址。
                    }
                }
                int score = surface ? 500 : 0;
                for (int dx=-4; dx<=4; dx++) for (int dz=-4; dz<=4; dz++) {
                    if (resolver.getNoiseBiome((x>>2)+dx*7,y>>2,(z>>2)+dz*7).is(key))
                        score += Math.max(Math.abs(dx),Math.abs(dz)) <= 1 ? 6 : 1;
                }
                if (score > bestScore) {
                    best = new Point(x,y,z,surface);
                    bestScore = score;
                }
                if (score==626) break;
            }
            return best;
        }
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
        Set<Identifier> defined = new TreeSet<>(Comparator.comparing(Identifier::toString));
        try {
            for (Identifier id : server.registryAccess()
                    .lookupOrThrow(Registries.LEVEL_STEM).keySet()) {
                defined.add(id);
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("枚举维度注册表失败: {}", t.toString());
        }
        try {
            for (ResourceKey<LevelStem> key : server.getWorldGenSettings().dimensions().dimensions().keySet()) {
                defined.add(key.identifier());
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("枚举存档维度表失败: {}", t.toString());
        }
        return dimensionIds(defined, server.levelKeys(), namespace);
    }

    static List<Identifier> dimensionIds(Set<Identifier> defined, Set<ResourceKey<Level>> loaded,
                                         String namespace) {
        Set<Identifier> ids = new TreeSet<>(Comparator.comparing(Identifier::toString));
        ids.addAll(defined);
        for (var key : loaded) ids.add(key.identifier());
        ids.removeIf(id -> id.getNamespace().equals("meowarchive")
                || (namespace != null && !namespace.isBlank() && !namespace.equals(id.getNamespace())));
        return List.copyOf(ids);
    }

    public static StructureData captureBiome(MinecraftServer server, Identifier id) {
        Registry<Biome> registry = server.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> holder = registry.get(id)
                .orElseThrow(() -> new IllegalStateException("群系不存在：" + id));
        JsonObject meta = new JsonObject();
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        encode(meta, "definition", Biome.DIRECT_CODEC, holder.value(), ops);

        StructureData data = biomeTerrain(server, id, holder, meta);
        ServerLevel sampleLevel = server.overworld();
        BlockPos samplePos = BlockPos.ZERO;
        if (meta.has("terrainSource") && meta.get("terrainSource").isJsonObject()) {
            var source = meta.getAsJsonObject("terrainSource");
            if (source.has("dimension")) {
                try {
                    ServerLevel found = server.getLevel(ResourceKey.create(Registries.DIMENSION,
                            Identifier.parse(source.get("dimension").getAsString())));
                    if (found != null) sampleLevel = found;
                } catch (RuntimeException ignored) {
                    // 保留主世界作为色卡采样维度
                }
            }
            if (source.has("x") && source.has("z")) {
                samplePos = new BlockPos(source.get("x").getAsInt(), 0, source.get("z").getAsInt());
            }
        }
        data.meta = meta;
        DimensionSky.attach(server, data, meta.getAsJsonObject("terrainSource"), holder.value());
        data.colors = sampleLevel == null ? new JsonObject() : colors(holder.value(), sampleLevel, samplePos);
        return data;
    }

    public static StructureData captureDimension(MinecraftServer server, Identifier id) {
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, id);
        ServerLevel level = server.getLevel(key);
        // 动态加入的维度可能只存在于服务端。使用实际运行的生成器，保留模组的修改。
        LevelStem stem = level != null
                ? new LevelStem(level.dimensionTypeRegistration(), level.getChunkSource().getGenerator())
                : server.getWorldGenSettings().dimensions().dimensions()
                        .get(ResourceKey.create(Registries.LEVEL_STEM, id));
        if (stem == null) {
            stem = server.registryAccess().lookupOrThrow(Registries.LEVEL_STEM).getValue(id);
        }
        if (stem == null) {
            throw new IllegalStateException("维度不存在：" + id);
        }
        JsonObject meta = new JsonObject();
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        encode(meta, "definition", LevelStem.CODEC, stem, ops);
        encode(meta, "dimensionType", DimensionType.CODEC, stem.type(), ops);

        StructureData data = null;
        if (level != null) {
            BlockPos spot = dimensionSpot(level);
            data = trySlice(level, id, spot.getX(), spot.getZ(), meta);
            if (data == null && (spot.getX() != 0 || spot.getZ() != 0)) {
                data = trySlice(level, id, 0, 0, meta);
            }
        }
        if (data == null) {
            String reason = level == null ? "该维度未加载" : "未取得该维度的真实地表";
            meta.addProperty("terrain", reason);
            if (stem.generator() instanceof NoiseBasedChunkGenerator noise) {
                var profile = new TerrainPreview.Profile(id, noise.generatorSettings());
                data = TerrainPreview.generate(server.registryAccess(),
                        server.getWorldGenSettings().options().seed(), id, profile,
                        noise.getBiomeSource(), null, meta);
            }
            if (data == null) data = empty(id, meta);
        }
        DimensionSky.attach(data, id, stem.type().value(), null);
        data.meta = meta;
        return data;
    }

    private static StructureData biomeTerrain(MinecraftServer server, Identifier id,
                                               Holder<Biome> target, JsonObject meta) {
        Samples samples = samplesFor(server);
        TerrainPreview.Profile profile = null;
        boolean located = false;
        var dimensions = sampleDimensions(server);
        for (boolean wide : new boolean[]{false, true}) {
            for (var key : dimensions) {
                try {
                    ServerLevel level = server.getLevel(key);
                    if (level == null) continue;
                    var generator = level.getChunkSource().getGenerator();
                    var source = generator.getBiomeSource();
                    var dimensionId = key.identifier();
                    Map<Identifier, Spot> spots = samples.byDimension.computeIfAbsent(
                            dimensionId, ignored -> new HashMap<>());
                    if (wide) {
                        if (spots.containsKey(id) || !shouldScanWide(source, id)) continue;
                        // 只有明确包含目标的模组群系源才执行广域补扫。
                        if (!wideSampleDimensions().contains(key) && !source.possibleBiomes().contains(target)) continue;
                        scan(level, WIDE_SCAN_RADIUS, WIDE_SCAN_STEP, samples.wideScanned, spots, "地形补扫");
                    } else {
                        scan(level, SCAN_RADIUS, SCAN_STEP, samples.scanned, spots, "地形采样");
                    }
                    Spot spot = spots.get(id);
                    if (generator instanceof NoiseBasedChunkGenerator noise
                            && (spot != null || (profile == null && source.possibleBiomes().contains(target)))) {
                        profile = new TerrainPreview.Profile(dimensionId, noise.generatorSettings());
                    }
                    if (spot == null) continue;
                    located = true;
                    Point center = spot.choose(level, id);
                    var data = sliceBiomeWithFallback(level, id, center.x(), center.z(), meta);
                    if (data != null) {
                        var terrain = meta.getAsJsonObject("terrainSource");
                        if (terrain != null) {
                            terrain.addProperty("sampleY",center.y());
                            terrain.addProperty("surfaceCandidate",center.surface());
                        }
                        return data;
                    }
                } catch (RuntimeException failure) {
                    ExporterLog.LOG.warn("群系 {} 在 {} 采样失败，继续尝试", id, key.identifier(), failure);
                }
            }
        }
        meta.addProperty("terrain", located ? "已定位群系，未取得真实地表" : "未在采样维度里找到该群系");
        try {
            if (profile == null) profile = TerrainPreview.preset(server.registryAccess(), target);
            var data = TerrainPreview.fixed(server.registryAccess(),
                    server.getWorldGenSettings().options().seed(), id, profile, target, meta);
            if (data != null) return data;
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("群系 {} 无法生成参考地形", id, failure);
        }
        return empty(id, meta);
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

    private static List<ResourceKey<Level>> sampleDimensions(MinecraftServer server) {
        var keys = new ArrayList<ResourceKey<Level>>();
        for (Identifier id : dimensionIds(Set.of(), server.levelKeys(), null)) {
            keys.add(ResourceKey.create(Registries.DIMENSION, id));
        }
        keys.addAll(List.of(NORMAL, TERRAIN, TERRAIN_NETHER, TERRAIN_END));
        return keys;
    }

    // 常规扫描仍查实际噪声，以覆盖动态注入。只对已知原版源跳过不可能命中的百万点补扫。
    static boolean shouldScanWide(BiomeSource source, Identifier target) {
        Class<?> type = source.getClass();
        if (type != FixedBiomeSource.class && type != MultiNoiseBiomeSource.class && type != TheEndBiomeSource.class) {
            return true;
        }
        var possible = source.possibleBiomes();
        if (possible.isEmpty()) return true;
        for (Holder<Biome> biome : possible) {
            var key = biome.unwrapKey();
            if (key.isEmpty() || key.get().identifier().equals(target)) return true;
        }
        return false;
    }

    /** 扫一遍该采样维度的多噪声采样器，分散保留每个群系的候选位置。 */
    private static void scan(ServerLevel level, int radius, int step,
                             Set<Identifier> scanned, Map<Identifier, Spot> spots, String label) {
        Identifier dimensionId = level.dimension().identifier();
        if (!scanned.add(dimensionId)) {
            return;
        }
        long startedAt = System.currentTimeMillis();
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        BiomeSource source = generator.getBiomeSource();
        var resolver = source.createCachingResolver(level.getChunkSource().randomState());
        int[] sampleHeights = java.util.stream.IntStream.of(16, -6, 5, 30, (level.getMinY() + level.getHeight()/2) >> 2)
                .filter(y -> y * 4 >= level.getMinY() && y * 4 <= level.getMaxY()).distinct().limit(radius == WIDE_SCAN_RADIUS ? 2 : 5).toArray();
        int found = 0;
        // 用 quart 坐标采样：正好是群系噪声的分辨率，和区块生成用的是同一套
        try {
            for (int qx = -radius; qx <= radius; qx += step) {
                for (int qz = -radius; qz <= radius; qz += step) {
                    for (int qy : sampleHeights) {
                        Holder<Biome> holder = resolver.getNoiseBiome(qx, qy, qz);
                        ResourceKey<Biome> key = holder.unwrapKey().orElse(null);
                        if (key == null) continue;
                        Spot spot = spots.get(key.identifier());
                        if (spot == null) {
                            spot = new Spot();
                            spots.put(key.identifier(), spot);
                            found++;
                        }
                        spot.accept(qx << 2, qy << 2, qz << 2);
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

    private static List<ResourceKey<Level>> wideSampleDimensions() {
        return List.of(OVERWORLD, NETHER, END, NORMAL, TERRAIN, TERRAIN_NETHER, TERRAIN_END);
    }

    /** 首点为空时只在同一群系的候选点重试；仍为空则返回 null（由调用方标记为仅元数据）。 */
    private static StructureData sliceBiomeWithFallback(ServerLevel level, Identifier id, int x, int z,
                                                         JsonObject meta) {
        StructureData data = trySlice(level, id, x, z, meta);
        if (data != null) {
            return data;
        }
        BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        var resolver = source.createCachingResolver(level.getChunkSource().randomState());
        ResourceKey<Biome> target = ResourceKey.create(Registries.BIOME, id);
        for (int[] retry : EMPTY_SLICE_RETRY_SPOTS) {
            if (retry[0] == x && retry[1] == z) {
                continue;
            }
            try {
                if (!resolver.getNoiseBiome(retry[0] >> 2, 16, retry[1] >> 2).is(target)) {
                    continue;
                }
                StructureData retryData = trySlice(level, id, retry[0], retry[1], meta);
                if (retryData != null) {
                    return retryData;
                }
            } catch (Throwable ignored) {
                // 自定义生成器个别位置可能失败，继续尝试下一个候选点
            }
        }
        return null;
    }

    private static StructureData trySlice(ServerLevel level, Identifier id, int x, int z, JsonObject meta) {
        try {
            var data = slice(level, id, new BlockPos(x, 0, z));
            if (data.nonAirCount == 0) return null;
            var dimension = level.dimension();
            boolean normal = dimension.equals(NORMAL);
            boolean mirror = dimension.identifier().getNamespace().equals("meowarchive");
            TerrainPreview.mark(meta, normal ? "normal" : mirror ? "mirror" : "world",
                    normal ? "普通主世界采样" : mirror ? "镜像维度采样" : "实际维度采样",
                    dimension.identifier(), x & ~15, z & ~15);
            return data;
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("地形切片失败 {} @ {} {},{}", id, level.dimension().identifier(), x, z, failure);
            return null;
        }
    }

    /** 在指定位置生成 2×2 区块，截取地表上下的一段读成结构数据。 */
    private static StructureData slice(ServerLevel level, Identifier id, BlockPos spot) {
        int chunkX = spot.getX() >> 4;
        int chunkZ = spot.getZ() >> 4;
        int blockX = chunkX << 4;
        int blockZ = chunkZ << 4;
        int span = SAMPLE_CHUNKS * 16;
        int top = level.getMinY();
        for (int dx=0;dx<SAMPLE_CHUNKS;dx++) for (int dz=0;dz<SAMPLE_CHUNKS;dz++) {
            var chunk = level.getChunk(chunkX+dx,chunkZ+dz);
            for (int x=0;x<16;x++) for (int z=0;z<16;z++)
                top=Math.max(top, chunk.getHeight(Heightmap.Types.WORLD_SURFACE,x,z)+1);
        }
        int minY = Math.max(level.getMinY(), top - BELOW_SURFACE);
        int maxY = Math.min(level.getMaxY(), top + ABOVE_SURFACE);
        int height = Math.max(1, maxY - minY + 1);
        StructureData data = new StructureData(id, span, height, span);
        // 地貌/群系采样读真实存档：按邻居重新结算连接属性，避免世界生成跳过的旧状态。
        StructureCapture.readRegion(level, new BlockPos(blockX, minY, blockZ), span, height, span,
                data, new ArrayList<>(), true, true);
        return StructureCapture.compact(data);
    }

    /** 只有元数据、没有地形时的占位数据（1×1×1 空体素，预览页只显示信息卡）。 */
    private static StructureData empty(Identifier id, JsonObject meta) {
        TerrainPreview.mark(meta, "empty", "仅定义", null, null, null);
        StructureData data = new StructureData(id, 1, 1, 1);
        data.terrainMissing = true;
        return data;
    }

    /** 群系色卡：天空、雾、水、水雾、草、树叶，供预览页画小色块。 */
    private static JsonObject colors(Biome biome, ServerLevel level, BlockPos pos) {
        JsonObject colors = new JsonObject();
        colors.addProperty("天空", hex(level.environmentAttributes()
                .getValue(net.minecraft.world.attribute.EnvironmentAttributes.SKY_COLOR, pos)));
        colors.addProperty("雾", hex(level.environmentAttributes()
                .getValue(net.minecraft.world.attribute.EnvironmentAttributes.FOG_COLOR, pos)));
        colors.addProperty("水", hex(biome.getWaterColor()));
        colors.addProperty("水雾", hex(level.environmentAttributes()
                .getValue(net.minecraft.world.attribute.EnvironmentAttributes.WATER_FOG_COLOR, pos)));
        colors.addProperty("草", hex(biome.getGrassColor(pos.getX(), pos.getZ())));
        colors.addProperty("树叶", hex(biome.getFoliageColor()));
        return colors;
    }

    private static String hex(org.joml.Vector3fc rgb) {
        return hex(net.minecraft.util.ARGB.colorFromVector3f(rgb));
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
