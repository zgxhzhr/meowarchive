package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.mixin.TemplatePieceAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.core.Registry;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureFeatureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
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
    /** 1.16.5 世界高度固定 0..255。 */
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

    /** 模板件的受保护字段：兜底直贴模板时要用（原版没提供读取入口）。 */
    private static final java.lang.reflect.Field F_TEMPLATE = templateField("template");
    private static final java.lang.reflect.Field F_POSITION = templateField("templatePosition");
    private static final java.lang.reflect.Field F_SETTINGS = templateField("placeSettings");
    private static final java.lang.reflect.Field F_NAME = templateField("templateName");

    private static java.lang.reflect.Field templateField(String name) {
        try {
            java.lang.reflect.Field field = TemplateStructurePiece.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (Throwable t) {
            return null;
        }
    }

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
        // 1.16.5 原版不读取 worldgen/structure 目录；仍扫描资源是为了发现按新格式附带定义的数据包或模组。
        ResourceManager resources = AuxiliaryLevels.resourceManager(server);
        return StructureResources.merge(registry.keySet(),
                resources == null ? java.util.Collections.<ResourceLocation>emptyList()
                        : resources.listResources("worldgen/structure", path -> path.endsWith(".json")),
                namespace);
    }

    /** 列出一个命名空间里的裸模板（structures/*.nbt）。 */
    public static List<ResourceLocation> listTemplates(MinecraftServer server, String namespace) {
        // 1.18.2 的 StructureManager 没有列出模板的入口，直接从资源管理器里按路径扫
        List<ResourceLocation> out = new ArrayList<>();
        for (ResourceLocation file : Minecraft.getInstance().getResourceManager().listResources("structures",
                path -> path.endsWith(".nbt"))) {
            String path = file.getPath();
            if (!path.startsWith("structures/") || !path.endsWith(".nbt")) {
                continue;
            }
            ResourceLocation id = new ResourceLocation(file.getNamespace(),
                    path.substring("structures/".length(), path.length() - ".nbt".length()));
            if (namespace == null || namespace.trim().isEmpty() || id.getNamespace().equals(namespace)) {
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
            // 1.16.5 的 ConfiguredStructureFeature.generate 要求传入的区块就是结构按间距算出的
            // 候选区块，否则直接返回 INVALID_START；同时群系源固定成目标群系，避免周围群系校验失败。
            biomeSource = new net.minecraft.world.level.biome.FixedBiomeSource(biome);
            return structure.generate(server.registryAccess(), generator, biomeSource,
                    manager, level.getSeed(), chunkPos, biome, level.getSeaLevel(), config);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("结构展开尝试失败: {}", t.toString());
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
        Registry<Biome> biomeRegistry = server.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY);
        Biome originBiome = null;
        try {
            originBiome = biomeSource.getNoiseBiome(ORIGIN_X >> 2, GENERATE_Y >> 2, ORIGIN_Z >> 2);
        } catch (Throwable ignored) {
            // 取不到就只走兜底列表
        }
        long deadline = System.nanoTime() + MAX_SEARCH_NANOS;
        if (originBiome != null) {
            StructureStart<?> retry = tryGenerate(server, structure, generator, manager,
                    level, chunkPos, new net.minecraft.world.level.biome.FixedBiomeSource(originBiome), originBiome);
            if (retry != null && retry.isValid() && !retry.getPieces().isEmpty()) {
                return retry;
            }
        }
        int tries = 0;
        for (ResourceLocation key : biomeRegistry.keySet()) {
            if (System.nanoTime() > deadline) {
                break;
            }
            Biome biome = biomeRegistry.get(key);
            if (biome == null) {
                continue;
            }
            boolean valid;
            try {
                valid = biome.getGenerationSettings().isValidStart(structure.feature);
            } catch (Throwable t) {
                valid = false;
            }
            if (!valid) {
                continue;
            }
            if (++tries > MAX_BIOME_TRIES) {
                break;
            }
            StructureStart<?> retry = tryGenerate(server, structure, generator, manager,
                    level, chunkPos, new net.minecraft.world.level.biome.FixedBiomeSource(biome), biome);
            if (retry != null && retry.isValid() && !retry.getPieces().isEmpty()) {
                return retry;
            }
        }
        // 自带特殊网格/生成条件的模组结构，常规间距候选区块走不到它的合法区块；
        // 直接绕过 ConfiguredStructureFeature 的间距预检，从原点附近逐圈扩大搜索区块，
        // 再交给结构自己的 isFeatureChunk 与 generate 判定。
        return searchNearbyChunks(server, structure, generator, manager, level, chunkPos, deadline);
    }

    private static StructureStart<?> searchNearbyChunks(MinecraftServer server,
                                                        ConfiguredStructureFeature<?, ?> structure,
                                                        ChunkGenerator generator,
                                                        StructureManager manager, ServerLevel level,
                                                        ChunkPos around, long deadline) {
        Registry<Biome> biomeRegistry = server.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY);
        List<Biome> validBiomes = new ArrayList<>();
        for (ResourceLocation key : biomeRegistry.keySet()) {
            Biome biome = biomeRegistry.get(key);
            if (biome == null) {
                continue;
            }
            try {
                if (biome.getGenerationSettings().isValidStart(structure.feature)) {
                    validBiomes.add(biome);
                }
            } catch (Throwable ignored) {
                // 跳过读取失败的群系
            }
        }
        if (validBiomes.isEmpty()) {
            return null;
        }
        for (int radius = 0; radius <= MAX_SEARCH_RADIUS; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    ChunkPos candidate = new ChunkPos(around.x + dx, around.z + dz);
                    for (Biome biome : validBiomes) {
                        if (System.nanoTime() > deadline) {
                            return null;
                        }
                        StructureStart<?> start = tryGenerateDirect(server, structure, generator, manager,
                                level, candidate, biome);
                        if (start != null && start.isValid() && !start.getPieces().isEmpty()) {
                            return start;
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
            WorldgenRandom random = new WorldgenRandom();
            random.setLargeFeatureSeed(level.getSeed(), chunkPos.x, chunkPos.z);
            return ((StructureFeature) structure.feature).generate(server.registryAccess(), generator,
                    new net.minecraft.world.level.biome.FixedBiomeSource(biome), manager,
                    level.getSeed(), chunkPos, biome, level.getSeaLevel(), random, config, structure.config);
        } catch (Throwable t) {
            return null;
        }
    }

    public static StructureData captureStructure(MinecraftServer server, ResourceLocation id) {
        Registry<ConfiguredStructureFeature<?, ?>> registry = server.registryAccess()
                .registryOrThrow(Registry.CONFIGURED_STRUCTURE_FEATURE_REGISTRY);
        ConfiguredStructureFeature<?, ?> structure = registry.get(id);
        if (structure == null) {
            return StructureResources.previewUnregistered(AuxiliaryLevels.resourceManager(server),
                    server.getStructureManager()::get, key -> registeredPool(server, key), id);
        }
        ServerLevel level = voidLevel(server);
        StructureManager manager = server.getStructureManager();
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        ChunkPos chunkPos = new ChunkPos(ORIGIN_X >> 4, ORIGIN_Z >> 4);
        // 0) 优先借用服务端已加载的、实际匹配维度的生成参数（真实群系与噪声设置）。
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
        // 1) 优先真实地形：借用模组自带的噪声主世界维度生成器展开，独立于玩家存档类型。
        // 只取 generator 做纯计算，放置仍写入临时结构维度。
        ServerLevel terrain = auxLevel(server, TERRAIN_KEY);
        if (terrain != null) {
            StructureGeneration found = StructureGeneration.findTerrain(server, structure, terrain, chunkPos);
            if (found != null) {
                try {
                    return placeStructure(id, found.start(), level, found.generator(), found);
                } catch (RuntimeException | LinkageError failure) {
                    ExporterLog.LOG.warn("结构 {} 地形放置失败，继续平台回退", id, failure);
                }
            }
        }
        // 2) 原结构维度薄平台
        if (!valid(start)) {
            start = expandStructure(server, structure, generator, manager, level);
            placementGenerator = generator;
            generation = null;
        }
        // 3) 实心地下兜底
        if (!valid(start)) {
            ServerLevel solid = auxLevel(server, SOLID_KEY);
            if (solid != null) {
                ChunkGenerator solidGenerator = solid.getChunkSource().getGenerator();
                start = expandStructure(server, structure, solidGenerator, manager, level);
                placementGenerator = solidGenerator;
                generation = null;
            }
        }
        if (!valid(start)) {
            try {
                StructureData fallback = fallbackTemplate(server, structure, id);
                if (fallback != null) {
                    ExporterLog.LOG.warn("结构 {} 生成失败，使用模板 {}：{}", id, fallback.templateSource);
                    return fallback;
                }
            } catch (RuntimeException fallbackFailure) {
                ExporterLog.LOG.debug("结构 {} 模板兜底失败: {}", id, fallbackFailure.toString());
            }
            throw new IllegalStateException("结构没有展开出任何部件：" + id);
        }
        try {
            return placeStructure(id, start, level, placementGenerator, generation);
        } catch (RuntimeException failure) {
            try {
                StructureData snapshot = TemplateSnapshot.pieces(id, start.getPieces(), manager);
                if (snapshot != null) {
                    ExporterLog.LOG.warn("结构 {} 放置失败，已按模板布局合成 {}：{}", id,
                            snapshot.templateSource, failure.toString());
                    return snapshot;
                }
            } catch (RuntimeException fallbackFailure) {
                failure.addSuppressed(fallbackFailure);
            }
            throw failure;
        }
    }

    private static boolean valid(StructureStart<?> start) {
        return start != null && start.isValid() && !start.getPieces().isEmpty();
    }

    /** 用指定生成器尝试展开结构：先按实际群系，再换群系/邻近区块搜索。 */
    private static StructureStart<?> expandStructure(MinecraftServer server,
                                                     ConfiguredStructureFeature<?, ?> structure,
                                                     ChunkGenerator generator, StructureManager manager,
                                                     ServerLevel level) {
        try {
            net.minecraft.world.level.biome.BiomeSource biomeSource = generator.getBiomeSource();
            StructureFeatureConfiguration placementConfig = generator.getSettings().getConfig(structure.feature);
            if (placementConfig == null) {
                placementConfig = new StructureFeatureConfiguration(32, 8, 0);
            }
            // 1.16.5 只会在地表间距算出来的候选区块里展开结构，先把原点所在区域的候选区块算出来
            ChunkPos chunkPos = structure.feature.getPotentialFeatureChunk(placementConfig,
                    level.getSeed(), new WorldgenRandom(), ORIGIN_X >> 4, ORIGIN_Z >> 4);
            Biome originBiome = null;
            try {
                originBiome = biomeSource.getNoiseBiome(ORIGIN_X >> 2, GENERATE_Y >> 2, ORIGIN_Z >> 2);
            } catch (Throwable ignored) {
                // 取不到群系时走重试列表
            }
            StructureStart<?> start = originBiome == null ? null : tryGenerate(server, structure, generator,
                    manager, level, chunkPos, biomeSource, originBiome);
            if (!valid(start)) {
                // 有些结构自己会查群系（海底神殿要深海环绕、林地府邸要黑森林），
                // 专用维度的单一群系过不了这关，就换群系再生成一次
                start = retryGeneration(server, structure, generator, manager, level, chunkPos, biomeSource);
            }
            return start;
        } catch (Throwable t) {
            ExporterLog.LOG.debug("结构展开失败: {}", t.toString());
            return null;
        }
    }

    private static StructureData placeStructure(ResourceLocation id, StructureStart<?> start,
                                                ServerLevel level, ChunkGenerator generator,
                                                StructureGeneration context) {
        // 备用搜索可能在原点附近的别的区块展开成功，放置阶段必须用结构实际所在的区块
        ChunkPos chunkPos = new ChunkPos(start.getChunkX(), start.getChunkZ());

        BoundingBox raw = start.getBoundingBox();
        // 虚空维度只有 0..255，生成时上下展开可能越界，越界部分直接裁掉
        int minY = Math.max(raw.y0, 0 + 1);
        int maxY = Math.min(raw.y1, 256 - 1);
        if (maxY < minY) {
            throw new IllegalStateException("结构完全在世界高度之外：" + id
                    + "（包围盒 y " + raw.y0 + "~" + raw.y1 + "，世界 "
                    + 0 + "~" + 256 + "）");
        }
        BoundingBox box = new BoundingBox(raw.x0, minY, raw.z0, raw.x1, maxY, raw.z1);
        // 放置区域要留余量：沙漠神殿、女巫小屋这类部件会在 postProcess 里
        // 按地表低点重新定位自己，贴出来的方块会超出结构包围盒。
        BoundingBox placeBox = new BoundingBox(
                box.x0 - PAD_XZ,
                Math.max(box.y0 - PAD_Y, 0),
                box.z0 - PAD_XZ,
                box.x1 + PAD_XZ,
                Math.min(box.y1 + PAD_Y, 256 - 1),
                box.z1 + PAD_XZ);
        if ((long) placeBox.getXSpan() * placeBox.getYSpan() > MAX_VOLUME / placeBox.getZSpan()) {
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

        BlockPos origin = new BlockPos(placeBox.x0, placeBox.y0, placeBox.z0);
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
        // 1.16.5 世界高度固定 0..255，没有高度访问器。
        int floor = context == null ? PLATFORM_Y
                : net.minecraft.util.Mth.clamp(generator.getSeaLevel() - 3, 0, 256 - 4);
        List<Entity> placedEntities = new ArrayList<>();
        int placed = 0;
        int failed = 0;
        StructureData data = null;
        try (PreviewStructureIndex registration = new PreviewStructureIndex()) {
            registration.install(level, start, box);
            StructureFeatureManager structureManager = level.structureFeatureManager();
            // 放置方式按可靠性依次尝试，哪种真的留下了方块就用哪种：
            // 0 = 原版 placeInChunk（轴心取首个部件包围盒中心）
            // 1 = 逐部件 postProcess，轴心取该部件自己的包围盒中心
            // 2 = 逐部件 postProcess，轴心取原点
            // 3 = 模板件兜底：直接贴它自己的模板
            // 过大的窗口无法安装整片地形。先按需查询原地形，失败或空结果再走原平台路径。
            boolean canBackdrop = context != null && terrain == null
                    && StructureTerrain.hasTerrainHeight(generator, context);
            for (int pass = canBackdrop ? -1 : 0; pass < 4 && data == null; pass++) {
                int strategy = Math.max(0, pass);
                boolean lazyTerrain = pass < 0;
                resetWorkspace(level, origin, px, pz);
                boolean withTerrain = terrain != null && strategy == 0;
                List<BlockPos> footholds = withTerrain || lazyTerrain
                        ? java.util.Collections.<BlockPos>emptyList()
                        : layPlatform(level, placeBox, start, floor);
                if (withTerrain) terrain.install(level);
                discard(placedEntities);
                placedEntities.clear();
                try {
                    StructureBackdrop backdrop = lazyTerrain
                            ? new StructureBackdrop(level.registryAccess(), context, level, source)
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
                StructureData attempt = new StructureData(id, px, py, pz);
                readRegion(level, origin, px, py, pz, attempt, placedEntities);
                attempt.tintOrigin = origin;
                StructureComparison comparison = null;
                boolean replayed = false;
                if (withTerrain) {
                    StructureData reference = comparisonSource(level, context, placeBox, attempt, floor, placedEntities);
                    if (reference != null) {
                        comparison = new StructureComparison(attempt, reference);
                    }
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
                        if ((long) ax * ay <= MAX_VOLUME / az) {
                            StructureData deep = new StructureData(id, ax, ay, az);
                            deep.tintOrigin = new BlockPos(actual.x0, actual.y0, actual.z0);
                            readRegion(level, new BlockPos(actual.x0, actual.y0, actual.z0),
                                    ax, ay, az, deep, placedEntities);
                            if (deep.nonAirCount > 0) {
                                attempt = deep;
                            }
                        }
                    }
                }
                if (attempt.nonAirCount > 0) {
                    // 读回区域带着放置余量，裁到真正有方块的范围
                    data = StructureVolume.compact(attempt);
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
                    if (comparison != null) {
                        data.generation.add("comparison", comparison.report());
                    }
                } else {
                    ExporterLog.LOG.warn("结构 {} 用方式 {} 放置后没有任何方块，换下一种", id, strategy);
                }
            }
            if (data == null) {
                throw new IllegalStateException("结构放置后没有留下任何方块：" + id);
            }
            // 海底神殿会把周围海水一起写进来，那属于环境不是结构，去掉
            StructureVolume.trimOpenFluid(data);
            int gap = StructureGeneration.gap(start);
            if (gap > StructureGeneration.GAP_LIMIT) data.generation.addProperty("pieceGap", gap);
            if (gap > StructureGeneration.GAP_LIMIT || suspicious(box, data.nonAirCount) || placed < start.getPieces().size()
                    || raw.y0 < minY || raw.y1 > maxY) {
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
        StructureData result = resolveMarker(level.getServer(), start.getPieces(), data);
        DimensionSky.attach(level.getServer(), result, result.generation, null);
        return result;
    }


    private static StructureData resolveMarker(MinecraftServer server, java.util.List<? extends net.minecraft.world.level.levelgen.structure.StructurePiece> pieces, StructureData captured) {
        if (!DeferredMarker.candidate(captured.cellCount(), captured.nonAirCount, captured.entities.size(), pieces.size())
                || !(pieces.get(0) instanceof PoolElementStructurePiece)) return captured;
        PoolElementStructurePiece piece = (PoolElementStructurePiece) pieces.get(0);
        if (!(piece.getElement() instanceof SinglePoolElement)) return captured;
        SinglePoolElement single = (SinglePoolElement) piece.getElement();
        net.minecraft.world.level.levelgen.structure.BoundingBox box = piece.getBoundingBox();
        if (!DeferredMarker.unitBox(box.getXSpan(), box.getYSpan(), box.getZSpan())) return captured;
        ResourceLocation id = captured.id;
        try {
            net.minecraft.world.level.block.state.BlockState state = captured.states.get(captured.cells[0]);
            if (!(state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock)) return captured;
            ResourceLocation marker = TemplateSnapshot.templateLocation(single);
            if (marker == null || !DeferredMarker.matches(id.getNamespace(), id.getPath(),
                    marker.getNamespace(), marker.getPath())) return captured;
            StructureTemplate template = server.getStructureManager().get(id);
            if (template == null) {
                ExporterLog.LOG.debug("结构 {} 缺少同名主体模板，保留抓取结果", id);
                return captured;
            }
            StructureData body = directTemplate(id, template, "deferredMarker");
            if (body.nonAirCount <= captured.nonAirCount) {
                ExporterLog.LOG.debug("结构 {} 的主体模板为空或过小，保留抓取结果", id);
                return captured;
            }
            body.templateSource.addProperty("template", id.toString());
            body.templateSource.addProperty("marker", marker.toString());
            body.templateSource.addProperty("markerBlock", net.minecraft.core.Registry.BLOCK.getKey(state.getBlock()).toString());
            body.tintOrigin = captured.tintOrigin;
            body.tintBiomes = captured.tintBiomes;
            MissingTemplateBlocks.annotate(AuxiliaryLevels.resourceManager(server), id, body);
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
        if (actual.cellCount() > StructureComparison.MAX_CELLS) {
            return null;
        }
        StructureStart<?> start = context.start();
        try {
            StructureData reference = TemplateSnapshot.pieces(actual.id, start.getPieces(),
                    level.getStructureManager(), true);
            if (reference != null) {
                return reference;
            }
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构 {} 模板比对不可用，尝试逐件放置", actual.id, failure);
        }
        // 纯代码部件没有 NBT 模板。隔离会在 postProcess 中改位置或置位的部件，不能重用原起点。
        try {
            StructureStart<?> copy = StructureFeature.loadStaticStart(level.getStructureManager(),
                    start.createTag(start.getChunkX(), start.getChunkZ()), context.seed());
            if (!sameLayout(start, copy)) {
                return null;
            }
            discard(entities);
            entities.clear();
            resetWorkspace(level, actual.tintOrigin, actual.sizeX, actual.sizeZ);
            List<BlockPos> footholds = layPlatform(level, box, copy, floor);
            ChunkPos pos = new ChunkPos(start.getChunkX(), start.getChunkZ());
            StructureRegion region = StructureRegion.features(level, level, context.biomes(), pos, box, null, null);
            int placed = placeAll(1, copy, region, level.structureFeatureManager(), context.generator(), box, pos);
            removeFootholds(level, footholds);
            if (placed != copy.getPieces().size() || !sameLayout(start, copy)) {
                return null;
            }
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
                || copy.getChunkX() != original.getChunkX() || copy.getChunkZ() != original.getChunkZ()
                || copy.getPieces().size() != original.getPieces().size()) {
            return false;
        }
        for (int i = 0; i < original.getPieces().size(); i++) {
            StructurePiece a = original.getPieces().get(i);
            StructurePiece b = copy.getPieces().get(i);
            if (a.getClass() != b.getClass() || a.getOrientation() != b.getOrientation()
                    || !sameBox(a.getBoundingBox(), b.getBoundingBox())) {
                return false;
            }
        }
        return true;
    }

    // 1.16.5 的 BoundingBox 未覆写 equals，只能逐字段比较。
    private static boolean sameBox(BoundingBox a, BoundingBox b) {
        return a.x0 == b.x0 && a.y0 == b.y0 && a.z0 == b.z0
                && a.x1 == b.x1 && a.y1 == b.y1 && a.z1 == b.z1;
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
        BiomeManager biomes = context.biomes();
        BoundingBox box = start.getBoundingBox();
        int step = feature.step().ordinal();
        for (int x = box.x0 >> 4; x <= box.x1 >> 4; x++) {
            for (int z = box.z0 >> 4; z <= box.z1 >> 4; z++) {
                ChunkPos pos = new ChunkPos(x, z);
                BoundingBox clip = new BoundingBox(Math.max(bounds.x0, pos.getMinBlockX()), bounds.y0,
                        Math.max(bounds.z0, pos.getMinBlockZ()), Math.min(bounds.x1, pos.getMaxBlockX()),
                        bounds.y1, Math.min(bounds.z1, pos.getMaxBlockZ()));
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
                    level.setBlock(pos, state, 2);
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
                if (!(piece instanceof TemplateStructurePiece)) {
                    continue;
                }
                if (!(piece instanceof TemplatePieceAccess) && F_TEMPLATE == null) {
                    continue;
                }
                try {
                    StructureTemplate template;
                    BlockPos position;
                    StructurePlaceSettings settings;
                    if (piece instanceof TemplatePieceAccess) {
                        TemplatePieceAccess access = (TemplatePieceAccess) piece;
                        template = access.meowarchive$template();
                        position = access.meowarchive$templatePosition();
                        settings = access.meowarchive$placeSettings();
                    } else {
                        template = (StructureTemplate) F_TEMPLATE.get(piece);
                        position = (BlockPos) F_POSITION.get(piece);
                        settings = (StructurePlaceSettings) F_SETTINGS.get(piece);
                    }
                    String name = F_NAME == null ? "?" : String.valueOf(F_NAME.get(piece));
                    if (template == null || position == null || settings == null) {
                        ExporterLog.LOG.warn("结构模板缺失：{}（{}）", name, piece.getClass().getSimpleName());
                        continue;
                    }
                    Vec3i templateSize = template.getSize();
                    if (templateSize.getX() <= 0 || templateSize.getY() <= 0 || templateSize.getZ() <= 0) {
                        ExporterLog.LOG.warn("结构模板是空的：{}（{}）", name,
                                piece.getClass().getSimpleName());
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
                    ? new BlockPos(bb.getCenter().getX(), bb.y0, bb.getCenter().getZ())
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
        for (int x = area.x0; x <= area.x1; x++) {
            for (int z = area.z0; z <= area.z1; z++) {
                for (int y = floor; y < floor + 4; y++) {
                    level.setBlock(cursor.set(x, y, z), barrier, 2);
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
            for (int x = bb.x0; x <= bb.x1; x++) {
                for (int z = bb.z0; z <= bb.z1; z++) {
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
        for (int x = area.x0; x <= area.x1; x++) {
            for (int z = area.z0; z <= area.z1; z++) {
                for (int y = 0; y < 256; y++) {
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
        return StructureVolume.compact(src);
    }
    /** 整座结构无法生成时优先同名模板，再按原结构的起始池尝试可解析的部件。 */
    private static StructureData fallbackTemplate(MinecraftServer server,
                                                  ConfiguredStructureFeature<?, ?> structure,
                                                  ResourceLocation id) {
        StructureManager manager = server.getStructureManager();
        StructureTemplate sameName = manager.get(id);
        if (sameName != null) {
            try {
                // 1.16.5 没有公开的 server.getResourceManager()，沿用本版已有的服务端资源管理器入口。
                return MissingTemplateBlocks.annotate(AuxiliaryLevels.resourceManager(server), id,
                        directTemplate(id, sameName, "sameName"));
            } catch (RuntimeException e) {
                ExporterLog.LOG.debug("同名模板不可用 {}: {}", id, e.toString());
            }
        }
        StructureTemplatePool pool = startPool(structure);
        if (pool == null) {
            return null;
        }
        int depth = structure.config instanceof JigsawConfiguration
                ? ((JigsawConfiguration) structure.config).maxDepth() : 0;
        ResourceManager resources = AuxiliaryLevels.resourceManager(server);
        JsonObject definition = StructureResources.definition(resources, id);
        java.util.Set<StructurePoolElement> seen = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<StructurePoolElement, Boolean>());
        for (StructurePoolElement element : pool.getShuffledTemplates(new Random(0L))) {
            if (!seen.add(element)) {
                continue;
            }
            try {
                List<TemplateSnapshot.Part> parts = new ArrayList<>();
                int missing = TemplateSnapshot.collect(parts, id, manager, element,
                        BlockPos.ZERO, Rotation.NONE);
                if (parts.isEmpty()) {
                    continue;
                }
                ResourceLocation template = element instanceof SinglePoolElement
                        ? TemplateSnapshot.templateLocation((SinglePoolElement) element) : null;
                StructureData data;
                if (template != null && parts.size() == 1) {
                    data = TemplateAssembly.preview(resources, manager::get, key -> registeredPool(server, key),
                            id, parts.get(0), definition, depth, "startPool");
                } else {
                    data = TemplateSnapshot.compose(id, parts, "startPool");
                }
                data.templateSource.addProperty("unresolvedPieces", missing);
                if (template != null) {
                    data.templateSource.addProperty("template", template.toString());
                }
                return data;
            } catch (RuntimeException e) {
                ExporterLog.LOG.debug("结构 {} 起始模板读取失败: {}", id, e.toString());
            }
        }
        return null;
    }

    /** 1.16.5 的模板池由代码注册，优先从服务端注册表读取，未同步时回退内置注册表。 */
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

    private static StructureTemplatePool startPool(ConfiguredStructureFeature<?, ?> structure) {
        try {
            if (structure.config instanceof JigsawConfiguration) {
                return ((JigsawConfiguration) structure.config).startPool().get();
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("读取结构起始池失败: {}", t.toString());
        }
        return null;
    }

    private static StructureData directTemplate(ResourceLocation id, StructureTemplate template, String mode) {
        BlockPos origin = new BlockPos(ORIGIN_X, ORIGIN_Y, ORIGIN_Z);
        TemplateSnapshot.Part part = TemplateSnapshot.read(id, template, origin,
                new StructurePlaceSettings(), false);
        return TemplateSnapshot.compose(id, java.util.Collections.singletonList(part), mode);
    }

    /** 单个模板直接放置（模组只有 .nbt 零件时的备用路径）。 */
    public static StructureData captureTemplate(MinecraftServer server, ResourceLocation id) {
        StructureManager manager = server.getStructureManager();
        StructureTemplate template = manager.get(id);
        if (template == null) {
            throw new IllegalStateException("结构模板不存在：" + id);
        }
        try {
            return MissingTemplateBlocks.annotate(AuxiliaryLevels.resourceManager(server), id,
                    directTemplate(id, template, "template"));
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
        clear(level, origin, sx, sy, sz);
        List<Entity> placedEntities = new ArrayList<>();
        try {
            StructurePlaceSettings settings = new StructurePlaceSettings().setIgnoreEntities(false);
            template.placeInWorld(level, origin, origin, settings, new Random(1234L),
                    2);
            readRegion(level, origin, sx, sy, sz, data, placedEntities);
        } finally {
            discard(placedEntities);
            clear(level, origin, sx, sy, sz);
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
        int axis = face / 2;
        if (axis == 0) {
            return sy * sz;
        }
        if (axis == 1) {
            return sx * sz;
        }
        return sx * sy;
    }

    /** 把平面内序号换算成相对原点的坐标：第 {@code face} 个面外侧偏移一格。 */
    private static int[] planeCell(int face, int i, int sx, int sy, int sz) {
        int axis = face / 2;
        int span = axis == 0 ? sx : (axis == 1 ? sy : sz);
        int offset = face % 2 == 0 ? -1 : span;
        if (axis == 0) {
            return new int[]{offset, i / sz, i % sz};
        }
        if (axis == 1) {
            return new int[]{i % sx, offset, i / sx};
        }
        return new int[]{i % sx, i / sx, offset};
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
                || state.is(Blocks.JIGSAW) || state.is(Blocks.STRUCTURE_BLOCK)) {
            return false;
        }
        if (state.is(BlockTags.SAND)
                || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER)
                || state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS)) {
            return false;
        }
        Block block = state.getBlock();
        return block != Blocks.GRAVEL && block != Blocks.COBBLESTONE
                && block != Blocks.MOSSY_COBBLESTONE && block != Blocks.CLAY
                && block != Blocks.TERRACOTTA && block != Blocks.SNOW
                && block != Blocks.SNOW_BLOCK;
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
                            || state.is(Blocks.BARRIER)
                            || state.is(Blocks.JIGSAW) || state.is(Blocks.STRUCTURE_BLOCK)) {
                        continue;
                    }
                    if (generated && state.getBlock() instanceof net.minecraft.world.level.block.IronBarsBlock) {
                        state = connectBars(level, pos, state,
                                (net.minecraft.world.level.block.IronBarsBlock) state.getBlock());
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
                        && !isItemEntity(candidate))) {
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
                if (entity instanceof LivingEntity) {
                    LivingEntity living = (LivingEntity) entity;
                    if (!living.isNoGravity() && !skipGroundSnap(type.getPath())) {
                        double ground = groundTopBelow(level, entity.getX(), feetY, entity.getZ());
                        if (!Double.isNaN(ground) && feetY - ground > 0.01 && feetY - ground <= 8.0) {
                            feetY = ground;
                        }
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
        switch (path) {
            case "bat":
            case "bee":
            case "allay":
            case "phantom":
            case "vex":
            case "ghast":
            case "blaze":
            case "wither":
            case "ender_dragon":
            case "breeze":
            case "parrot":
            case "squid":
            case "glow_squid":
            case "dolphin":
            case "cod":
            case "salmon":
            case "pufferfish":
            case "tropical_fish":
            case "axolotl":
            case "tadpole":
            case "guardian":
            case "elder_guardian":
            case "frog":
                return true;
            default:
                return false;
        }
    }

    private static boolean isItemEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        ResourceLocation id = Registry.ENTITY_TYPE.getKey(entity.getType());
        return id != null && "minecraft".equals(id.getNamespace()) && "item".equals(id.getPath());
    }

    private static double groundTopBelow(ServerLevel level, double x, double y, double z) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        int startY = (int) Math.floor(y - 1.0E-3D);
        for (int by = startY; by >= startY - 8; by--) {
            BlockPos pos = new BlockPos(bx, by, bz);
            BlockState state = level.getBlockState(pos);
            if (state.isAir()) {
                continue;
            }
            if (state.getCollisionShape(level, pos).isEmpty()) {
                continue;
            }
            double top = by + state.getCollisionShape(level, pos).max(net.minecraft.core.Direction.Axis.Y);
            if (top <= y + 0.01D) {
                return top;
            }
        }
        return Double.NaN;
    }

    /**
     * 从拼图元素里取模板 id：把元素编码成 NBT 再找 location。
     * list 元素递归取第一个子元素，feature/empty 这类没有模板的返回 null。
     */
    private static ResourceLocation templateOf(StructurePoolElement element) {
        try {
            Tag tag = StructurePoolElement.CODEC.encodeStart(NbtOps.INSTANCE, element).result().orElse(null);
            return findLocation(tag);
        } catch (Throwable t) {
            return null;
        }
    }

    private static ResourceLocation findLocation(Tag tag) {
        if (!(tag instanceof CompoundTag)) {
            return null;
        }
        CompoundTag compound = (CompoundTag) tag;
        if (compound.contains("location", 8)) {
            String value = compound.getString("location");
            if (!value.isEmpty()) {
                return ResourceLocation.tryParse(value);
            }
        }
        if (compound.contains("elements", 9)) {
            ListTag list = compound.getList("elements", 10);
            for (int i = 0; i < list.size(); i++) {
                ResourceLocation found = findLocation(list.getCompound(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static ServerLevel voidLevel(MinecraftServer server) {
        ServerLevel level = auxLevel(server, VOID_KEY);
        if (level == null) {
            throw new IllegalStateException("虚空维度不可用：" + VOID_KEY.location());
        }
        return level;
    }

    private static ServerLevel auxLevel(MinecraftServer server, ResourceKey<Level> key) {
        ServerLevel level = server.getLevel(key);
        if (level == null) {
            // 旧存档可能没有记录后加的数据包维度，按 JSON 现场补建
            level = AuxiliaryLevels.ensure(server, key);
        }
        return level;
    }

    /** 清理临时维度工作区：覆盖 scanHeight 会读取的整个高度，避免残留旧结构。 */
    private static void resetWorkspace(ServerLevel level, BlockPos origin, int sx, int sz) {
        if (!level.dimension().equals(VOID_KEY)) {
            throw new IllegalArgumentException("非结构临时维度");
        }
        int x0 = origin.getX();
        int z0 = origin.getZ();
        // 1.16.5 世界高度固定 0..255
        clear(level, new BlockPos(x0, 0, z0), sx, 256, sz);
        discardInBox(level, new BlockPos(x0, 0, z0), sx, 256, sz);
    }

    private static void discard(List<Entity> entities) {
        for (Entity entity : entities) {
            try {
                entity.remove();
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
                entity.remove();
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
            net.minecraft.world.level.block.state.properties.BooleanProperty property;
            switch (direction) {
                case NORTH:
                    property = net.minecraft.world.level.block.PipeBlock.NORTH;
                    break;
                case SOUTH:
                    property = net.minecraft.world.level.block.PipeBlock.SOUTH;
                    break;
                case WEST:
                    property = net.minecraft.world.level.block.PipeBlock.WEST;
                    break;
                case EAST:
                default:
                    property = net.minecraft.world.level.block.PipeBlock.EAST;
                    break;
            }
            state = state.setValue(property, bars.attachsTo(neighbor, solid));
        }
        return state;
    }

    static void requireWorkspace(ServerLevel level) {
        if (!level.dimension().equals(VOID_KEY)) {
            throw new IllegalArgumentException("非结构临时维度");
        }
    }

    /** 把放置区域重新清成空气，避免结构留在存档里。 */
    private static void clear(ServerLevel level, BlockPos origin, int sx, int sy, int sz) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    BlockPos pos = origin.offset(x, y, z);
                    if (!level.getBlockState(pos).isAir()) {
                        level.setBlock(pos, air, 2);
                    }
                }
            }
        }
    }
}
