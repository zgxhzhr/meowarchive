package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.OverworldBiomeSource;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.dimension.Dimension;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 群系与维度的导出：注册表元数据 + 一块真实地形切片。
 *
 * <p>群系/维度本身没有「形状」，能导出的只有两样东西：
 * <ul>
 *   <li>定义 JSON：手工写出温度、降水、尺寸、类别与颜色，维度写出类型与属性；</li>
 *   <li>地形切片：在真实维度里按该群系真实生成 2×2 区块，取地表上下的一段
 *       读成 {@link StructureData}，这样预览页和结构页共用同一套 3D 渲染。</li>
 * </ul>
 *
 * <p>1.14.4 没有数据驱动维度和数据包镜像维度：主世界采样维度由 Forge 侧的
 * {@code meowarchive:meow_terrain} 提供（记 {@code mirror}），Fabric 侧直接扫描已加载的真实维度。
 * 真实维度切不到地表时，按目标群系在内存里固定生成（{@code fixed}），再退回参考地形（{@code reference}）；
 * 维度未加载时按维度生成器在内存重建（{@code noise}）。本模组自己的虚空维度会被跳过。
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

    /** 每个群系第一次被扫到时的位置；同一次运行里复用，不重复扫描。 */
    private static java.lang.ref.WeakReference<MinecraftServer> scannedServer = new java.lang.ref.WeakReference<>(null);
    private static final Map<ResourceLocation, Spot> SPOTS = new HashMap<>();
    /** 已扫描过的维度。 */
    private static final Set<ResourceLocation> SCANNED = new HashSet<>();
    private static final Set<ResourceLocation> WIDE_SCANNED = new HashSet<>();

    private static final class Spot {
        final DimensionType dimension;
        final int x;
        final int z;

        Spot(DimensionType dimension, int x, int z) {
            this.dimension = dimension;
            this.x = x;
            this.z = z;
        }
    }

    private WorldCapture() {
    }

    /** 列出命名空间里的群系。 */
    public static List<ResourceLocation> listBiomes(MinecraftServer server, String namespace) {
        List<ResourceLocation> out = new ArrayList<>();
        for (ResourceLocation id : Registry.BIOME.keySet()) {
            if (namespace == null || namespace.trim().isEmpty() || id.getNamespace().equals(namespace)) {
                out.add(id);
            }
        }
        out.sort(Comparator.comparing(ResourceLocation::toString));
        return out;
    }

    /** 列出命名空间里的维度；本模组自己的维度不算玩家可见内容，跳过。 */
    public static List<ResourceLocation> listDimensions(MinecraftServer server, String namespace) {
        Set<ResourceLocation> defined = new HashSet<>();
        for (DimensionType type : DimensionType.getAllTypes()) {
            ResourceLocation id = DimensionType.getName(type);
            if (id != null) {
                defined.add(id);
            }
        }
        Set<ResourceLocation> loaded = new HashSet<>();
        for (ServerLevel level : server.getAllLevels()) {
            ResourceLocation id = DimensionType.getName(level.getDimension().getType());
            if (id != null) {
                loaded.add(id);
            }
        }
        return dimensionIds(defined, loaded, namespace);
    }

    /**
     * 合并已注册的维度类型与服务端已加载的维度，按 ID 去重、排除本模组内部采样维度。
     * 1.14.4 的维度不是数据包定义的，{@code defined} 来自 {@code DimensionType} 注册表。
     */
    static List<ResourceLocation> dimensionIds(Collection<ResourceLocation> defined,
                                               Collection<ResourceLocation> loaded, String namespace) {
        Set<ResourceLocation> ids = new TreeSet<>(Comparator.comparing(ResourceLocation::toString));
        if (defined != null) {
            ids.addAll(defined);
        }
        if (loaded != null) {
            ids.addAll(loaded);
        }
        ids.removeIf(id -> id.getNamespace().equals("meowarchive")
                || (namespace != null && !namespace.trim().isEmpty() && !namespace.equals(id.getNamespace())));
        return new ArrayList<>(ids);
    }

    public static StructureData captureBiome(MinecraftServer server, ResourceLocation id) {
        Biome biome = Registry.BIOME.get(id);
        if (biome == null) {
            throw new IllegalStateException("群系不存在：" + id);
        }
        JsonObject meta = new JsonObject();
        JsonObject definition = new JsonObject();
        definition.addProperty("temperature", biome.getTemperature());
        definition.addProperty("downfall", biome.getDownfall());
        definition.addProperty("depth", biome.getDepth());
        definition.addProperty("scale", biome.getScale());
        definition.addProperty("category", String.valueOf(biome.getBiomeCategory()));
        definition.addProperty("precipitation", String.valueOf(biome.getPrecipitation()));
        definition.addProperty("temperatureCategory", String.valueOf(biome.getTemperatureCategory()));
        definition.addProperty("parent", biome.getParent());
        meta.add("definition", definition);
        JsonObject colors = colors(biome);

        StructureData data = biomeTerrain(server, id, biome, meta);
        data.meta = meta;
        DimensionSky.attachOverworld(server, data, biome);
        data.colors = colors;
        return data;
    }

    public static StructureData captureDimension(MinecraftServer server, ResourceLocation id) {
        DimensionType type = Registry.DIMENSION_TYPE.get(id);
        if (type == null) {
            throw new IllegalStateException("维度不存在：" + id);
        }
        JsonObject meta = new JsonObject();
        JsonObject definition = new JsonObject();
        definition.addProperty("type", id.toString());
        definition.addProperty("id", type.getId());
        definition.addProperty("fileSuffix", type.getFileSuffix());
        definition.addProperty("hasSkyLight", type.hasSkyLight());
        ServerLevel overworld = server.getLevel(DimensionType.OVERWORLD);
        ServerLevel level = server.getLevel(type);
        // 优先用真实维度；未加载时按维度类型重建几何与生成器，不拿主世界的地形冒充。
        Dimension dimension = null;
        try {
            dimension = level != null ? level.getDimension()
                    : (overworld != null ? type.create(overworld) : null);
        } catch (Throwable failure) {
            ExporterLog.LOG.warn("维度 {} 属性读取失败：{}", id, failure.toString());
        }
        dimensionInfo(dimension, definition);
        meta.add("definition", definition);
        meta.add("dimensionType", definition);

        long seed = level != null ? level.getSeed() : (overworld != null ? overworld.getSeed() : 0L);
        StructureData data = null;
        ChunkGenerator<?> generator = null;
        if (level != null) {
            generator = level.getChunkSource().getGenerator();
            BlockPos spot = dimensionSpot(level);
            data = trySlice(level, id, spot.getX(), spot.getZ(), meta);
            if (data == null && (spot.getX() != 0 || spot.getZ() != 0)) {
                data = trySlice(level, id, 0, 0, meta);
            }
        } else {
            meta.addProperty("terrain", "该维度未加载");
            try {
                if (overworld != null && dimension != null) {
                    generator = dimension.createRandomLevelGenerator();
                }
            } catch (Throwable failure) {
                ExporterLog.LOG.warn("维度 {} 重建生成器失败：{}", id, failure.toString());
            }
        }
        if (data == null && generator != null) {
            data = TerrainPreview.generate(level != null ? level : overworld, seed, id, generator,
                    null, meta, "noise", "维度噪声重建", id);
        }
        if (data == null && generator != null) {
            try {
                Biome single = singleBiome(generator.getBiomeSource());
                if (single != null) {
                    data = TerrainPreview.reference(id, single, seed, meta);
                }
            } catch (RuntimeException failure) {
                ExporterLog.LOG.warn("维度 {} 参考地形失败：{}", id, failure.toString());
            }
        }
        if (data == null) {
            data = empty(id, meta);
            if (!meta.has("terrain")) {
                meta.addProperty("terrain", "未取得该维度的地形样本");
            }
        }
        DimensionSky.attach(data, id, type, dimension, null);
        data.meta = meta;
        return data;
    }

    /** 1.14.4 的维度属性挂在 Dimension 上，逐项写出。 */
    private static void dimensionInfo(Dimension dimension, JsonObject definition) {
        try {
            if (dimension == null) {
                return;
            }
            definition.addProperty("ultraWarm", dimension.isUltraWarm());
            definition.addProperty("hasCeiling", dimension.isHasCeiling());
            definition.addProperty("hasSkyLight", dimension.isHasSkyLight());
            definition.addProperty("natural", dimension.isNaturalDimension());
            definition.addProperty("mayRespawn", dimension.mayRespawn());
            definition.addProperty("cloudHeight", dimension.getCloudHeight());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("维度属性读取失败: {}", t.toString());
        }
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
            ChunkGenerator<?> generator = level.getChunkSource().getGenerator();
            int seaLevel = generator.getSeaLevel();
            BlockPos spot = scanSpot(generator, seaLevel, 1024);
            if (spot == null) {
                spot = scanSpot(generator, seaLevel, 0);
            }
            if (spot != null) {
                return spot;
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("维度取样点选择失败 {}: {}", level.getDimension().getType(), t.toString());
        }
        return new BlockPos(DIMENSION_SAMPLE_X, 0, DIMENSION_SAMPLE_Z);
    }

    /** 在 512 格网格上找最近的一个「地表高于海平面」的候选点。 */
    private static BlockPos scanSpot(ChunkGenerator<?> generator, int seaLevel, int minDistance) {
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

    /** 每次切换服务端时清空群系采样缓存；同一次导出里复用已扫到的位置。 */
    private static void resetSamples(MinecraftServer server) {
        if (scannedServer.get() != server) {
            SPOTS.clear();
            SCANNED.clear();
            WIDE_SCANNED.clear();
            scannedServer = new java.lang.ref.WeakReference<>(server);
        }
    }

    /**
     * 群系地形切片的分级兜底：
     * <ol>
     *   <li>实际维度 / 平台采样维度（{@code world} / {@code mirror}）按 2×2 区块切真实地表；</li>
     *   <li>真实地表拿不到（超平坦、虚空或自定义生成器）时，按目标群系在内存固定生成（{@code fixed}）；</li>
     *   <li>仍失败时按群系定义合成参考地形（{@code reference}）；</li>
     *   <li>全部失败才只导出定义（{@code empty}）。</li>
     * </ol>
     * 每级的失败原因写入 {@code meta.terrain}，来源写入 {@code meta.terrainSource}。
     */
    private static StructureData biomeTerrain(MinecraftServer server, ResourceLocation id,
                                              Biome target, JsonObject meta) {
        resetSamples(server);
        boolean located = false;
        for (boolean wide : new boolean[]{false, true}) {
            List<ServerLevel> levels = wide ? wideSampleDimensions(server) : sampleDimensions(server);
            for (ServerLevel level : levels) {
                // 常规范围已经定位到该群系时不做高成本补扫，直接尝试切片与后续兜底。
                if (wide && SPOTS.containsKey(id)) {
                    break;
                }
                if (wide && !shouldScanWide(level.getChunkSource().getGenerator().getBiomeSource(), id)) {
                    continue;
                }
                try {
                    if (wide) {
                        scanWide(level);
                    } else {
                        scan(level);
                    }
                } catch (RuntimeException failure) {
                    ExporterLog.LOG.warn("群系 {} 在 {} 扫描失败：{}", id,
                            DimensionType.getName(level.getDimension().getType()), failure.toString());
                    continue;
                }
                Spot spot = SPOTS.get(id);
                if (spot == null || !spot.dimension.equals(level.getDimension().getType())) {
                    continue;
                }
                located = true;
                StructureData data = sliceBiomeWithFallback(level, id, spot.x, spot.z, meta);
                if (data != null) {
                    return data;
                }
            }
        }
        meta.addProperty("terrain", located ? "已定位群系，未取得真实地表" : "未在采样维度里找到该群系");
        ServerLevel context = server.getLevel(DimensionType.OVERWORLD);
        StructureData data = TerrainPreview.fixed(context, context != null ? context.getSeed() : 0L,
                id, target, meta);
        if (data != null) {
            return data;
        }
        return empty(id, meta);
    }

    /**
     * 已知原版群系源只做必要的广域补扫：目标群系不可能出现在该源里就跳过，
     * 避免对超平坦/单一群系世界做百万级无效采样；模组自定义群系源保持原样扫描。
     *
     * <p>1.14.4 的群系源没有公开的可能群系集合：{@code FixedBiomeSource} 按唯一群系判断，
     * {@code OverworldBiomeSource} 只含主世界群系，{@code TheEndBiomeSource} 只含末地群系。
     */
    static boolean shouldScanWide(BiomeSource source, ResourceLocation target) {
        if (source == null) {
            return true;
        }
        Class<?> type = source.getClass();
        Biome biome = Registry.BIOME.get(target);
        if (type == FixedBiomeSource.class) {
            if (biome == null) {
                return false;
            }
            try {
                return source.getNoiseBiome(0, 0) == biome;
            } catch (Throwable failure) {
                return true;
            }
        }
        if (type == OverworldBiomeSource.class) {
            if (biome == null) {
                return false;
            }
            Biome.BiomeCategory category = biome.getBiomeCategory();
            return category != Biome.BiomeCategory.NETHER && category != Biome.BiomeCategory.THEEND;
        }
        if (type == TheEndBiomeSource.class) {
            if (biome == null) {
                return false;
            }
            if (biome.getBiomeCategory() == Biome.BiomeCategory.THEEND) {
                return true;
            }
            ResourceLocation key = Registry.BIOME.getKey(biome);
            if (key == null || !"minecraft".equals(key.getNamespace())) {
                return false;
            }
            String path = key.getPath();
            return "the_end".equals(path) || "end_barrens".equals(path) || "end_highlands".equals(path)
                    || "end_midlands".equals(path) || "small_end_islands".equals(path);
        }
        // 模组自定义群系源（或原版群系源的子类）保持广域补扫，避免漏掉运行时注入的群系。
        return true;
    }

    /**
     * 只有一个可能群系的维度（如单群系维度）才用它合成参考地形；多云系维度返回 null。
     * 1.14.4 没有公开的可能群系集合：原版主世界/末地群系源视为多云系，其余源按 32×32 采样
     * 是否只出现一种群系判断。
     */
    private static Biome singleBiome(BiomeSource source) {
        if (source == null) {
            return null;
        }
        if (source instanceof FixedBiomeSource) {
            try {
                return source.getNoiseBiome(0, 0);
            } catch (Throwable failure) {
                return null;
            }
        }
        Class<?> type = source.getClass();
        if (type == OverworldBiomeSource.class || type == TheEndBiomeSource.class) {
            return null;
        }
        try {
            Biome[] block = source.getBiomeBlock(0, 0, 32, 32, true);
            if (block == null || block.length == 0) {
                return null;
            }
            Biome first = block[0];
            if (first == null) {
                return null;
            }
            for (Biome biome : block) {
                if (biome != first) {
                    return null;
                }
            }
            return first;
        } catch (Throwable failure) {
            return null;
        }
    }

    /**
     * 需要扫描的维度：主世界地形优先用平台提供的默认生成维度，
     * 再补上真实的下界与末地；服务器当前只加载了主世界时也能扫全三个维度的群系。
     *
     * <p>不能直接扫真实主世界：存档可能是超平坦或单一群系世界，群系源里只有一种群系，
     * 其余群系全部找不到地形样本。
     */
    private static List<ServerLevel> sampleDimensions(MinecraftServer server) {
        List<ServerLevel> levels = new ArrayList<>();
        Set<ResourceLocation> seen = new HashSet<>();
        ServerLevel terrain = Services.PLATFORM.terrainLevel(server);
        if (terrain != null) {
            addLevel(levels, seen, terrain);
        }
        DimensionType[] types = {
                DimensionType.OVERWORLD, DimensionType.NETHER, DimensionType.THE_END
        };
        for (DimensionType type : types) {
            if (terrain != null && type == DimensionType.OVERWORLD) {
                continue;
            }
            ServerLevel level;
            try {
                level = server.getLevel(type);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("地形采样维度不可用 {}: {}",
                        DimensionType.getName(type), t.toString());
                continue;
            }
            if (level != null) {
                addLevel(levels, seen, level);
            }
        }
        if (terrain != null) {
            // 真实主世界排在镜像之后：用于发现按维度注入群系的模组（如 Lithostitched）；
            // 常规镜像能扫到的群系仍优先用镜像，只有镜像没有的群系才会落到真实主世界。
            ServerLevel realOverworld = server.getLevel(DimensionType.OVERWORLD);
            if (realOverworld != null && !levels.contains(realOverworld)) {
                levels.add(realOverworld);
            }
        }
        return levels;
    }

    private static void addLevel(List<ServerLevel> levels, Set<ResourceLocation> seen, ServerLevel level) {
        if (Services.PLATFORM.isVoidLevel(level)) {
            return;
        }
        DimensionType type = level.getDimension().getType();
        ResourceLocation id = DimensionType.getName(type);
        if (id == null || !seen.add(id)) {
            return;
        }
        levels.add(level);
    }

    /** 扫一遍该维度的多噪声采样器，记录每个群系第一次出现的位置。 */
    private static void scan(ServerLevel level) {
        scan(level, SCAN_RADIUS, SCAN_STEP, SCANNED, "地形采样");
    }

    /** 大范围粗步长补扫，只用来找常规扫描漏掉的稀有群系。 */
    private static void scanWide(ServerLevel level) {
        scan(level, WIDE_SCAN_RADIUS, WIDE_SCAN_STEP, WIDE_SCANNED, "地形补扫");
    }

    private static void scan(ServerLevel level, int radius, int step,
                             Set<ResourceLocation> scanned, String label) {
        DimensionType type = level.getDimension().getType();
        ResourceLocation dimensionId = DimensionType.getName(type);
        if (dimensionId == null || !scanned.add(dimensionId)) {
            return;
        }
        long startedAt = System.currentTimeMillis();
        ChunkGenerator<?> generator = level.getChunkSource().getGenerator();
        BiomeSource source = generator.getBiomeSource();
        Registry<Biome> biomeRegistry = Registry.BIOME;
        int found = 0;
        // 用 quart 坐标采样：正好是群系噪声的分辨率，和区块生成用的是同一套
        try {
            for (int qx = -radius; qx <= radius; qx += step) {
                for (int qz = -radius; qz <= radius; qz += step) {
                    // 1.14.4 的群系源只有二维噪声采样
                    Biome biome = source.getNoiseBiome(qx, qz);
                    ResourceLocation key = biomeRegistry.getKey(biome);
                    if (key == null) {
                        continue;
                    }
                    if (SPOTS.putIfAbsent(key, new Spot(type, qx << 2, qz << 2)) == null) {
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

    /** 大范围补扫沿用原版维度的采样列表。 */
    private static List<ServerLevel> wideSampleDimensions(MinecraftServer server) {
        return sampleDimensions(server);
    }

    /** 首点为空时在原点附近重试；仍为空则返回 null（由调用方标记原因并进入下一级兜底）。 */
    private static StructureData sliceBiomeWithFallback(ServerLevel level, ResourceLocation id,
                                                        int x, int z, JsonObject meta) {
        StructureData data = trySlice(level, id, x, z, meta);
        if (data != null) {
            return data;
        }
        BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        Biome target = Registry.BIOME.get(id);
        for (int[] retry : EMPTY_SLICE_RETRY_SPOTS) {
            if (retry[0] == x && retry[1] == z) {
                continue;
            }
            try {
                if (target == null || source.getNoiseBiome(retry[0] >> 2, retry[1] >> 2) != target) {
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

    /**
     * 在一个位置切 2×2 区块并标注来源：平台采样维度（{@code meowarchive:*}）记 {@code mirror}，
     * 实际游戏维度记 {@code world}。切片为空或异常时返回 null，不写入来源标记。
     */
    private static StructureData trySlice(ServerLevel level, ResourceLocation id, int x, int z, JsonObject meta) {
        try {
            StructureData data = slice(level, id, new BlockPos(x, 0, z));
            if (data.nonAirCount == 0) {
                return null;
            }
            DimensionType type = level.getDimension().getType();
            ResourceLocation dimension = DimensionType.getName(type);
            boolean mirror = dimension != null && "meowarchive".equals(dimension.getNamespace());
            TerrainPreview.mark(meta, mirror ? "mirror" : "world",
                    mirror ? "镜像维度采样" : "实际维度采样", dimension, x & ~15, z & ~15);
            return data;
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("地形切片失败 {} @ {} {},{}：{}", id,
                    level.getDimension().getType(), x, z, failure.toString());
            return null;
        }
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
        // 地貌/群系采样读真实存档：按邻居重新结算连接属性，避免世界生成跳过的旧状态。
        StructureCapture.readRegion(level, new BlockPos(blockX, minY, blockZ), span, height, span,
                data, new ArrayList<>(), true, false, true);
        return StructureVolume.compact(data);
    }

    /** 只有元数据、没有地形时的占位数据（1×1×1 空体素，预览页只显示信息卡）。 */
    private static StructureData empty(ResourceLocation id, JsonObject meta) {
        TerrainPreview.mark(meta, "empty", "仅定义", null, null, null);
        StructureData data = new StructureData(id, 1, 1, 1);
        data.terrainMissing = true;
        return data;
    }

    /** 群系色卡：天空、雾、水、水雾、草、树叶，供预览页画小色块。 */
    private static JsonObject colors(Biome biome) {
        JsonObject colors = new JsonObject();
        // 1.14.4 的天空/草/树叶色接口按温度与坐标取值，这里用默认温标和原点采样
        colors.addProperty("天空", hex(biome.getSkyColor(biome.getTemperature())));
        // 1.14.4 群系没有独立的雾色，用原版默认雾色占位
        colors.addProperty("雾", hex(0xC0D8FF));
        colors.addProperty("水", hex(biome.getWaterColor()));
        colors.addProperty("水雾", hex(biome.getWaterFogColor()));
        colors.addProperty("草", hex(biome.getGrassColor(net.minecraft.core.BlockPos.ZERO)));
        colors.addProperty("树叶", hex(biome.getFoliageColor(net.minecraft.core.BlockPos.ZERO)));
        return colors;
    }

    private static String hex(int rgb) {
        return String.format("#%06X", rgb & 0xFFFFFF);
    }
}
