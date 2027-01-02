package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.mixin.TemplatePieceAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureFeatureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.feature.configurations.JigsawConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.StructureFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.feature.structures.SinglePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructurePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Random;

/**
 * 服务端结构抓取。
 *
 * <p>主路径是「整体结构」：从 {@code worldgen/structure} 注册表取结构定义，用世界生成逻辑
 * 展开 Jigsaw 拼图（村庄、远古城市、前哨站这类），再把展开后的每个模板按位置/旋转放进
 * 虚空维度，读回方块、方块实体和实体。
 *
 * <p>备用路径是单个 {@code structures/*.nbt} 模板（模组只放了零件、没有 worldgen 定义时用）。
 *
 * <p>与虚空拍照分开：结构用一个专门的 {@code meowarchive:meow_structure} 维度，
 * 底部铺 32 层石头当「地表」——矿洞、要塞、海底神殿这些结构要查地表高度，
 * 纯虚空里高度图全是世界底部，生成出来的东西会掉到世界外面。
 * 读完立刻清空，存档里不会留下结构。所有方法必须在服务端线程调用。
 */
public final class StructureCapture {
    private static final ResourceKey<Level> VOID_KEY = ResourceKey.create(Registry.DIMENSION_REGISTRY,
            new ResourceLocation("meowarchive", "meow_structure"));
    /** 实心岩层兜底维度：仅用于需要检查地下岩层的自定义结构展开。 */
    private static final ResourceKey<Level> SOLID_KEY = ResourceKey.create(Registry.DIMENSION_REGISTRY,
            new ResourceLocation("meowarchive", "meow_structure_solid"));
    /** 独立于玩家存档类型（超平坦/放大化等）的噪声主世界地形维度。 */
    private static final ResourceKey<Level> TERRAIN_KEY = ResourceKey.create(Registry.DIMENSION_REGISTRY,
            new ResourceLocation("meowarchive", "meow_terrain"));
    /** 远离虚空拍照的槽位区（0,129,0 周围 ±512 网格）。 */
    private static final int ORIGIN_X = 16384;
    private static final int ORIGIN_Z = 16384;
    /** 虚空维度 min_y=-64、height=384（和主世界同高，地下结构才放得下）。 */
    private static final int ORIGIN_Y = 0;
    /** 生成高度：给拼图留出上下各约两格的余量，虚空维度默认地表高度为 0 会卡死展开。 */
    private static final int GENERATE_Y = 96;

    /** 首次展开没有部件时，换这些群系逐个重试（海底神殿要深海环绕、府邸要黑森林）。 */
    /** 换群系重试的上限：模组群的标签可能很长，不必每个都试。 */
    private static final int MAX_BIOME_TRIES = 24;

    /** 放置余量：部件会在放置时按地表重新定位，留一圈给它们。 */
    private static final int PAD_XZ = 16;
    private static final int PAD_Y = 32;

    /** 工作地面的高度（和结构维度的平台同一层）。 */
    private static final int PLATFORM_Y = 60;

    /** 首次展开没有部件时，换这些原版群系兜底重试（主路径优先用结构自己声明的群系）。 */
    private static final String[] FALLBACK_BIOMES = {
            "plains", "beach", "snowy_beach", "stony_shore", "dark_forest", "deep_ocean", "ocean",
            "warm_ocean", "frozen_ocean", "desert", "savanna", "taiga", "jungle", "swamp",
            "badlands", "mushroom_fields", "snowy_plains", "grove"
    };
    static final int MAX_VOLUME = 32_000_000;
    /**
     * 结构快照的体素存储上限。超过 32M 后 {@link StructureData} 自动改用区段稀疏存储，
     * 所以城堡这类横跨上百区块但实际方块稀疏的超大结构可以整座保留，不再裁成局部窗口。
     * 只有极端到连稀疏存储都会失控的结构（> 4 亿格）才退回按部件密度聚焦。
     */
    static final long MAX_STRUCTURE_VOLUME = 400_000_000L;
    private static final int MAX_HEIGHT = 384;
    /** 结构展开搜索上限：避免自定义结构不匹配时遍历数万次组合把服务端线程卡死。 */
    static final int MAX_SEARCH_RADIUS = 8;
    static final long MAX_SEARCH_NANOS = 1_200_000_000L;

    private StructureCapture() {
    }

    /** 列出一个命名空间里的整体结构（worldgen/structure）。 */
    public static List<ResourceLocation> listStructures(MinecraftServer server, String namespace) {
        Registry<ConfiguredStructureFeature<?, ?>> registry = server.registryAccess()
                .registryOrThrow(Registry.CONFIGURED_STRUCTURE_FEATURE_REGISTRY);
        // 1.17.1 原版不读取 worldgen/structure 目录；仍扫描资源是为了发现按新格式附带定义的数据包或模组。
        return StructureResources.merge(registry.keySet(),
                server.getResourceManager().listResources("worldgen/structure", path -> path.endsWith(".json")),
                namespace);
    }

    /** 列出一个命名空间里的裸模板（structures/*.nbt）。 */
    public static List<ResourceLocation> listTemplates(MinecraftServer server, String namespace) {
        // 1.18.2 的 StructureManager 没有列出模板的入口，直接从资源管理器里按路径扫
        List<ResourceLocation> out = new ArrayList<>();
        for (ResourceLocation file : server.getResourceManager().listResources("structures",
                path -> path.endsWith(".nbt"))) {
            String path = file.getPath();
            if (!path.startsWith("structures/") || !path.endsWith(".nbt")) {
                continue;
            }
            ResourceLocation id = new ResourceLocation(file.getNamespace(),
                    path.substring("structures/".length(), path.length() - ".nbt".length()));
            if (namespace == null || namespace.isBlank() || id.getNamespace().equals(namespace)) {
                out.add(id);
            }
        }
        out.sort(Comparator.comparing(ResourceLocation::toString));
        return out;
    }

    /**
     * 整体抓取一个 worldgen 结构：先展开，再把所有部件合成到一个坐标空间里读回来。
     *
     * <p>直接生成在原点所在的区块里，部件坐标就是世界绝对坐标，读回时用结构真实包围盒。
     * 所有部件统一走原版 {@code StructurePiece.postProcess}：拼图件用自己那份模板/处理器，
     * 矿洞、要塞这类自己画方块，因此不再只认拼图结构。
     */
    private static StructureStart<?> tryGenerate(MinecraftServer server, ConfiguredStructureFeature<?, ?> structure,
                                                 ChunkGenerator generator,
                                                 StructureManager manager,
                                                 ServerLevel level, ChunkPos chunkPos,
                                                 net.minecraft.world.level.biome.BiomeSource biomeSource,
                                                 Biome biome) {
        try {
            StructureFeatureConfiguration config = generator.getSettings().getConfig(structure.feature);
            if (config == null) {
                config = new StructureFeatureConfiguration(32, 8, 0);
            }
            return structure.generate(server.registryAccess(), generator, biomeSource,
                    manager, level.getSeed(), chunkPos, biome, level.getSeaLevel(), config, level);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("结构展开尝试失败: {}", t.toString());
            return null;
        }
    }

