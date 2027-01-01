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
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.function.Supplier;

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
 * <p>取样顺序：先读游戏内已加载的实际维度，再读普通主世界采样维度与三个专用镜像维度。
 * 只有位置和地表都不可用时才走内存生成（噪声重建 / 指定群系生成），最后才按群系定义合成
 * 参考地形。每次切片都通过 {@code meta.terrainSource} 标注来源。缓存只保存本次服务端的群系坐标。
 *
 * <p>1.16.5 的旧存档不会自动记录后加的数据包维度，采样前通过 {@link AuxiliaryLevels} 现场补建。
 */
public final class WorldCapture {
    /** 地形切片取 2×2 区块，32×32 格。 */
    private static final int SAMPLE_CHUNKS = 2;
    /** 切片在地表上下各留多少格。 */
    private static final int ABOVE_SURFACE = 8;
    private static final int BELOW_SURFACE = 48;
    /** 1.16.5 世界高度固定 0..255。 */
    private static final int MAX_Y = 255;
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
    private static final ResourceKey<Level> OVERWORLD = Level.OVERWORLD;
    private static final ResourceKey<Level> NETHER = Level.NETHER;
    private static final ResourceKey<Level> END = Level.END;

    // 每个服务器在自己的服务端线程上扫描。值仅保存资源键和坐标，不持有世界引用。
    private static final Map<MinecraftServer, Samples> SAMPLES = new WeakHashMap<MinecraftServer, Samples>();

    private static final class Samples {
        final Map<ResourceLocation, Map<ResourceLocation, Spot>> byDimension =
                new HashMap<ResourceLocation, Map<ResourceLocation, Spot>>();
        final Set<ResourceLocation> scanned = new HashSet<ResourceLocation>();
        final Set<ResourceLocation> wideScanned = new HashSet<ResourceLocation>();
    }

    private static synchronized Samples samplesFor(MinecraftServer server) {
        Samples samples = SAMPLES.get(server);
        if (samples == null) {
            samples = new Samples();
            SAMPLES.put(server, samples);
        }
        return samples;
    }

    private static final class Spot {
        final int x;
        final int z;
        Spot(int x, int z) {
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
        List<ResourceLocation> out = new ArrayList<ResourceLocation>();
        for (ResourceLocation id : registry.keySet()) {
            if (namespace == null || namespace.trim().isEmpty() || id.getNamespace().equals(namespace)) {
                out.add(id);
            }
        }
        Collections.sort(out, new Comparator<ResourceLocation>() {
            @Override
            public int compare(ResourceLocation a, ResourceLocation b) {
                return a.toString().compareTo(b.toString());
            }
        });
        return out;
    }

    /**
     * 列出命名空间里的维度；本模组自己的采样维度不算玩家可见内容，跳过。
     *
     * <p>1.16.5 的维度主要存在 WorldGenSettings 里，旧存档还缺少之后新增的数据包维度；
     * 这里合并存档维度表、数据包里的 dimension/*.json 与运行时已加载的维度键。
     */
    public static List<ResourceLocation> listDimensions(MinecraftServer server, String namespace) {
        Set<ResourceLocation> defined = new HashSet<ResourceLocation>();
        try {
            defined.addAll(AuxiliaryLevels.dataPackDimensionIds(server));
        } catch (Throwable t) {
            ExporterLog.LOG.warn("枚举数据包维度失败: {}", t.toString());
        }
        try {
            defined.addAll(server.getWorldData().worldGenSettings().dimensions().keySet());
        } catch (Throwable t) {
            ExporterLog.LOG.warn("枚举存档维度失败: {}", t.toString());
        }
        return dimensionIds(defined, server.levelKeys(), namespace);
    }

    static List<ResourceLocation> dimensionIds(Set<ResourceLocation> defined, Set<ResourceKey<Level>> loaded,
                                               String namespace) {
        Set<ResourceLocation> ids = new TreeSet<ResourceLocation>(new Comparator<ResourceLocation>() {
            @Override
            public int compare(ResourceLocation a, ResourceLocation b) {
                return a.toString().compareTo(b.toString());
            }
        });
        ids.addAll(defined);
        for (ResourceKey<Level> key : loaded) {
            ids.add(key.location());
        }
        List<ResourceLocation> out = new ArrayList<ResourceLocation>();
        for (ResourceLocation id : ids) {
            if (id.getNamespace().equals("meowarchive")) {
                continue;
            }
            if (namespace != null && !namespace.trim().isEmpty() && !namespace.equals(id.getNamespace())) {
                continue;
            }
            out.add(id);
        }
        return Collections.unmodifiableList(out);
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

        StructureData data = biomeTerrain(server, id, biome, meta);
        data.meta = meta;
        DimensionSky.attach(server, data, meta.getAsJsonObject("terrainSource"), biome);
        if (data.skyProfile == null) DimensionSky.attachOverworld(server, data, biome);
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
        ServerLevel level = AuxiliaryLevels.ensure(server, key);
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
            if (stem.generator() instanceof NoiseBasedChunkGenerator) {
                Supplier<NoiseGeneratorSettings> settings = settingsOf((NoiseBasedChunkGenerator) stem.generator());
                if (settings != null) {
                    TerrainPreview.Profile profile = new TerrainPreview.Profile(id, settings);
                    data = TerrainPreview.generate(server.registryAccess(),
                            server.getWorldData().worldGenSettings().seed(), id, profile,
                            stem.generator().getBiomeSource(), null, meta, server.overworld());
                }
            }
            if (data == null) {
                data = empty(id, meta);
            }
        }
        DimensionSky.attach(data, id, stem.typeSupplier().get());
        data.meta = meta;
        return data;
    }

