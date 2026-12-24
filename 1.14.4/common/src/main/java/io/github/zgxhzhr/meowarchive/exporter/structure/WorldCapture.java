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
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.dimension.Dimension;
import net.minecraft.world.level.dimension.DimensionType;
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
 *   <li>定义 JSON：手工写出温度、降水、尺寸、类别与颜色，维度写出类型与属性；</li>
 *   <li>地形切片：在真实维度里按该群系真实生成 2×2 区块，取地表上下的一段
 *       读成 {@link StructureData}，这样预览页和结构页共用同一套 3D 渲染。</li>
 * </ul>
 *
 * <p>1.15.2 没有数据驱动维度和镜像采样维度，群系位置直接从已加载的真实维度
 * 群系源扫描，地形切片也在真实维度里完成；本模组自己的虚空维度会被跳过。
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
    /** 维度切片的固定兜底取样点（块坐标），选点失败时用它。 */
    private static final int DIMENSION_SAMPLE_X = 0;
    private static final int DIMENSION_SAMPLE_Z = 0;
    /** 维度切片选点网格：±4096 格、步长 512 格。 */
    private static final int SPOT_RADIUS = 4096;
    private static final int SPOT_STEP = 512;

    /** 每个群系第一次被扫到时的位置；同一次运行里复用，不重复扫描。 */
    private static final Map<ResourceLocation, Spot> SPOTS = new HashMap<>();
    /** 已扫描过的维度。 */
    private static final Set<ResourceLocation> SCANNED = new HashSet<>();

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
        List<ResourceLocation> out = new ArrayList<>();
        for (DimensionType type : DimensionType.getAllTypes()) {
            ResourceLocation id = DimensionType.getName(type);
            if (id == null || id.getNamespace().equals("meowarchive")) {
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

        StructureData data;
        Spot spot = spotFor(server, id);
        if (spot == null) {
            // 真实维度里扫不到（一般只属于其它维度的群系），只导元数据
            data = empty(id);
            meta.addProperty("terrain", "未在现有维度里找到该群系");
            ExporterLog.LOG.info("群系 {}：没找到地形样本，只导出元数据", id);
        } else {
            ServerLevel level = server.getLevel(spot.dimension);
            if (level == null) {
                throw new IllegalStateException("采样维度不可用：" + id);
            }
            data = slice(level, id, new BlockPos(spot.x, 0, spot.z));
        }
        data.meta = meta;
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
        // 维度切片直接用真实维度：地形、群系分布、模组对生成器的改动都和游戏里一致
        ServerLevel level = server.getLevel(type);
        if (level == null) {
            level = server.getLevel(DimensionType.OVERWORLD);
        }
        dimensionInfo(level, definition);
        meta.add("definition", definition);
        meta.add("dimensionType", definition);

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

    /** 1.15.2 的维度属性挂在 Dimension 上，逐项写出。 */
    private static void dimensionInfo(ServerLevel level, JsonObject definition) {
        try {
            Dimension dimension = level.getDimension();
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

    /** 找群系位置：扫描所有已加载的真实维度（跳过本模组的虚空维度）。 */
    private static Spot spotFor(MinecraftServer server, ResourceLocation biome) {
        Spot known = SPOTS.get(biome);
        if (known != null) {
            return known;
        }
        for (ServerLevel level : sampleDimensions(server)) {
            scan(level);
            Spot found = SPOTS.get(biome);
            if (found != null) {
                return found;
            }
        }
        return null;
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
        DimensionType type = level.getDimension().getType();
        ResourceLocation dimensionId = DimensionType.getName(type);
        if (dimensionId == null || !SCANNED.add(dimensionId)) {
            return;
        }
        long startedAt = System.currentTimeMillis();
        ChunkGenerator<?> generator = level.getChunkSource().getGenerator();
        BiomeSource source = generator.getBiomeSource();
        Registry<Biome> biomeRegistry = Registry.BIOME;
        int found = 0;
        // 用 quart 坐标采样：正好是群系噪声的分辨率，和区块生成用的是同一套
        try {
            for (int qx = -SCAN_RADIUS; qx <= SCAN_RADIUS; qx += SCAN_STEP) {
                for (int qz = -SCAN_RADIUS; qz <= SCAN_RADIUS; qz += SCAN_STEP) {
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