    /** 在指定结构维度先直接展开，再尝试结构群系与原版群系兜底（不做跨区块搜索）。 */
    private static StructureStart<?> expand(MinecraftServer server, ConfiguredStructureFeature<?, ?> structure,
                                            ChunkGenerator generator,
                                            StructureManager manager,
                                            ServerLevel level, ChunkPos chunkPos) {
        var biomeSource = generator.getBiomeSource();
        Biome originBiome = biomeAt(biomeSource);
        StructureStart<?> start = originBiome == null ? null
                : tryGenerate(server, structure, generator, manager, level, chunkPos, biomeSource, originBiome);
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            start = retryGeneration(server, structure, generator, manager, level, chunkPos, biomeSource, false);
        }
        return start;
    }

    private static Biome biomeAt(net.minecraft.world.level.biome.BiomeSource biomeSource) {
        try {
            return biomeSource.getNoiseBiome(ORIGIN_X >> 2, GENERATE_Y >> 2, ORIGIN_Z >> 2);
        } catch (Throwable ignored) {
            // 取不到群系时走重试列表
            return null;
        }
    }

    /**
     * 换群系重试展开：先按地形在原点处的群系，再兜底一批常见原版群系。
     * 命中第一个能出部件的就返回。
     */
    private static StructureStart<?> retryGeneration(MinecraftServer server, ConfiguredStructureFeature<?, ?> structure,
                                                     ChunkGenerator generator,
                                                     StructureManager manager, ServerLevel level,
                                                     ChunkPos chunkPos,
                                                     net.minecraft.world.level.biome.BiomeSource biomeSource) {
        return retryGeneration(server, structure, generator, manager, level, chunkPos, biomeSource, true);
    }

    private static StructureStart<?> retryGeneration(MinecraftServer server, ConfiguredStructureFeature<?, ?> structure,
                                                     ChunkGenerator generator,
                                                     StructureManager manager, ServerLevel level,
                                                     ChunkPos chunkPos,
                                                     net.minecraft.world.level.biome.BiomeSource biomeSource,
                                                     boolean search) {
        Registry<Biome> biomeRegistry = server.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY);
        Biome originBiome = biomeAt(biomeSource);
        if (originBiome != null) {
            StructureStart<?> retry = tryGenerate(server, structure, generator, manager,
                    level, chunkPos, new net.minecraft.world.level.biome.FixedBiomeSource(originBiome), originBiome);
            if (retry != null && retry.isValid() && !retry.getPieces().isEmpty()) {
                return retry;
            }
        }
        int tries = 0;
        for (String name : FALLBACK_BIOMES) {
            if (++tries > MAX_BIOME_TRIES) {
                break;
            }
            Biome biome = biomeRegistry.get(new ResourceLocation("minecraft", name));
            if (biome == null) {
                continue;
            }
            StructureStart<?> retry = tryGenerate(server, structure, generator, manager,
                    level, chunkPos, new net.minecraft.world.level.biome.FixedBiomeSource(biome), biome);
            if (retry != null && retry.isValid() && !retry.getPieces().isEmpty()) {
                return retry;
            }
        }
        return search ? searchNearbyChunks(server, structure, generator, manager, level, chunkPos) : null;
    }

    /**
     * 通用兜底：自带特殊候选区块规则的模组结构不在原点区块展开；
     * 从原点附近逐圈搜索区块，直接调用结构自己的生成逻辑判断。
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static StructureStart<?> searchNearbyChunks(MinecraftServer server,
                                                        ConfiguredStructureFeature<?, ?> structure,
                                                        ChunkGenerator generator,
                                                        StructureManager manager, ServerLevel level,
                                                        ChunkPos around) {
        Registry<Biome> biomeRegistry = server.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY);
        List<Biome> biomes = new ArrayList<>();
        for (ResourceLocation key : biomeRegistry.keySet()) {
            Biome biome = biomeRegistry.get(key);
            if (biome == null) {
                continue;
            }
            try {
                if (biome.getGenerationSettings().isValidStart((StructureFeature) structure.feature)) {
                    biomes.add(biome);
                }
            } catch (Throwable ignored) {
                // 跳过读取失败的群系
            }
        }
        if (biomes.isEmpty()) {
            for (String name : FALLBACK_BIOMES) {
                Biome biome = biomeRegistry.get(new ResourceLocation("minecraft", name));
                if (biome != null) {
                    biomes.add(biome);
                }
            }
        }
        if (biomes.isEmpty()) {
            return null;
        }
        long deadline = System.nanoTime() + MAX_SEARCH_NANOS;
        for (int radius = 0; radius <= MAX_SEARCH_RADIUS; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    if (System.nanoTime() > deadline) {
                        return null;
                    }
                    ChunkPos candidate = new ChunkPos(around.x + dx, around.z + dz);
                    for (Biome biome : biomes) {
                        StructureStart<?> start = tryGenerateDirect(server, structure, generator, manager,
                                level, candidate, biome);
                        if (start != null && start.isValid() && !start.getPieces().isEmpty()) {
                            return start;
                        }
                        if (System.nanoTime() > deadline) {
                            return null;
                        }
                    }
                }
            }
        }
        return null;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static StructureStart<?> tryGenerateDirect(MinecraftServer server,
                                                       ConfiguredStructureFeature<?, ?> structure,
                                                       ChunkGenerator generator,
                                                       StructureManager manager, ServerLevel level,
                                                       ChunkPos chunkPos, Biome biome) {
        try {
            StructureFeatureConfiguration config = generator.getSettings().getConfig(structure.feature);
            if (config == null) {
                config = new StructureFeatureConfiguration(32, 8, 0);
            }
            net.minecraft.world.level.levelgen.WorldgenRandom random =
                    new net.minecraft.world.level.levelgen.WorldgenRandom();
            random.setLargeFeatureSeed(level.getSeed(), chunkPos.x, chunkPos.z);
            return ((StructureFeature) structure.feature).generate(server.registryAccess(), generator,
                    new net.minecraft.world.level.biome.FixedBiomeSource(biome), manager, level.getSeed(),
                    chunkPos, biome, level.getSeaLevel(), random, config, structure.config, level);
        } catch (Throwable t) {
            return null;
        }
    }

    public static StructureData captureStructure(MinecraftServer server, ResourceLocation id) {
        Registry<ConfiguredStructureFeature<?, ?>> registry = server.registryAccess()
                .registryOrThrow(Registry.CONFIGURED_STRUCTURE_FEATURE_REGISTRY);
        ConfiguredStructureFeature<?, ?> structure = registry.get(id);
        if (structure == null) {
            return StructureResources.previewUnregistered(server.getResourceManager(),
                    server.getStructureManager()::get, key -> registeredPool(server, key),
                    id, server.registryAccess().registryOrThrow(Registry.BLOCK_REGISTRY));
        }
        try {
            StructureData data = generate(server, id, structure);
            DimensionSky.attach(server, data, data.generation, null);
            return data;
        } catch (RuntimeException failure) {
            // 展开失败或没有临时维度时仍可读取同名模板或起始池。输出沿用结构 ID。
            try {
                StructureData fallback = fallbackTemplate(server, structure, id);
                if (fallback != null) {
                    ExporterLog.LOG.warn("结构 {} 生成失败，使用模板 {}：{}", id, fallback.templateSource, failure.toString());
                    return fallback;
                }
            } catch (RuntimeException fallbackFailure) {
                failure.addSuppressed(fallbackFailure);
            }
            throw failure;
        }
    }

    private static StructureData generate(MinecraftServer server, ResourceLocation id,
                                          ConfiguredStructureFeature<?, ?> structure) {
        ServerLevel level = voidLevel(server);
        StructureManager manager = server.getStructureManager();

        ChunkPos chunkPos = new ChunkPos(ORIGIN_X >> 4, ORIGIN_Z >> 4);
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        try {
            StructureGeneration nativeGeneration = StructureGeneration.find(server, structure, id, chunkPos);
            if (nativeGeneration != null) {
                return placeStructure(id, nativeGeneration.start(), level,
                        nativeGeneration.generator(), nativeGeneration);
            }
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.warn("结构 {} 原维度预览失败，尝试通用生成环境", id, failure);
        }
        StructureGeneration generation = null;
        ChunkGenerator placementGenerator = generator;
        StructureStart<?> start = null;
        // 1) 优先真实地形：借用模组自带的噪声主世界维度生成器展开，独立于玩家存档是超平坦
        // 还是其他世界类型。只取 generator 做纯计算，高度访问器仍用临时维度，
        // 不读取也不写入地形维度中的方块，因此不会被上次导出残留内容影响。
        ServerLevel terrain = server.getLevel(TERRAIN_KEY);
        if (terrain != null) {
            var found = StructureGeneration.findTerrain(server, structure, terrain, chunkPos);
            if (found != null) {
                try {
                    return placeStructure(id, found.start(), level, found.generator(), found);
                } catch (RuntimeException | LinkageError failure) {
                    ExporterLog.LOG.warn("结构 {} 地形放置失败，继续平台回退", id, failure);
                }
            }
        }
        // 2) 原结构维度薄平台
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            start = expand(server, structure, generator, manager, level, chunkPos);
            placementGenerator = generator;
            generation = null;
        }
        // 3) 实心地下兜底：顶层地表高度与普通结构维度完全一致
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            ServerLevel solid = server.getLevel(SOLID_KEY);
            if (solid != null) {
                ChunkGenerator solidGenerator = solid.getChunkSource().getGenerator();
                start = expand(server, structure, solidGenerator, manager, level, chunkPos);
                placementGenerator = solidGenerator;
                generation = null;
            }
        }
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            start = searchNearbyChunks(server, structure, generator, manager, level, chunkPos);
            placementGenerator = generator;
            generation = null;
        }
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            throw new IllegalStateException("结构没有展开出任何部件：" + id);
        }
        try {
            return placeStructure(id, start, level, placementGenerator, generation);
        } catch (RuntimeException failure) {
            try {
                StructureData snapshot = TemplateSnapshot.pieces(id, start.getPieces(), manager,
                        server.registryAccess().registryOrThrow(Registry.BLOCK_REGISTRY));
                if (snapshot != null) {
                    ExporterLog.LOG.warn("结构 {} 放置失败，已按模板布局合成 {}：{}", id, snapshot.templateSource, failure.toString());
                    return snapshot;
                }
            } catch (RuntimeException fallbackFailure) {
                failure.addSuppressed(fallbackFailure);
            }
            throw failure;
        }
    }

    private static StructureData placeStructure(ResourceLocation id, StructureStart start, ServerLevel level,
                                                net.minecraft.world.level.chunk.ChunkGenerator generator,
                                                StructureGeneration context) {
        // 兜底搜索可能在别的区块展开，放置阶段必须使用结构实际所在的区块
        ChunkPos chunkPos = start.getChunkPos();

        BoundingBox raw = start.getBoundingBox();
        // 生成时上下展开可能越界，越界部分直接裁掉
        int minY = Math.max(raw.minY(), level.getMinBuildHeight() + 1);
        int maxY = Math.min(raw.maxY(), level.getMaxBuildHeight() - 1);
        if (maxY < minY) {
            throw new IllegalStateException("结构完全在世界高度之外：" + id
                    + "（包围盒 y " + raw.minY() + "~" + raw.maxY() + "，世界 "
                    + level.getMinBuildHeight() + "~" + level.getMaxBuildHeight() + "）");
        }
        BoundingBox box = new BoundingBox(raw.minX(), minY, raw.minZ(), raw.maxX(), maxY, raw.maxZ());
        // 放置区域要留余量：沙漠神殿、女巫小屋这类部件会在 postProcess 里
        // 按地表低点重新定位自己，贴出来的方块会超出结构包围盒。
        BoundingBox placeBox = new BoundingBox(
                box.minX() - PAD_XZ,
                Math.max(box.minY() - PAD_Y, level.getMinBuildHeight()),
                box.minZ() - PAD_XZ,
                box.maxX() + PAD_XZ,
                Math.min(box.maxY() + PAD_Y, level.getMaxBuildHeight() - 1),
                box.maxZ() + PAD_XZ);
        long volume = (long) placeBox.getXSpan() * placeBox.getYSpan() * placeBox.getZSpan();
        if (volume > MAX_STRUCTURE_VOLUME) {
            // 太大就不留余量，按原包围盒放
            placeBox = box;
        }
        int sx = box.getXSpan();
        int sy = box.getYSpan();
        int sz = box.getZSpan();
        if (sx <= 0 || sy <= 0 || sz <= 0) {
            throw new IllegalStateException("结构尺寸非法：" + id);
        }
        if (sy > MAX_HEIGHT) {
            throw new IllegalStateException("结构高 " + sy + " 超过虚空维度可用高度，跳过");
        }
        if ((long) sx * sy > MAX_VOLUME / sz) {
            throw new IllegalStateException("结构过大（" + sx + "x" + sy + "x" + sz + "），跳过");
        }

        BlockPos origin = new BlockPos(placeBox.minX(), placeBox.minY(), placeBox.minZ());
        int px = placeBox.getXSpan();
        int py = placeBox.getYSpan();
        int pz = placeBox.getZSpan();
        StructureTerrain terrain = null;
        ServerLevel source = context != null && StructureTerrain.usesRegion(generator) ? context.level() : null;
        // 控制双份噪声的区块数和背景数组大小。地下洞穴和高空建筑可能属于同一起点。
        // 自定义生成器按区块计算，限制水平面积与总快照大小。
        long terrainLimit = source == null ? 5_000_000 : 12_000_000;
        if (context != null && (long) px * py * pz <= terrainLimit && (long) px * pz <= 40_000) {
            try {
                terrain = StructureTerrain.generate(level.registryAccess(), context, placeBox, level, source);
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.warn("结构 {} 的地形无法重建，保留原维度布局", id, failure);
            }
        }
        int floor = context == null ? PLATFORM_Y
                : net.minecraft.util.Mth.clamp(generator.getSeaLevel() - 3,
                level.getMinBuildHeight(), level.getMaxBuildHeight() - 4);
        List<Entity> placedEntities = new ArrayList<>();
        int placed = 0;
        int failed = 0;
        StructureData data = null;
        try (var registration = new PreviewStructureIndex()) {
            registration.install(level, start, box);
            StructureFeatureManager structureManager = level.structureFeatureManager();
            // 放置方式按可靠性依次尝试，哪种真的留下了方块就用哪种：
            // 0 = 原版 placeInChunk（轴心取首个部件包围盒中心）
            // 1 = 逐部件 postProcess，轴心取该部件自己的包围盒中心
            // 2 = 逐部件 postProcess，轴心取原点
            // 3 = 模板件按原版处理器直贴，仅适用于全部由模板件构成的结构
            // 过大的窗口无法安装整片地形。先按需查询原地形，失败或空结果再走原平台路径。
            var backgroundHeight = context != null && terrain == null
                    ? StructureTerrain.terrainHeight(generator, source) : null;
            for (int pass = backgroundHeight == null ? 0 : -1; pass < 4 && data == null; pass++) {
                int strategy = Math.max(0, pass);
                boolean lazyTerrain = pass < 0;
                if (strategy == 3 && !start.getPieces().stream().allMatch(TemplateStructurePiece.class::isInstance)) break;
                resetWorkspace(level, origin, px, pz);
                boolean withTerrain = terrain != null && strategy == 0;
                List<BlockPos> footholds = withTerrain || lazyTerrain ? List.of() : layPlatform(level, placeBox, start, floor);
                if (withTerrain) terrain.install(level);
                discard(placedEntities);
                placedEntities.clear();
                try {
                    var backdrop = lazyTerrain
                            ? new StructureBackdrop(level.registryAccess(), context, backgroundHeight, level, source)
                            : null;
                    placed = strategy == 0 && context != null
                            ? placeChunks(context, level, placeBox, source, withTerrain ? terrain : null, backdrop)
                            : placeAll(strategy, start, level, structureManager, generator, placeBox, chunkPos);
                } catch (Throwable t) {
                    failed++;
                    placed = 0;
                    ExporterLog.LOG.warn("结构放置失败 {}（方式 {}）: {}", id, strategy, t.toString());
                }
                removeFootholds(level, footholds);
                if (placed == 0) continue;
                StructureData attempt = new StructureData(id, px, py, pz);
                readRegion(level, origin, px, py, pz, attempt, placedEntities);
                attempt.tintOrigin = origin;
                StructureComparison comparison = null;
                boolean replayed = false;
                if (withTerrain) {
                    StructureData reference = comparisonSource(level, context, placeBox, attempt, floor, placedEntities);
                    if (reference != null) comparison = new StructureComparison(attempt, reference);
                    terrain.retainStructure(attempt, comparison);
                    if (comparison != null && suspicious(box, attempt.nonAirCount) && comparison.preferReplay(attempt)) {
                        attempt = reference;
                        replayed = true;
                        ExporterLog.LOG.warn("结构 {} 原地形放置近乎为空，改用同布局完整的逐件放置", id);
                    }
                }
                if (attempt.nonAirCount == 0 && strategy == 0 && !withTerrain) {
                    // 沙漠神殿、女巫小屋这类部件会按「最低地表」把自己挪到很低（甚至世界底部），
                    // 读回范围兜不住。按放置区的水平范围扫整个高度，找出真实方块范围再读一次。
                    BoundingBox actual = scanHeight(level, placeBox);
                    if (actual != null) {
                        int ax = actual.getXSpan();
                        int ay = actual.getYSpan();
                        int az = actual.getZSpan();
                        if ((long) ax * ay * az <= MAX_VOLUME) {
                            StructureData deep = new StructureData(id, ax, ay, az);
                            deep.tintOrigin = new BlockPos(actual.minX(), actual.minY(), actual.minZ());
                            readRegion(level, new BlockPos(actual.minX(), actual.minY(), actual.minZ()),
                                    ax, ay, az, deep, placedEntities);
                            if (deep.nonAirCount > 0) {
                                attempt = deep;
                            }
                        }
                    }
                }
                if (attempt.nonAirCount > 0) {
                    // 读回区域带着放置余量，裁到真正有方块的范围
                    data = compact(attempt);
                    data.generation = new com.google.gson.JsonObject();
                    if (context != null) {
                        data.tintBiomes = context.biomes();
                        data.generation.addProperty("dimension", context.dimension().toString());
                        data.generation.addProperty("fixedBiome", context.fixedBiome());
                        if (TERRAIN_KEY.location().equals(context.dimension())) {
                            data.generation.addProperty("terrainSearch", context.terrainSearch(new ChunkPos(ORIGIN_X >> 4, ORIGIN_Z >> 4)));
                        }
                    }
                    data.generation.addProperty("terrain", lazyTerrain || (withTerrain && !replayed));
                    if (lazyTerrain) data.generation.addProperty("terrainMode", "on_demand");
                    data.generation.addProperty("strategy", replayed ? 1 : strategy);
                    if (comparison != null) data.generation.add("comparison", comparison.report());
                } else {
                    ExporterLog.LOG.warn("结构 {} 用方式 {} 放置后没有任何方块，换下一种", id, strategy);
                }
            }
            if (data == null) {
                throw new IllegalStateException("结构放置后没有留下任何方块：" + id);
            }
            // 海底神殿会把周围海水一起写进来，那属于环境不是结构，去掉
            trimOpenFluid(data);
            int gap = StructureGeneration.gap(start);
            if (gap > StructureGeneration.GAP_LIMIT) data.generation.addProperty("pieceGap", gap);
            if (gap > StructureGeneration.GAP_LIMIT || suspicious(box, data.nonAirCount) || placed < start.getPieces().size()
                    || raw.minY() < minY || raw.maxY() > maxY) {
                data.generation.addProperty("possiblyIncomplete", true);
                ExporterLog.LOG.warn("结构 {} 可能不完整，范围 {}x{}x{}，实际 {} 格，部件调用 {}/{}",
                        id, sx, sy, sz, data.nonAirCount, placed, start.getPieces().size());
            }
        } finally {
            discard(placedEntities);
            resetWorkspace(level, origin, px, pz);
        }
        ExporterLog.LOG.info("结构 {} 放置调用 {}/{}，失败尝试 {}，读回 {} 格，生成环境 {}", id,
                placed, start.getPieces().size(), failed, data.nonAirCount, data.generation);
        return resolveMarker(level.getServer(), start.getPieces(), data);
    }


    private static StructureData resolveMarker(MinecraftServer server, java.util.List<? extends net.minecraft.world.level.levelgen.structure.StructurePiece> pieces, StructureData captured) {
        if (!DeferredMarker.candidate(captured.cellCount(), captured.nonAirCount, captured.entities.size(), pieces.size())
                || !(pieces.get(0) instanceof PoolElementStructurePiece)) return captured;
        PoolElementStructurePiece piece = (PoolElementStructurePiece) pieces.get(0);
        if (!(piece.getElement() instanceof SinglePoolElement)) return captured;
        SinglePoolElement single = (SinglePoolElement) piece.getElement();
        var box = piece.getBoundingBox();
        if (!DeferredMarker.unitBox(box.getXSpan(), box.getYSpan(), box.getZSpan())) return captured;
        var id = captured.id;
        try {
            var state = captured.states.get(captured.cell(0));
            if (!state.hasBlockEntity()) return captured;
            var marker = TemplateSnapshot.templateLocation(single);
            if (marker == null || !DeferredMarker.matches(id.getNamespace(), id.getPath(),
                    marker.getNamespace(), marker.getPath())) return captured;
            var loaded = server.getStructureManager().get(id);
            if (loaded.isEmpty()) {
                ExporterLog.LOG.debug("结构 {} 缺少同名主体模板，保留抓取结果", id);
                return captured;
            }
            var template = loaded.get();
            var body = directTemplate(id, template, server.registryAccess().registryOrThrow(Registry.BLOCK_REGISTRY), "deferredMarker");
            if (body.nonAirCount <= captured.nonAirCount) {
                ExporterLog.LOG.debug("结构 {} 的主体模板为空或过小，保留抓取结果", id);
                return captured;
            }
            body.templateSource.addProperty("template", id.toString());
            body.templateSource.addProperty("marker", marker.toString());
            body.templateSource.addProperty("markerBlock", net.minecraft.core.Registry.BLOCK.getKey(state.getBlock()).toString());
            body.tintOrigin = captured.tintOrigin;
            body.tintBiomes = captured.tintBiomes;
            MissingTemplateBlocks.annotate(server.getResourceManager(), id, body);
            ExporterLog.LOG.info("结构 {} 仅生成标记 {}，按同名模板预览", id, marker);
            return body;
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.warn("结构 {} 的主体模板读取失败，保留抓取结果", id, failure);
            return captured;
        }
    }

    static boolean suspicious(BoundingBox bounds, int blocks) {
        long volume = (long) bounds.getXSpan() * bounds.getYSpan() * bounds.getZSpan();
        return volume >= 4096 && blocks <= 8;
    }

    /** 只比较已展开的同一座结构。重新抽起始池可能生成另一套建筑，不能拿来补缺。 */
    private static StructureData comparisonSource(ServerLevel level, StructureGeneration context, BoundingBox box,
                                                  StructureData actual, int floor, List<Entity> entities) {
        if (actual.cellCount() > StructureComparison.MAX_CELLS) return null;
        StructureStart<?> start = context.start();
        try {
            StructureData reference = TemplateSnapshot.pieces(actual.id, start.getPieces(),
                    level.getStructureManager(), level.registryAccess().registryOrThrow(Registry.BLOCK_REGISTRY), true);
            if (reference != null) return reference;
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构 {} 模板比对不可用，尝试逐件放置", actual.id, failure);
        }
        // 纯代码部件没有 NBT 模板。隔离会在 postProcess 中改位置或置位的部件，不能重用原起点。
        try {
            ChunkPos pos = start.getChunkPos();
            StructureStart<?> copy = StructureFeature.loadStaticStart(level, start.createTag(level, pos), context.seed());
            if (!sameLayout(start, copy)) return null;
            discard(entities);
            entities.clear();
            resetWorkspace(level, actual.tintOrigin, actual.sizeX, actual.sizeZ);
            List<BlockPos> footholds = layPlatform(level, box, copy, floor);
            StructureRegion region = StructureRegion.features(level, level, context.biomes(), pos, box, null, null);
            int placed = placeAll(1, copy, region, level.structureFeatureManager(), context.generator(), box, pos);
            removeFootholds(level, footholds);
            if (placed != copy.getPieces().size() || !sameLayout(start, copy)) return null;
            StructureData replay = new StructureData(actual.id, actual.sizeX, actual.sizeY, actual.sizeZ);
            replay.tintOrigin = actual.tintOrigin;
            readRegion(level, replay.tintOrigin, replay.sizeX, replay.sizeY, replay.sizeZ, replay, entities);
            return replay.nonAirCount == 0 ? null : replay;
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构 {} 无法重放同一布局，保留原地形放置", actual.id, failure);
            return null;
        }
    }

    static boolean sameLayout(StructureStart<?> original, StructureStart<?> copy) {
        if (copy == null || !copy.isValid() || copy.getFeature() != original.getFeature()
                || !copy.getChunkPos().equals(original.getChunkPos())
                || copy.getPieces().size() != original.getPieces().size()) return false;
        for (int i = 0; i < original.getPieces().size(); i++) {
            StructurePiece a = original.getPieces().get(i);
            StructurePiece b = copy.getPieces().get(i);
            if (a.getClass() != b.getClass() || a.getOrientation() != b.getOrientation()
                    || !a.getBoundingBox().equals(b.getBoundingBox())) return false;
        }
        return true;
    }

    /** 和游戏装饰阶段一样，以每个区块的种子和裁剪区域调用结构。 */
    private static int placeChunks(StructureGeneration context, ServerLevel level, BoundingBox bounds,
                                   ServerLevel source, StructureTerrain terrain, StructureBackdrop backdrop) {
        StructureStart<?> start = context.start();
        StructureFeature<?> feature = start.getFeature();
        int index = 0;
        for (StructureFeature<?> candidate : Registry.STRUCTURE_FEATURE) {
            if (candidate == feature) break;
            if (candidate.step() == feature.step()) index++;
        }
        WorldgenRandom random = new WorldgenRandom();
        var biomes = context.biomes();
        BoundingBox box = start.getBoundingBox();
        int step = feature.step().ordinal();
        for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++) {
            for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++) {
                ChunkPos pos = new ChunkPos(x, z);
                BoundingBox clip = new BoundingBox(Math.max(bounds.minX(), pos.getMinBlockX()), bounds.minY(),
                        Math.max(bounds.minZ(), pos.getMinBlockZ()), Math.min(bounds.maxX(), pos.getMaxBlockX()),
                        bounds.maxY(), Math.min(bounds.maxZ(), pos.getMaxBlockZ()));
                long seed = random.setDecorationSeed(context.seed(), pos.getMinBlockX(), pos.getMinBlockZ());
                random.setFeatureSeed(seed, index, step);
                WorldGenLevel region = source == null && terrain == null && backdrop == null ? level
                        : StructureRegion.features(level, source == null ? level : source,
                                biomes, pos, bounds, terrain, backdrop);
                start.placeInChunk(region, level.structureFeatureManager(), context.generator(), random, clip, pos);
            }
        }
        if (backdrop != null) {
            backdrop.retainWalls(bounds, (pos, state) -> {
                if (level.getBlockState(pos).isAir()) {
                    level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            });
        }
        return (int) start.getPieces().stream().filter(p -> ((StructurePiece) p).getBoundingBox().intersects(bounds)).count();
    }

    /** 按指定方式把结构部件写进世界，返回部件数量。 */
    private static int placeAll(int strategy, StructureStart start, WorldGenLevel level,
                                StructureFeatureManager structureManager,
                                ChunkGenerator generator,
                                BoundingBox box, ChunkPos chunkPos) {
        if (strategy == 0) {
            start.placeInChunk(level, structureManager, generator, new Random(1234L), box, chunkPos);
            return start.getPieces().size();
        }
        int count = 0;
        if (strategy == 3) {
            // 模板件兜底：直接拿它自己那份模板贴，轴心取模板位置、不裁剪。
            // 原版那套「轴心 + 裁剪盒」对单模板结构经常把方块全裁掉。
            for (StructurePiece piece : (java.util.List<StructurePiece>) (java.util.List<?>) start.getPieces()) {
                if (!(piece instanceof TemplateStructurePiece part)) continue;
                if (!(part instanceof TemplatePieceAccess access)) continue;
                try {
                    StructureTemplate template = access.meowarchive$template();
                    BlockPos position = access.meowarchive$templatePosition();
                    StructurePlaceSettings settings = access.meowarchive$placeSettings();
                    if (template == null || position == null || settings == null) {
                        ExporterLog.LOG.warn("结构模板缺失：{}", piece.getClass().getSimpleName());
                        continue;
                    }
                    Vec3i templateSize = template.getSize();
                    if (templateSize.getX() <= 0 || templateSize.getY() <= 0 || templateSize.getZ() <= 0) {
                        ExporterLog.LOG.warn("结构模板是空的：{}", piece.getClass().getSimpleName());
                        continue;
                    }
                    settings = settings.copy().setBoundingBox(null);
                    template.placeInWorld(level, position, position, settings, new Random(1234L), 2);
                    count++;
                } catch (Throwable t) {
                    ExporterLog.LOG.debug("模板直贴失败: {}", t.toString());
                }
            }
            return count;
        }
        for (StructurePiece piece : (java.util.List<StructurePiece>) (java.util.List<?>) start.getPieces()) {
            Random random = new Random(1234L + piece.getGenDepth());
            BoundingBox bb = piece.getBoundingBox();
            BlockPos pivot = strategy == 1
                    ? new BlockPos(bb.getCenter().getX(), bb.minY(), bb.getCenter().getZ())
                    : BlockPos.ZERO;
            try {
                piece.postProcess(level, structureManager, generator, random, bb, chunkPos, pivot);
                count++;
            } catch (Throwable t) {
                ExporterLog.LOG.debug("部件放置失败: {}", t.toString());
            }
        }
        return count;
    }

    /**
     * 清空后铺一层工作地面。沙漠神殿、藏宝图这类结构在放置时会按高度图把自己
     * 往下挪，脚下是空气时它们会一路挪到世界底部（甚至直接不写）。
     * 用屏障当地面：它算实体方块、能撑住高度图，而读回时会被过滤掉，不会混进导出结果。
     */
    private static List<BlockPos> layPlatform(ServerLevel level, BoundingBox area, StructureStart start, int floor) {
        List<BlockPos> footholds = new ArrayList<>();
        BlockState barrier = Blocks.BARRIER.defaultBlockState();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int spanX = area.getXSpan(), spanZ = area.getZSpan();
        if ((long) spanX * spanZ > 200_000) {
            // 超大结构逐格铺满整个包围盒会写入几十万上百列无用屏障。
            // 平台只服务于部件定位与高度图查询，按部件包围盒外扩一圈铺设即可。
            java.util.BitSet columns = new java.util.BitSet(spanX * spanZ);
            for (Object raw : start.getPieces()) {
            StructurePiece piece = (StructurePiece) raw;
                BoundingBox bb = piece.getBoundingBox();
                int xa = Math.max(area.minX(), bb.minX() - 16), xb = Math.min(area.maxX(), bb.maxX() + 16);
                int za = Math.max(area.minZ(), bb.minZ() - 16), zb = Math.min(area.maxZ(), bb.maxZ() + 16);
                for (int x = xa; x <= xb; x++) {
                    int base = (x - area.minX()) * spanZ;
                    for (int z = za; z <= zb; z++) {
                        columns.set(base + z - area.minZ());
                    }
                }
            }
            for (int i = columns.nextSetBit(0); i >= 0; i = columns.nextSetBit(i + 1)) {
                int x = area.minX() + i / spanZ;
                int z = area.minZ() + i % spanZ;
                for (int y = floor; y < floor + 4; y++) {
                    level.setBlock(cursor.set(x, y, z), barrier, 2);
                }
            }
        } else {
            for (int x = area.minX(); x <= area.maxX(); x++) {
                for (int z = area.minZ(); z <= area.maxZ(); z++) {
                    for (int y = floor; y < floor + 4; y++) {
                        level.setBlock(cursor.set(x, y, z), barrier, 2);
                    }
                }
            }
        }
        // 单方块部件（埋藏的宝藏这类箱子）会先向下找砂岩/石头再放，脚下是屏障就不放了：
        // 给足迹极小的部件在自己那一格铺一层石头当落脚点
        BlockState stone = Blocks.STONE.defaultBlockState();
        for (StructurePiece piece : (java.util.List<StructurePiece>) (java.util.List<?>) start.getPieces()) {
            BoundingBox bb = piece.getBoundingBox();
            if ((long) bb.getXSpan() * bb.getZSpan() > 4) {
                continue;
            }
            for (int x = bb.minX(); x <= bb.maxX(); x++) {
                for (int z = bb.minZ(); z <= bb.maxZ(); z++) {
                    level.setBlock(cursor.set(x, floor + 3, z), stone, 2);
                    footholds.add(cursor.immutable());
                }
            }
        }
        return footholds;
    }

    /** 移除 layPlatform 铺的石头落脚点，避免它们混进结构导出结果。 */
    private static void removeFootholds(ServerLevel level, List<BlockPos> footholds) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        for (BlockPos pos : footholds) {
            if (level.getBlockState(pos) == stone) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
            }
        }
    }

    /** 按水平范围扫整个建造高度，返回非空气方块的包围盒；没有方块返回 null。 */
    private static BoundingBox scanHeight(ServerLevel level, BoundingBox area) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = area.minX(); x <= area.maxX(); x++) {
            for (int z = area.minZ(); z <= area.maxZ(); z++) {
                for (int y = level.getMinBuildHeight(); y < level.getMaxBuildHeight(); y++) {
                    BlockState state = level.getBlockState(cursor.set(x, y, z));
                    if (state.isAir() || state.is(Blocks.BARRIER)) {
                        continue;
                    }
                    if (x < minX) {
                        minX = x;
                    }
                    if (x > maxX) {
                        maxX = x;
                    }
                    if (y < minY) {
                        minY = y;
                    }
                    if (y > maxY) {
                        maxY = y;
                    }
                    if (z < minZ) {
                        minZ = z;
                    }
                    if (z > maxZ) {
                        maxZ = z;
                    }
                }
            }
        }
        return maxX == Integer.MIN_VALUE ? null : new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** 读回区域带放置余量，裁到真正有方块的范围，输出尺寸才是结构本身的尺寸。 */
    static StructureData compact(StructureData src) {
        int sx = src.sizeX;
        int sy = src.sizeY;
        int sz = src.sizeZ;
        int minX = sx;
        int minY = sy;
        int minZ = sz;
        int maxX = -1;
        int maxY = -1;
        int maxZ = -1;
        int[] occupied = src.nonAirCells();
        for (int cell : occupied) {
            int x = cell % sx;
            int rest = cell / sx;
            int z = rest % sz;
            int y = rest / sz;
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
            if (z < minZ) minZ = z;
            if (z > maxZ) maxZ = z;
        }
        if (maxX < 0) {
            return src;
        }
        int nx = maxX - minX + 1;
        int ny = maxY - minY + 1;
        int nz = maxZ - minZ + 1;
        if (nx == sx && ny == sy && nz == sz) {
            return src;
        }
        StructureData dst = new StructureData(src.id, nx, ny, nz);
        dst.tintOrigin = src.tintOrigin.offset(minX, minY, minZ);
        dst.tintBiomes = src.tintBiomes;
        dst.generation = src.generation;
        dst.states.addAll(src.states);
        dst.meta = src.meta;
        dst.colors = src.colors;
        dst.terrainMissing = src.terrainMissing;
        for (StructureData.EntitySnap entity : src.entities) {
            double ex = entity.x - minX;
            double ey = entity.y - minY;
            double ez = entity.z - minZ;
            if (ex < -0.5 || ey < -0.5 || ez < -0.5
                    || ex > nx + 0.5 || ey > ny + 1.5 || ez > nz + 0.5) {
                continue;
            }
            dst.entities.add(new StructureData.EntitySnap(entity.type, ex, ey, ez, entity.nbt));
        }
        for (int cell : occupied) {
            int x = cell % sx;
            int rest = cell / sx;
            int z = rest % sz;
            int y = rest / sz;
            dst.setCell(dst.index(x - minX, y - minY, z - minZ), src.cell(cell));
        }
        for (java.util.Map.Entry<Integer, net.minecraft.nbt.CompoundTag> entry : src.blockEntities.entrySet()) {
            int cell = entry.getKey();
            int x = cell % sx;
            int z = (cell / sx) % sz;
            int y = cell / (sx * sz);
            dst.blockEntities.put(dst.index(x - minX, y - minY, z - minZ), entry.getValue());
        }
        dst.nonAirCount = src.nonAirCount;
        return dst;
    }

    /**
     * 去掉和包围盒边界连通的液体。海底神殿这类结构会把周围海水一起写进来，
     * 那是环境不是结构；被方块围住的水（村庄水渠、古城水池）不连通边界，会保留。
     */
    private static void trimOpenFluid(StructureData data) {
        boolean anyLiquid = false;
        boolean[] liquidState = new boolean[data.states.size()];
        for (int i = 0; i < liquidState.length; i++) {
            liquidState[i] = data.states.get(i).getBlock() instanceof net.minecraft.world.level.block.LiquidBlock;
            anyLiquid |= liquidState[i];
        }
        if (!anyLiquid) return;
        int sx = data.sizeX;
        int sy = data.sizeY;
        int sz = data.sizeZ;
        // 超大结构体素表是稀疏的，开放液体集合也用位图记录，不分配与体积等大的布尔数组。
        java.util.BitSet open = new java.util.BitSet(data.cellCount());
        java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
        for (int cell : data.nonAirCells()) {
            int state = data.cell(cell);
            if (state < 0 || !liquidState[state]) continue;
            int x = cell % sx;
            int rest = cell / sx;
            int z = rest % sz;
            int y = rest / sz;
            if (x != 0 && y != 0 && z != 0 && x != sx - 1 && y != sy - 1 && z != sz - 1) continue;
            open.set(cell);
            queue.add(cell);
        }
        int removed = 0;
        while (!queue.isEmpty()) {
            int index = queue.poll();
            int x = index % sx;
            int rest = index / sx;
            int z = rest % sz;
            int y = rest / sz;
            removed += spread(data, open, liquidState, queue, x, y, z, sx, sy, sz);
        }
        if (removed == 0) {
            return;
        }
        for (int i = open.nextSetBit(0); i >= 0; i = open.nextSetBit(i + 1)) {
            data.setCell(i, -1);
        }
        data.nonAirCount = Math.max(0, data.nonAirCount - removed);
        ExporterLog.LOG.debug("结构 {}：去掉 {} 个与外界连通的液体方块", data.id, removed);
    }

    private static int spread(StructureData data, java.util.BitSet open, boolean[] liquidState,
                              java.util.ArrayDeque<Integer> queue,
                              int x, int y, int z, int sx, int sy, int sz) {
        int added = 0;
        for (int d = 0; d < 6; d++) {
            int nx = x + (d == 0 ? 1 : d == 1 ? -1 : 0);
            int ny = y + (d == 2 ? 1 : d == 3 ? -1 : 0);
            int nz = z + (d == 4 ? 1 : d == 5 ? -1 : 0);
            if (nx < 0 || ny < 0 || nz < 0 || nx >= sx || ny >= sy || nz >= sz) {
                continue;
            }
            int index = data.index(nx, ny, nz);
            if (open.get(index)) continue;
            int state = data.cell(index);
            if (state >= 0 && liquidState[state]) {
                open.set(index);
                queue.add(index);
                added++;
            }
        }
        return added;
    }

    /** 整座结构无法生成时优先同名模板，再按原结构的起始池尝试可解析的部件。 */
    private static StructureData fallbackTemplate(MinecraftServer server, ConfiguredStructureFeature<?, ?> structure,
                                                  ResourceLocation id) {
        StructureManager manager = server.getStructureManager();
        var lookup = server.registryAccess().registryOrThrow(Registry.BLOCK_REGISTRY);
        var sameName = manager.get(id);
        if (sameName.isPresent()) {
            try {
                return MissingTemplateBlocks.annotate(server.getResourceManager(), id,
                        directTemplate(id, sameName.get(), lookup, "sameName"));
            } catch (RuntimeException e) {
                ExporterLog.LOG.debug("同名模板不可用 {}", id, e);
            }
        }
        StructureTemplatePool pool = startPool(server, structure);
        if (pool == null) return null;
        int depth = structure.config instanceof JigsawConfiguration jigsaw ? jigsaw.maxDepth() : 0;
        ResourceManager resources = server.getResourceManager();
        JsonObject definition = StructureResources.definition(resources, id);
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<StructurePoolElement, Boolean>());
        for (StructurePoolElement element : pool.getShuffledTemplates(new Random(0L))) {
            if (!seen.add(element)) continue;
            try {
                List<TemplateSnapshot.Part> parts = new ArrayList<>();
                int missing = TemplateSnapshot.collect(parts, manager, element, BlockPos.ZERO, Rotation.NONE);
                if (parts.isEmpty()) continue;
                ResourceLocation template = element instanceof SinglePoolElement single
                        ? TemplateSnapshot.templateLocation(single) : null;
                StructureData data;
                if (template != null && parts.size() == 1) {
                    data = TemplateAssembly.preview(resources, manager::get, key -> registeredPool(server, key),
                            id, parts.get(0), definition, depth, lookup, "startPool");
                } else {
                    data = TemplateSnapshot.compose(id, parts, lookup, "startPool");
                }
                data.templateSource.addProperty("unresolvedPieces", missing);
                if (template != null) data.templateSource.addProperty("template", template.toString());
                return data;
            } catch (RuntimeException e) {
                ExporterLog.LOG.debug("结构 {} 起始模板读取失败", id, e);
            }
        }
        return null;
    }

    /** 1.17.1 的模板池由代码注册，优先从服务端注册表读取，未同步时回退内置注册表。 */
    private static StructureTemplatePool registeredPool(MinecraftServer server, ResourceLocation id) {
        try {
            StructureTemplatePool pool = server.registryAccess()
                    .registryOrThrow(Registry.TEMPLATE_POOL_REGISTRY).get(id);
            if (pool != null) {
                return pool;
            }
        } catch (Throwable ignored) {
            // 注册表不可用时继续尝试内置注册表
        }
        try {
            return net.minecraft.data.BuiltinRegistries.TEMPLATE_POOL.get(id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static StructureTemplatePool startPool(MinecraftServer server, ConfiguredStructureFeature<?, ?> structure) {
        if (structure.config instanceof JigsawConfiguration jigsaw) {
            return jigsaw.startPool().get();
        }
        return null;
    }

    private static StructureData directTemplate(ResourceLocation id, StructureTemplate template,
                                                Registry<Block> lookup, String mode) {
        BlockPos origin = new BlockPos(ORIGIN_X, ORIGIN_Y, ORIGIN_Z);
        var part = TemplateSnapshot.read(template, origin, new StructurePlaceSettings(), false);
        return TemplateSnapshot.compose(id, List.of(part), lookup, mode);
    }

    /** 单个模板直接放置（模组只有 .nbt 零件时的备用路径）。 */
    public static StructureData captureTemplate(MinecraftServer server, ResourceLocation id) {
        StructureManager manager = server.getStructureManager();
        Optional<StructureTemplate> optional = manager.get(id);
        if (optional.isEmpty()) {
            throw new IllegalStateException("结构模板不存在：" + id);
        }
        StructureTemplate template = optional.get();
        try {
            return MissingTemplateBlocks.annotate(server.getResourceManager(), id,
                    directTemplate(id, template,
                            server.registryAccess().registryOrThrow(Registry.BLOCK_REGISTRY), "template"));
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.warn("模板 {} 直读失败，尝试游戏放置：{}", id, failure.toString());
        }
        Vec3i size = template.getSize();
        int sx = size.getX();
        int sy = size.getY();
        int sz = size.getZ();
        if (sx <= 0 || sy <= 0 || sz <= 0) {
            throw new IllegalStateException("结构尺寸非法：" + id + " " + sx + "x" + sy + "x" + sz);
        }
        if ((long) sx * sy > MAX_VOLUME / sz) {
            throw new IllegalStateException("结构过大（" + sx + "x" + sy + "x" + sz + "），跳过");
        }
        if (sy > MAX_HEIGHT) {
            throw new IllegalStateException("结构高 " + sy + " 超过虚空维度可用高度，跳过");
        }
        ServerLevel level = voidLevel(server);
        BlockPos origin = new BlockPos(ORIGIN_X, ORIGIN_Y, ORIGIN_Z);
        StructureData data = new StructureData(id, sx, sy, sz);
        resetWorkspace(level, origin, sx, sz);
        List<Entity> placedEntities = new ArrayList<>();
        try {
            StructurePlaceSettings settings = new StructurePlaceSettings().setIgnoreEntities(false);
            template.placeInWorld(level, origin, origin, settings, new Random(1234L),
                    Block.UPDATE_CLIENTS);
            readRegion(level, origin, sx, sy, sz, data, placedEntities);
            if (data.nonAirCount == 0 && data.entities.isEmpty()) throw new IllegalStateException("模板没有内容：" + id);
        } finally {
            discard(placedEntities);
            resetWorkspace(level, origin, sx, sz);
        }
        return data;
    }

    /**
     * 直接从玩家所在维度读一块选区（多方块机器导出）。
     *
     * <p>不放置、不清空，只读；实体按与原点相对坐标记录，不参与清理。
     * 覆盖模组多方块机器：读的是存档里真实存在的方块与方块实体，
     * 不依赖 worldgen 结构注册表。必须在服务端线程调用。
     */
    public static StructureData captureRegion(ServerLevel level, ResourceLocation id,
                                              BlockPos origin, int sx, int sy, int sz) {
        return captureRegion(level, id, origin, sx, sy, sz, true);
    }

    /** @param includeEntities 是否把选区内的非玩家实体一并记入导出数据 */
    public static StructureData captureRegion(ServerLevel level, ResourceLocation id,
                                              BlockPos origin, int sx, int sy, int sz,
                                              boolean includeEntities) {
        if (sx <= 0 || sy <= 0 || sz <= 0) {
            throw new IllegalStateException("选区尺寸非法：" + sx + "x" + sy + "x" + sz);
        }
        if ((long) sx * sy > MAX_VOLUME / sz) {
            throw new IllegalStateException("选区过大（" + sx + "x" + sy + "x" + sz + "）");
        }
        StructureData data = new StructureData(id, sx, sy, sz);
        // readRegion 会把这些实体登记成“可清理”，选区是真实世界，不能清理，所以只丢弃这份列表
        List<Entity> present = new ArrayList<>();
        readRegion(level, origin, sx, sy, sz, data, present, includeEntities);
        scanBorder(level, origin, sx, sy, sz, data);
        DimensionSky.attach(data, level, level.getBiome(origin.offset(sx / 2, sy / 2, sz / 2)));
        return data;
    }

    /**
     * 扫描选区六个面外侧一层，记录贴着选区的方块。
     *
     * <p>机器顶盖、管道、接口常伸到肉眼所选的框外面，导出时就「少一块」；
     * 这里只做统计，不改变导出内容，供界面上提示用户扩一格。
     */
    private static void scanBorder(ServerLevel level, BlockPos origin, int sx, int sy, int sz,
                                   StructureData data) {
        for (int face = 0; face < 6; face++) {
            boolean found = false;
            for (int i = 0; i < Math.max(1, planeSize(face, sx, sy, sz)); i++) {
                int[] local = planeCell(face, i, sx, sy, sz);
                BlockPos pos = origin.offset(local[0], local[1], local[2]);
                BlockState state = level.getBlockState(pos);
                if (!isMeaningful(state)) {
                    continue;
                }
                found = true;
                data.borderCount++;
                if (data.borderStates.size() < 8 && !data.borderStates.contains(state)) {
                    data.borderStates.add(state);
                }
            }
            if (found) {
                data.borderFaces.add(face);
            }
        }
    }

    /** 第 {@code face} 个面（Direction 顺序）外侧那一层的格子数。 */
    private static int planeSize(int face, int sx, int sy, int sz) {
        return switch (face / 2) {
            case 0 -> sy * sz;
            case 1 -> sx * sz;
            default -> sx * sy;
        };
    }

    /** 把平面内序号换算成相对原点的坐标：第 {@code face} 个面外侧偏移一格。 */
    private static int[] planeCell(int face, int i, int sx, int sy, int sz) {
        int axis = face / 2;
        int offset = face % 2 == 0 ? -1 : switch (axis) {
            case 0 -> sx;
            case 1 -> sy;
            default -> sz;
        };
        return switch (axis) {
            case 0 -> new int[]{offset, i / sz, i % sz};
            case 1 -> new int[]{i % sx, offset, i / sx};
            default -> new int[]{i % sx, i / sx, offset};
        };
    }

    /**
     * 框外方块是否值得提示。
     *
     * <p>忽略空气、液体和技术方块，也忽略石头、泥土、沙砾这类普通地形——
     * 选框底下通常就是地面，把这些算进去每次导出都会蹦出假提示。
     * 只有像机器部件、容器、非完整方块这样可能是机器一部分的方块才统计。
     */
    private static boolean isMeaningful(BlockState state) {
        if (state.isAir() || !state.getFluidState().isEmpty()
                || state.is(Blocks.STRUCTURE_VOID) || state.is(Blocks.BARRIER)
                || state.is(Blocks.LIGHT) || state.is(Blocks.JIGSAW)
                || state.is(Blocks.STRUCTURE_BLOCK)) {
            return false;
        }
        if (state.is(BlockTags.DIRT) || state.is(BlockTags.SAND)
                || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER)
                || state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS)) {
            return false;
        }
        Block block = state.getBlock();
        return block != Blocks.GRAVEL && block != Blocks.COBBLESTONE
                && block != Blocks.MOSSY_COBBLESTONE && block != Blocks.CLAY
                && block != Blocks.TERRACOTTA && block != Blocks.SNOW
                && block != Blocks.SNOW_BLOCK && block != Blocks.POWDER_SNOW;
    }

    /** 读回放置区域：方块、方块实体、实体。 */
    static void readRegion(ServerLevel level, BlockPos origin, int sx, int sy, int sz,
                           StructureData data, List<Entity> placedEntities) {
        readRegion(level, origin, sx, sy, sz, data, placedEntities, true);
    }

    static void readRegion(ServerLevel level, BlockPos origin, int sx, int sy, int sz,
                           StructureData data, List<Entity> placedEntities,
                           boolean includeEntities) {
        readRegion(level, origin, sx, sy, sz, data, placedEntities, includeEntities, false);
    }

    /**
     * @param settle 是否按邻居重新结算连接/形状属性。地貌采样读的是存档里的原始世界：
     *               世界生成跳过邻居更新，荆棘/力场/栅栏等会停在未连接状态；结构预览在
     *               临时维度里放置时已触发更新，不需要再结算。真实世界的采样只读不写。
     */
    static void readRegion(ServerLevel level, BlockPos origin, int sx, int sy, int sz,
                           StructureData data, List<Entity> placedEntities,
                           boolean includeEntities, boolean settle) {
        net.minecraft.world.level.LevelAccessor neighborView = settle ? NeighborStates.readOnly(level) : null;
        boolean generated = level.dimension().equals(VOID_KEY);
        java.util.Map<BlockState, Integer> palette = new java.util.IdentityHashMap<>();
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    BlockPos pos = origin.offset(x, y, z);
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir() || state.is(Blocks.STRUCTURE_VOID)
                            || state.is(Blocks.BARRIER) || state.is(Blocks.LIGHT)
                            || state.is(Blocks.JIGSAW) || state.is(Blocks.STRUCTURE_BLOCK)) {
                        continue;
                    }
                    if (generated && state.getBlock() instanceof net.minecraft.world.level.block.IronBarsBlock bars) {
                        state = connectBars(level, pos, state, bars);
                    }
                    if (neighborView != null) {
                        state = NeighborStates.settle(neighborView, pos, state);
                        if (state.isAir() || state.is(Blocks.STRUCTURE_VOID) || state.is(Blocks.BARRIER)
                            || state.is(Blocks.JIGSAW) || state.is(Blocks.STRUCTURE_BLOCK)) {
                            continue;
                        }
                    }
                    int stateIndex = palette.computeIfAbsent(state, s -> {
                        data.states.add(s);
                        return data.states.size() - 1;
                    });
                    int cell = data.index(x, y, z);
                    data.cells[cell] = stateIndex;
                    data.nonAirCount++;
                    BlockEntity blockEntity = level.getBlockEntity(pos);
                    if (blockEntity != null) {
                        try {
                            data.blockEntities.put(cell,
                                    blockEntity.save(new CompoundTag()));
                        } catch (Throwable t) {
                            ExporterLog.LOG.debug("方块实体 NBT 读取失败 {}: {}", pos, t.toString());
                        }
                    }
                }
            }
        }
        if (!includeEntities) {
            return;
        }
        AABB box = new AABB(origin.getX(), origin.getY(), origin.getZ(),
                origin.getX() + sx, origin.getY() + sy, origin.getZ() + sz);
        for (Entity entity : level.getEntities((Entity) null, box,
                (Entity candidate) -> !(candidate instanceof Player)
                        && !(candidate instanceof ItemEntity))) {
            placedEntities.add(entity);
            ResourceLocation type = Registry.ENTITY_TYPE.getKey(entity.getType());
            CompoundTag tag = new CompoundTag();
            try {
                entity.saveWithoutId(tag);
            } catch (Throwable t) {
                ExporterLog.LOG.debug("实体 NBT 读取失败 {}: {}", type, t.toString());
            }
            tag.putString("id", type.toString());
            double feetY = entity.getY();
            try {
                if (entity instanceof net.minecraft.world.entity.LivingEntity living
                        && !living.isNoGravity() && !skipGroundSnap(type.getPath())) {
                    double ground = groundTopBelow(level, entity.getX(), feetY, entity.getZ());
                    if (!Double.isNaN(ground) && feetY - ground > 0.01 && feetY - ground <= 8.0) {
                        feetY = ground;
                    }
                }
            } catch (Throwable ignored) {
                // 落地高度算不出来就保留原位置
            }
            data.entities.add(new StructureData.EntitySnap(type,
                    entity.getX() - origin.getX(),
                    feetY - origin.getY(),
                    entity.getZ() - origin.getZ(),
                    tag.toString()));
        }
    }

    /** 会飞/水生生物不按地面吸附，其余有重力的活体按脚下碰撞箱顶面落地。 */
    private static boolean skipGroundSnap(String path) {
        return switch (path) {
            case "bat", "bee", "allay", "phantom", "vex", "ghast", "blaze", "wither",
                 "ender_dragon", "breeze", "parrot", "squid", "glow_squid", "dolphin",
                 "cod", "salmon", "pufferfish", "tropical_fish", "axolotl", "tadpole",
                 "guardian", "elder_guardian", "frog" -> true;
            default -> false;
        };
    }

    private static double groundTopBelow(ServerLevel level, double x, double y, double z) {
        int bx = net.minecraft.util.Mth.floor(x);
        int bz = net.minecraft.util.Mth.floor(z);
        int startY = net.minecraft.util.Mth.floor(y - 1.0E-3D);
        for (int by = startY; by >= startY - 8; by--) {
            BlockPos pos = new BlockPos(bx, by, bz);
            BlockState state = level.getBlockState(pos);
            if (state.isAir()) {
                continue;
            }
            net.minecraft.world.phys.shapes.VoxelShape shape = state.getCollisionShape(level, pos);
            if (shape.isEmpty()) {
                continue;
            }
            double top = by + shape.max(net.minecraft.core.Direction.Axis.Y);
            if (top <= y + 0.01D) {
                return top;
            }
        }
        return Double.NaN;
    }

    private static ServerLevel voidLevel(MinecraftServer server) {
        ServerLevel level = server.getLevel(VOID_KEY);
        if (level == null) {
            throw new IllegalStateException("虚空维度不可用：" + VOID_KEY.location());
        }
        return level;
    }

    private static void discard(List<Entity> entities) {
        for (Entity entity : entities) {
            try {
                entity.discard();
            } catch (Throwable ignored) {
                // 丢弃失败不影响数据
            }
        }
    }

    /** 清掉区域内残留实体：清方块时箱子里的东西会掉成掉落物，必须一起清掉。 */
    private static void discardInBox(ServerLevel level, BlockPos origin, int sx, int sy, int sz) {
        AABB box = new AABB(origin.getX(), origin.getY(), origin.getZ(),
                origin.getX() + sx, origin.getY() + sy, origin.getZ() + sz);
        for (Entity entity : level.getEntities((Entity) null, box,
                (Entity candidate) -> !(candidate instanceof Player))) {
            try {
                entity.discard();
            } catch (Throwable ignored) {
                // 丢弃失败不影响数据
            }
        }
    }

    // 临时维度的已加载区块不会执行世界生成末尾的邻居更新。只调整快照，不触发流体或方块刻。
    static BlockState connectBars(net.minecraft.world.level.BlockGetter level, BlockPos pos, BlockState state,
                                  net.minecraft.world.level.block.IronBarsBlock bars) {
        for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos next = pos.relative(direction);
            BlockState neighbor = level.getBlockState(next);
            boolean solid = neighbor.isFaceSturdy(level, next, direction.getOpposite());
            state = state.setValue(net.minecraft.world.level.block.PipeBlock.PROPERTY_BY_DIRECTION.get(direction),
                    bars.attachsTo(neighbor, solid));
        }
        return state;
    }

    static void requireWorkspace(ServerLevel level) {
        if (!level.dimension().equals(VOID_KEY)) throw new IllegalArgumentException("非结构临时维度");
    }

    /** 只清理专用维度。覆盖 scanHeight 会读取的整个高度，跳过空区段。 */
    private static void resetWorkspace(ServerLevel level, BlockPos origin, int sx, int sz) {
        requireWorkspace(level);
        int x0 = origin.getX(), z0 = origin.getZ(), x1 = x0 + sx, z1 = z0 + sz;
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int cx = x0 >> 4; cx <= (x1 - 1) >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= (z1 - 1) >> 4; cz++) {
                var sections = level.getChunk(cx, cz).getSections();
                for (int i = 0; i < sections.length; i++) {
                    var section = sections[i];
                    if (section.isEmpty()) continue;
                    int baseY = level.getSectionYFromSectionIndex(i) << 4;
                    for (int x = Math.max(x0, cx << 4); x < Math.min(x1, (cx + 1) << 4); x++) {
                        for (int z = Math.max(z0, cz << 4); z < Math.min(z1, (cz + 1) << 4); z++) {
                            for (int y = 0; y < 16; y++) {
                                if (!section.getBlockState(x & 15, y, z & 15).isAir()) {
                                    level.setBlock(cursor.set(x, baseY + y, z), air, Block.UPDATE_CLIENTS);
                                }
                            }
                        }
                    }
                }
            }
        }
        discardInBox(level, new BlockPos(x0, level.getMinBuildHeight(), z0), sx, level.getHeight(), sz);
    }
}