    private static final String[] SETTINGS_FIELDS = {"settings", "f_236080_h_"};
    private static final Field[] SETTINGS_ACCESSORS = settingsAccessors();

    private static Field[] settingsAccessors() {
        Field[] fields = new Field[SETTINGS_FIELDS.length];
        for (int i = 0; i < SETTINGS_FIELDS.length; i++) {
            try {
                Field field = NoiseBasedChunkGenerator.class.getDeclaredField(SETTINGS_FIELDS[i]);
                field.setAccessible(true);
                fields[i] = field;
            } catch (Throwable ignored) {
                fields[i] = null;
            }
        }
        return fields;
    }

    /**
     * 读取噪声生成器内部持有的噪声设置。
     *
     * <p>1.16.5 在 Fabric 使用官方映射（字段名 {@code settings}），Forge 生产环境使用 SRG 名
     * （{@code f_236080_h_}）；两端都没有可靠的公开访问器，这里按两个字段名依次尝试。
     */
    @SuppressWarnings("unchecked")
    private static Supplier<NoiseGeneratorSettings> settingsOf(NoiseBasedChunkGenerator noise) {
        for (int i = 0; i < SETTINGS_ACCESSORS.length; i++) {
            Field field = SETTINGS_ACCESSORS[i];
            if (field == null) {
                continue;
            }
            try {
                Object value = field.get(noise);
                if (value instanceof Supplier) {
                    return (Supplier<NoiseGeneratorSettings>) value;
                }
            } catch (Throwable ignored) {
                // 尝试下一个字段名
            }
        }
        return null;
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
            BlockPos spot = scanSpot(generator, seaLevel, 1024);
            if (spot == null) {
                spot = scanSpot(generator, seaLevel, 0);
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
    private static BlockPos scanSpot(ChunkGenerator generator, int seaLevel, int minDistance) {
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

    private static StructureData biomeTerrain(MinecraftServer server, ResourceLocation id,
                                              Biome target, JsonObject meta) {
        Samples samples = samplesFor(server);
        TerrainPreview.Profile profile = null;
        boolean located = false;
        List<ResourceKey<Level>> dimensions = sampleDimensions(server);
        for (int pass = 0; pass < 2; pass++) {
            boolean wide = pass == 1;
            for (ResourceKey<Level> key : dimensions) {
                try {
                    ServerLevel level = AuxiliaryLevels.ensure(server, key);
                    if (level == null) {
                        continue;
                    }
                    ChunkGenerator generator = level.getChunkSource().getGenerator();
                    BiomeSource source = generator.getBiomeSource();
                    Map<ResourceLocation, Spot> spots = samples.byDimension.get(key.location());
                    if (spots == null) {
                        spots = new HashMap<ResourceLocation, Spot>();
                        samples.byDimension.put(key.location(), spots);
                    }
                    if (wide) {
                        if (spots.containsKey(id) || !shouldScanWide(source, target)) {
                            continue;
                        }
                        // 只有明确包含目标的模组群系源才执行广域补扫。
                        if (!wideSampleDimensions().contains(key) && !source.possibleBiomes().contains(target)) {
                            continue;
                        }
                        scan(level, WIDE_SCAN_RADIUS, WIDE_SCAN_STEP, samples.wideScanned, spots, "地形补扫");
                    } else {
                        scan(level, SCAN_RADIUS, SCAN_STEP, samples.scanned, spots, "地形采样");
                    }
                    Spot spot = spots.get(id);
                    Supplier<NoiseGeneratorSettings> settings = generator instanceof NoiseBasedChunkGenerator
                            ? settingsOf((NoiseBasedChunkGenerator) generator) : null;
                    if (settings != null
                            && (spot != null || (profile == null && source.possibleBiomes().contains(target)))) {
                        profile = new TerrainPreview.Profile(key.location(), settings);
                    }
                    if (spot == null) {
                        continue;
                    }
                    located = true;
                    StructureData data = sliceBiomeWithFallback(level, id, target, spot.x, spot.z, meta);
                    if (data != null) {
                        return data;
                    }
                } catch (RuntimeException failure) {
                    ExporterLog.LOG.warn("群系 {} 在 {} 采样失败，继续尝试", id, key.location(), failure);
                }
            }
        }
        meta.addProperty("terrain", located ? "已定位群系，未取得真实地表" : "未在采样维度里找到该群系");
        try {
            if (profile == null) {
                profile = TerrainPreview.preset(server.registryAccess(), id, target);
            }
            StructureData data = TerrainPreview.fixed(server.registryAccess(),
                    server.getWorldData().worldGenSettings().seed(), id, profile, target, meta, server.overworld());
            if (data != null) {
                return data;
            }
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("群系 {} 无法生成参考地形", id, failure);
        }
        return empty(id, meta);
    }

    private static List<ResourceKey<Level>> sampleDimensions(MinecraftServer server) {
        Set<ResourceLocation> defined = new HashSet<ResourceLocation>();
        try {
            defined.addAll(server.getWorldData().worldGenSettings().dimensions().keySet());
        } catch (Throwable ignored) {
            // 存档维度表不可用时退回已加载维度
        }
        try {
            defined.addAll(AuxiliaryLevels.dataPackDimensionIds(server));
        } catch (Throwable ignored) {
            // 数据包维度枚举失败时只使用已加载维度
        }
        List<ResourceKey<Level>> keys = new ArrayList<ResourceKey<Level>>();
        for (ResourceLocation id : dimensionIds(defined, server.levelKeys(), null)) {
            keys.add(ResourceKey.create(Registry.DIMENSION_REGISTRY, id));
        }
        keys.add(NORMAL);
        keys.add(TERRAIN);
        keys.add(TERRAIN_NETHER);
        keys.add(TERRAIN_END);
        return keys;
    }

    // 常规扫描仍查实际噪声，以覆盖动态注入。只对已知原版源跳过不可能命中的百万点补扫。
    static boolean shouldScanWide(BiomeSource source, Biome target) {
        Class<?> type = source.getClass();
        if (type != FixedBiomeSource.class && type != MultiNoiseBiomeSource.class && type != TheEndBiomeSource.class) {
            return true;
        }
        List<Biome> possible = source.possibleBiomes();
        if (possible.isEmpty()) {
            return true;
        }
        for (Biome biome : possible) {
            if (biome == target) {
                return true;
            }
        }
        return false;
    }

    /** 扫一遍该采样维度的多噪声采样器，记录每个群系第一次出现的位置。 */
    private static void scan(ServerLevel level, int radius, int step,
                             Set<ResourceLocation> scanned, Map<ResourceLocation, Spot> spots, String label) {
        ResourceLocation dimensionId = level.dimension().location();
        if (!scanned.add(dimensionId)) {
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
            for (int qx = -radius; qx <= radius; qx += step) {
                for (int qz = -radius; qz <= radius; qz += step) {
                    Biome biome = source.getNoiseBiome(qx, 16, qz);
                    ResourceLocation key = biomeRegistry.getKey(biome);
                    if (key == null) {
                        continue;
                    }
                    if (!spots.containsKey(key)) {
                        spots.put(key, new Spot(qx << 2, qz << 2));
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

    private static List<ResourceKey<Level>> wideSampleDimensions() {
        List<ResourceKey<Level>> keys = new ArrayList<ResourceKey<Level>>();
        keys.add(OVERWORLD);
        keys.add(NETHER);
        keys.add(END);
        keys.add(NORMAL);
        keys.add(TERRAIN);
        keys.add(TERRAIN_NETHER);
        keys.add(TERRAIN_END);
        return keys;
    }

    /** 首点为空时只在同一群系的候选点重试；仍为空则返回 null（由调用方标记为仅元数据）。 */
    private static StructureData sliceBiomeWithFallback(ServerLevel level, ResourceLocation id,
                                                        Biome target, int x, int z, JsonObject meta) {
        StructureData data = trySlice(level, id, x, z, meta);
        if (data != null) {
            return data;
        }
        BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        for (int[] retry : EMPTY_SLICE_RETRY_SPOTS) {
            if (retry[0] == x && retry[1] == z) {
                continue;
            }
            try {
                if (source.getNoiseBiome(retry[0] >> 2, 16, retry[1] >> 2) != target) {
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

    private static StructureData trySlice(ServerLevel level, ResourceLocation id, int x, int z, JsonObject meta) {
        try {
            StructureData data = slice(level, id, new BlockPos(x, 0, z));
            if (data.nonAirCount == 0) {
                return null;
            }
            ResourceKey<Level> dimension = level.dimension();
            boolean normal = dimension.equals(NORMAL);
            boolean mirror = dimension.location().getNamespace().equals("meowarchive");
            TerrainPreview.mark(meta, normal ? "normal" : mirror ? "mirror" : "world",
                    normal ? "普通主世界采样" : mirror ? "镜像维度采样" : "实际维度采样",
                    dimension.location(), Integer.valueOf(x & ~15), Integer.valueOf(z & ~15));
            return data;
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("地形切片失败 {} @ {} {},{}", id, level.dimension().location(), x, z, failure);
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
        int maxY = Math.min(MAX_Y, top + ABOVE_SURFACE);
        int height = Math.max(1, maxY - minY + 1);
        StructureData data = new StructureData(id, span, height, span);
        // 地貌/群系采样读真实存档：按邻居重新结算连接属性，避免世界生成跳过的旧状态。
        StructureCapture.readRegion(level, new BlockPos(blockX, minY, blockZ), span, height, span,
                data, new ArrayList<net.minecraft.world.entity.Entity>(), true, true);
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
