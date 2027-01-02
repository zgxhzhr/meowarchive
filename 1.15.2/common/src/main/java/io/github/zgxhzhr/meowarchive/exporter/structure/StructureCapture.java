package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.mixin.TemplatePieceAccess;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.feature.structures.SinglePoolElement;
import net.minecraft.core.Registry;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSourceSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorType;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.OverworldGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/**
 * 服务端结构抓取。
 *
 * <p>主路径是「整体结构」：从 {@code STRUCTURE_FEATURE} 注册表取结构定义，用世界生成逻辑
 * 展开 Jigsaw 拼图（村庄、远古城市、前哨站这类），再把展开后的每个模板按位置/旋转放进
 * 工作维度，读回方块、方块实体和实体。
 *
 * <p>备用路径是单个 {@code structures/*.nbt} 模板（模组只放了零件、没有 worldgen 定义时用）。
 *
 * <p>与虚空拍照分开：结构放置用一个远离出生点的槽位区，底部铺 32 层屏障当「地表」——
 * 矿洞、要塞、海底神殿这些结构要查地表高度，纯空气里高度图全是世界底部，生成出来的
 * 东西会掉到世界外面。读完立刻清空，存档里不会留下结构。
 *
 * <p>1.15.2 没有命名维度类型，优先用平台提供的虚空维度，没有时回退主世界。
 * 所有方法必须在服务端线程调用。
 */
public final class StructureCapture {
    /** 远离虚空拍照的槽位区（0,129,0 周围 ±512 网格）。 */
    private static final int ORIGIN_X = 16384;
    private static final int ORIGIN_Z = 16384;
    /** 世界高度 0..255。 */
    private static final int ORIGIN_Y = 0;
    /** 生成高度：给拼图留出上下各约两格的余量，虚空维度地表高度为 0 会卡死展开。 */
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
    /** 1.15.2 没有 templateName 字段，反射取不到时为 null。 */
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

    /** 首次展开没有部件时，换这些原版群系兜底重试（主路径优先用结构自己声明的群系）。 */
    private static final String[] FALLBACK_BIOMES = {
            "plains", "beach", "snowy_beach", "stone_shore", "dark_forest", "deep_ocean", "ocean",
            "warm_ocean", "frozen_ocean", "desert", "savanna", "taiga", "jungle", "swamp",
            "badlands", "mushroom_fields", "snowy_tundra", "mountains", "forest", "birch_forest",
            "snowy_taiga", "wooded_mountains"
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
    static final long MAX_SEARCH_NANOS = 1_200_000_000L;

    private StructureCapture() {
    }

    /**
     * 列出一个命名空间里的整体结构（STRUCTURE_FEATURE 注册表）。
     *
     * <p>1.15.2 没有 `worldgen/structure` 数据包定义，也没有条件加载的结构资源，
     * 结构只能来自注册表；因此这里不做「未注册条件结构」补查，保持注册表枚举。
     */
    public static List<ResourceLocation> listStructures(MinecraftServer server, String namespace) {
        Registry<StructureFeature<?>> registry = Registry.STRUCTURE_FEATURE;
        List<ResourceLocation> out = new ArrayList<>();
        for (ResourceLocation id : registry.keySet()) {
            if (namespace == null || namespace.trim().isEmpty() || id.getNamespace().equals(namespace)) {
                out.add(id);
            }
        }
        out.sort(Comparator.comparing(ResourceLocation::toString));
        return out;
    }

    /** 列出一个命名空间里的裸模板（structures/*.nbt）。 */
    public static List<ResourceLocation> listTemplates(MinecraftServer server, String namespace) {
        // 1.15.2 的 StructureManager 没有列出模板的入口，直接从资源管理器里按路径扫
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

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static boolean canStart(ChunkGenerator generator, Biome biome, StructureFeature<?> structure) {
        try {
            return generator.isBiomeValidStartForStructure(biome, (StructureFeature) structure);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isValidStart(Biome biome, StructureFeature<?> structure) {
        try {
            return biome.isValidStart((StructureFeature) structure);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 结构展开用的生成器：默认主世界设置 + 只产出目标群系的群系源。
     * 不能直接用工作维度（虚空维度）的平坦生成器：它会用自身单一群系做校验，
     * 传入其它群系会一律判无效，原版结构因此一个部件都展不开。
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ChunkGenerator<?> sampleGenerator(ServerLevel level, Biome biome) {
        FixedBiomeSourceSettings sourceSettings = new FixedBiomeSourceSettings(level.getLevelData());
        sourceSettings.setBiome(biome);
        BiomeSource source = new FixedBiomeSource(sourceSettings);
        return ChunkGeneratorType.SURFACE.create(level, source, new OverworldGeneratorSettings());
    }

    /**
     * 整体抓取一个 worldgen 结构：先展开，再把所有部件合成到一个坐标空间里读回来。
     *
     * <p>直接生成在原点所在的区块里，部件坐标就是世界绝对坐标，读回时用结构真实包围盒。
     * 所有部件统一走原版 {@code StructurePiece.postProcess}：拼图件用自己那份模板/处理器，
     * 矿洞、要塞这类自己画方块，因此不再只认拼图结构。
     *
     * <p>1.15.2 的 StructureStart 由 {@code getStartFactory().create} 构造后调
     * {@code generatePieces(生成器, 模板管理器, chunkX, chunkZ, 群系)} 展开。
     */
    private static StructureStart tryGenerate(MinecraftServer server, StructureFeature<?> structure,
                                              ChunkGenerator generator,
                                              StructureManager manager,
                                              ServerLevel level, ChunkPos chunkPos,
                                              Biome biome) {
        try {
            ChunkGenerator<?> sampleGenerator = sampleGenerator(level, biome);
            if (!canStart(sampleGenerator, biome, structure)) {
                return null;
            }
            StructureStart start = structure.getStartFactory().create(structure,
                    chunkPos.x, chunkPos.z, BoundingBox.getUnknownBox(), 0, level.getSeed());
            if (start == null) {
                return null;
            }
            start.generatePieces(sampleGenerator, manager, chunkPos.x, chunkPos.z, biome);
            return start;
        } catch (Throwable t) {
            ExporterLog.LOG.debug("结构展开尝试失败: {}", t.toString());
            return null;
        }
    }

    /**
     * 换群系重试展开：先按地形在原点处的群系，再兜底一批常见原版群系。
     * 命中第一个能出部件的就返回。
     */
    private static StructureStart retryGeneration(MinecraftServer server, StructureFeature<?> structure,
                                                  ChunkGenerator generator,
                                                  StructureManager manager, ServerLevel level,
                                                  ChunkPos chunkPos,
                                                  BiomeSource biomeSource) {
        Registry<Biome> biomeRegistry = Registry.BIOME;
        Biome originBiome = null;
        try {
            originBiome = biomeSource.getNoiseBiome(ORIGIN_X >> 2, GENERATE_Y >> 2, ORIGIN_Z >> 2);
        } catch (Throwable ignored) {
            // 取不到就只走兜底列表
        }
        if (originBiome != null) {
            StructureStart retry = tryGenerate(server, structure, generator, manager,
                    level, chunkPos, originBiome);
            if (retry != null && retry.isValid() && !retry.getPieces().isEmpty()) {
                return retry;
            }
        }
        int tries = 0;
        long deadline = System.nanoTime() + MAX_SEARCH_NANOS;
        for (ResourceLocation key : biomeRegistry.keySet()) {
            if (System.nanoTime() > deadline) {
                break;
            }
            Biome biome = biomeRegistry.get(key);
            if (biome == null || !isValidStart(biome, structure)) {
                continue;
            }
            if (++tries > MAX_BIOME_TRIES) {
                break;
            }
            StructureStart retry = tryGenerate(server, structure, generator, manager,
                    level, chunkPos, biome);
            if (retry != null && retry.isValid() && !retry.getPieces().isEmpty()) {
                return retry;
            }
        }
        for (String name : FALLBACK_BIOMES) {
            if (++tries > MAX_BIOME_TRIES || System.nanoTime() > deadline) {
                break;
            }
            Biome biome = biomeRegistry.get(new ResourceLocation("minecraft", name));
            if (biome == null) {
                continue;
            }
            StructureStart retry = tryGenerate(server, structure, generator, manager,
                    level, chunkPos, biome);
            if (retry != null && retry.isValid() && !retry.getPieces().isEmpty()) {
                return retry;
            }
        }
        return null;
    }

    public static StructureData captureStructure(MinecraftServer server, ResourceLocation id) {
        ServerLevel level = workLevel(server);
        StructureManager manager = level.getStructureManager();
        StructureFeature<?> structure = Registry.STRUCTURE_FEATURE.get(id);
        if (structure == null) {
            // 未注册结构：先同名模板，再按同 ID 的模板池或原版起始池沿拼图连接块合成预览。
            StructureData preview = StructureResources.previewUnregistered(id, manager::get, server.getResources());
            if (preview != null) {
                ExporterLog.LOG.info("结构 {} 未注册，按模板/拼图连接块输出预览：{}", id, preview.templateSource);
                return preview;
            }
            throw new IllegalStateException("结构未注册且未找到可用模板：" + id);
        }

        ChunkPos chunkPos = new ChunkPos(ORIGIN_X >> 4, ORIGIN_Z >> 4);
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        StructureGeneration generation = null;
        StructureStart start = null;
        // 先按真实已加载维度的群系源匹配原生展开环境；匹配不到或失败时保留既有固定群系重试。
        try {
            generation = StructureGeneration.find(server, structure, id, chunkPos);
            if (generation != null) {
                start = generation.start();
            }
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.warn("结构 {} 在匹配维度展开失败，改走固定群系展开：{}", id, failure.toString());
        }
        if (start == null) {
            // 优先用平台提供的真实地形维度做群系判定；没有时退回工作维度。
            ServerLevel terrain = Services.PLATFORM.terrainLevel(server);
            ServerLevel sourceLevel = terrain == null ? level : terrain;
            if (terrain != null) {
                generation = StructureGeneration.findTerrain(server, structure, terrain, chunkPos);
                if (generation != null) start = generation.start();
            }
            if (start == null) {
                net.minecraft.world.level.biome.BiomeSource source = sourceLevel.getChunkSource().getGenerator().getBiomeSource();
                start = retryGeneration(server, structure, sourceLevel.getChunkSource().getGenerator(), manager, sourceLevel, chunkPos, source);
            }
        }
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            StructureData fallback = null;
            try {
                fallback = fallbackTemplate(server, id);
            } catch (RuntimeException e) {
                ExporterLog.LOG.debug("结构 {} 模板兜底失败: {}", id, e.toString());
            }
            if (fallback != null) {
                ExporterLog.LOG.warn("结构 {} 生成失败，使用模板兜底：{}", id, fallback.templateSource);
                return fallback;
            }
            throw new IllegalStateException("结构没有展开出任何部件：" + id);
        }
        // 原版 postProcess 会把放置失败的部件从列表里摘掉，先留一份快照给后续重试
        List<StructurePiece> pieces = new ArrayList<>(start.getPieces());
        int totalPieces = pieces.size();
        // 起始池只展开出单个拼图部件时（常见于子池未接上），沿拼图连接块补全连接后再预览，
        // 避免把结构导出成只有一块基板的残缺形状。
        if (pieces.size() == 1 && pieces.get(0) instanceof PoolElementStructurePiece) {
            StructureData assembled = StructureResources.previewStartPool(id,
                    StructureResources.startPools(id), manager::get, "startPool",
                    StructureResources.depthFor(id));
            if (assembled != null && assembled.templateSource != null
                    && assembled.templateSource.has("templates")
                    && assembled.templateSource.get("templates").getAsInt() > 1) {
                ExporterLog.LOG.info("结构 {} 只展开出起始部件，改为沿拼图连接块合成 {} 个模板：{}", id,
                        assembled.templateSource.get("templates").getAsInt(), assembled.templateSource);
                StructureVolume.trimOpenFluid(assembled);
                return assembled;
            }
        }

        BoundingBox raw = start.getBoundingBox();
        // 世界高度只有 0..255，生成时上下展开可能越界，越界部分直接裁掉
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
            throw new IllegalStateException("结构高 " + sy + " 超过可用高度，跳过");
        }
        if ((long) sx * sy > MAX_VOLUME / sz) {
            throw new IllegalStateException("结构过大（" + sx + "x" + sy + "x" + sz + "），跳过");
        }

        BlockPos origin = new BlockPos(placeBox.x0, placeBox.y0, placeBox.z0);
        int px = placeBox.getXSpan();
        int py = placeBox.getYSpan();
        int pz = placeBox.getZSpan();
        StructureTerrain terrain = null;
        // 控制双份噪声的区块数和背景数组大小。超大结构保留原维度布局和平台回退。
        if (generation != null && (long) px * py * pz <= 5_000_000L && (long) px * pz <= 40_000L) {
            try {
                terrain = StructureTerrain.generate(generation, placeBox);
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.warn("结构 {} 的地形无法重建，保留平台回退", id, failure);
            }
        }
        int floor = generation == null ? PLATFORM_Y
                : Math.max(1, Math.min(252, generation.generator().getSeaLevel() - 3));
        List<Entity> placedEntities = new ArrayList<>();
        int placed = 0;
        int failed = 0;
        StructureData data = null;
        ServerLevel source = generation != null && StructureTerrain.usesRegion(generator)
                && generation.level() instanceof ServerLevel ? (ServerLevel) generation.level() : null;
        try (PreviewStructureIndex registration = new PreviewStructureIndex()) {
            registration.install(level, start, box);
            // 放置方式按可靠性依次尝试，哪种真的留下了方块就用哪种：
            // 0 = 整体 postProcess（StructureStart 转发给各部件）
            // 1 = 逐部件 postProcess，每个部件用自己那圈包围盒
            // 2 = 模板件兜底：直接贴它自己的模板
            // 过大的窗口无法安装整片地形。先按需查询原地形，失败或空结果再走原平台路径。
            boolean canBackdrop = generation != null && terrain == null
                    && StructureTerrain.hasTerrainHeight(generator, generation);
            for (int pass = canBackdrop ? -1 : 0; pass < 4 && data == null; pass++) {
                int strategy = Math.max(0, pass);
                boolean lazyTerrain = pass < 0;
                resetWorkspace(level, origin, px, pz);
                boolean withTerrain = terrain != null && strategy == 0;
                List<BlockPos> footholds = withTerrain || lazyTerrain
                        ? java.util.Collections.<BlockPos>emptyList() : layPlatform(level, placeBox, pieces, floor);
                if (withTerrain) {
                    terrain.install(level);
                }
                discard(placedEntities);
                placedEntities.clear();
                try {
                    StructureBackdrop backdrop = lazyTerrain
                            ? new StructureBackdrop(generation, level, source)
                            : null;
                    placed = strategy == 0 && generation != null
                            ? placeChunks(generation, level, placeBox, withTerrain ? terrain : null, backdrop)
                            : placeAll(strategy, start, pieces, level, generator, placeBox, chunkPos);
                } catch (Throwable t) {
                    failed++;
                    placed = 0;
                    ExporterLog.LOG.warn("结构放置失败 {}（方式 {}）: {}", id, strategy, t.toString());
                }
                removeFootholds(level, footholds);
                StructureData attempt = new StructureData(id, px, py, pz);
                readRegion(level, origin, px, py, pz, attempt, placedEntities, true, true);
                attempt.tintOrigin = origin;
                StructureComparison comparison = null;
                boolean replayed = false;
                if (withTerrain) {
                    StructureData reference = comparisonSource(level, generation, placeBox, attempt, floor,
                            placedEntities);
                    if (reference != null) {
                        comparison = new StructureComparison(attempt, reference);
                    }
                    terrain.retainStructure(attempt, comparison);
                    if (comparison != null && suspicious(box, attempt.nonAirCount)
                            && comparison.preferReplay(attempt)) {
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
                                    ax, ay, az, deep, placedEntities, true, true);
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
                    if (generation != null) {
                        data.tintBiomes = generation.biomes();
                        data.generation.addProperty("dimension", generation.dimension().toString());
                        data.generation.addProperty("fixedBiome", generation.fixedBiome());
                        if (generation.terrainSearch(new ChunkPos(ORIGIN_X >> 4, ORIGIN_Z >> 4)) != null) {
                            data.generation.addProperty("terrainSearch", generation.terrainSearch(new ChunkPos(ORIGIN_X >> 4, ORIGIN_Z >> 4)));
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
                try {
                    StructureData fallback = TemplateSnapshot.pieces(id, pieces, manager);
                    if (fallback != null) {
                        ExporterLog.LOG.warn("结构 {} 放置失败，已按模板布局合成 {} 个部件：{}", id,
                                fallback.templateSource, pieces.size());
                        data = fallback;
                    }
                } catch (RuntimeException layoutFailure) {
                    ExporterLog.LOG.debug("结构 {} 模板布局合成失败: {}", id, layoutFailure.toString());
                }
            }
            if (data == null) {
                try {
                    StructureData fallback = StructureResources.fallbackTemplate(id, manager::get,
                            server.getResources());
                    if (fallback != null) {
                        ExporterLog.LOG.warn("结构 {} 放置失败，已按模板/拼图连接块合成：{}", id,
                                fallback.templateSource);
                        data = fallback;
                    }
                } catch (RuntimeException layoutFailure) {
                    ExporterLog.LOG.debug("结构 {} 模板/拼图兜底合成失败: {}", id, layoutFailure.toString());
                }
            }
            if (data == null) {
                throw new IllegalStateException("结构放置后没有留下任何方块：" + id);
            }
            // 海底神殿会把周围海水一起写进来，那属于环境不是结构，去掉
            StructureVolume.trimOpenFluid(data);
            int gap = StructureGeneration.gap(start);
            if (gap > StructureGeneration.GAP_LIMIT && data.generation != null) {
                data.generation.addProperty("pieceGap", gap);
            }
            // 模板兜底路径没有放置阶段的 generation 记录；没有该记录时不写入风险提示。
            if (data.generation != null && (gap > StructureGeneration.GAP_LIMIT || suspicious(box, data.nonAirCount)
                    || placed < start.getPieces().size() || raw.y0 < minY || raw.y1 > maxY)) {
                data.generation.addProperty("possiblyIncomplete", true);
                ExporterLog.LOG.warn("结构 {} 可能不完整，范围 {}x{}x{}，实际 {} 格，部件调用 {}/{}",
                        id, sx, sy, sz, data.nonAirCount, placed, start.getPieces().size());
            }
        } finally {
            discard(placedEntities);
            resetWorkspace(level, origin, px, pz);
        }
        ExporterLog.LOG.info("结构 {} 放置调用 {}/{}，失败尝试 {}，读回 {} 格，范围 {}x{}x{}，生成环境 {}",
                id, placed, totalPieces, failed, data.nonAirCount, sx, sy, sz, data.generation);
        StructureData result = resolveMarker(server, start.getPieces(), data);
        DimensionSky.attach(server, result, result.generation, null);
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
            StructureTemplate template = workLevel(server).getStructureManager().get(id);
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
            MissingTemplateBlocks.annotate(server.getResources(), id, body);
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

    /**
     * 和游戏装饰阶段一样按区块裁剪范围与装饰种子调用结构放置。1.15.2 把结构作为群系特征注册在
     * 对应装饰步里，特征随机种子由「该步特征列表中的索引」和装饰步序号共同决定；优先从本次展开
     * 通过校验的群系里找出该结构所在装饰步与索引，找不到时退回结构注册顺序近似。种子与区块坐标绑定。
     */
    /** 只比较已展开的同一座结构。重新抽起始池可能生成另一套建筑，不能拿来补缺。 */
    private static StructureData comparisonSource(ServerLevel level, StructureGeneration context,
                                                  BoundingBox box, StructureData actual, int floor,
                                                  List<Entity> entities) {
        if (context == null || context.start() == null
                || actual.cellCount() > StructureComparison.MAX_CELLS) {
            return null;
        }
        StructureStart start = context.start();
        StructureManager manager = level.getStructureManager();
        try {
            StructureData reference = TemplateSnapshot.pieces(actual.id, start.getPieces(), manager, true);
            if (reference != null) {
                return reference;
            }
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构 {} 模板比对不可用，尝试逐件放置", actual.id, failure);
        }
        // 纯代码部件没有 NBT 模板。1.15.2 没有 StructureStart 静态反序列化入口，
        // 按部件自己的序列化数据克隆同一布局，不重抽起始池。
        try {
            List<StructurePiece> copy = clonePieces(start.getPieces(), manager);
            if (!sameLayout(start.getPieces(), copy)) {
                return null;
            }
            discard(entities);
            entities.clear();
            resetWorkspace(level, actual.tintOrigin, actual.sizeX, actual.sizeZ);
            List<BlockPos> footholds = layPlatform(level, box, copy, floor);
            ChunkPos pos = new ChunkPos(start.getChunkX(), start.getChunkZ());
            int placed = placeAll(1, start, copy, level, context.generator(), box, pos);
            removeFootholds(level, footholds);
            if (placed != copy.size() || !sameLayout(start.getPieces(), copy)) {
                return null;
            }
            StructureData replay = new StructureData(actual.id, actual.sizeX, actual.sizeY, actual.sizeZ);
            replay.tintOrigin = actual.tintOrigin;
            readRegion(level, replay.tintOrigin, replay.sizeX, replay.sizeY, replay.sizeZ, replay, entities,
                    true, true);
            return replay.nonAirCount == 0 ? null : replay;
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构 {} 无法重放同一布局，保留原地形放置", actual.id, failure);
            return null;
        }
    }

    static boolean sameLayout(List<StructurePiece> original, List<StructurePiece> copy) {
        if (copy == null || copy.size() != original.size()) {
            return false;
        }
        for (int i = 0; i < original.size(); i++) {
            StructurePiece a = original.get(i);
            StructurePiece b = copy.get(i);
            if (a.getClass() != b.getClass() || a.getType() != b.getType()
                    || a.getOrientation() != b.getOrientation() || a.getRotation() != b.getRotation()
                    || a.getGenDepth() != b.getGenDepth() || !sameBounds(a.getBoundingBox(), b.getBoundingBox())) {
                return false;
            }
        }
        return true;
    }

    /** 1.15.2 的 BoundingBox 没有重写 equals，必须逐字段比较坐标范围。 */
    private static boolean sameBounds(BoundingBox a, BoundingBox b) {
        return a.x0 == b.x0 && a.y0 == b.y0 && a.z0 == b.z0
                && a.x1 == b.x1 && a.y1 == b.y1 && a.z1 == b.z1;
    }

    static List<StructurePiece> clonePieces(List<StructurePiece> pieces, StructureManager manager) {
        List<StructurePiece> copy = new ArrayList<StructurePiece>();
        for (StructurePiece piece : pieces) {
            CompoundTag tag = piece.createTag();
            StructurePiece cloned = piece.getType().load(manager, tag.copy());
            if (cloned == null || cloned.getClass() != piece.getClass()
                    || cloned.getType() != piece.getType() || !tag.equals(cloned.createTag())
                    || !TemplateSnapshot.usable(cloned)) {
                // 1.15.2 没有 StructureStart 静态反序列化入口，个别特殊子类（如下界要塞 StartPiece）
                // 逐件 load 会还原成另一个类。此时不能假装布局一致，拒绝克隆并回退到原地形放置。
                ExporterLog.LOG.debug("结构部件无法按序列化数据往返克隆：{} -> {}",
                        piece.getClass().getName(), cloned == null ? "null" : cloned.getClass().getName());
                return null;
            }
            copy.add(cloned);
        }
        return copy;
    }

    private static int placeChunks(StructureGeneration context, ServerLevel level, BoundingBox bounds,
                                   StructureTerrain terrain, StructureBackdrop backdrop) {
        StructureStart start = context.start();
        StructureFeature<?> feature = start.getFeature();
        int[] placement = featurePlacement(context, feature);
        WorldgenRandom random = new WorldgenRandom();
        BoundingBox box = start.getBoundingBox();
        LevelAccessor target = terrain == null ? level : terrain.recordingView(level);
        if (backdrop != null) target = backdropView(target, backdrop);
        for (int cx = box.x0 >> 4; cx <= box.x1 >> 4; cx++) {
            for (int cz = box.z0 >> 4; cz <= box.z1 >> 4; cz++) {
                ChunkPos pos = new ChunkPos(cx, cz);
                long decoration = random.setDecorationSeed(context.seed(), pos.getMinBlockX(), pos.getMinBlockZ());
                random.setFeatureSeed(decoration, placement[0], placement[1]);
                BoundingBox clip = new BoundingBox(
                        Math.max(bounds.x0, pos.getMinBlockX()), bounds.y0,
                        Math.max(bounds.z0, pos.getMinBlockZ()),
                        Math.min(bounds.x1, pos.getMaxBlockX()), bounds.y1,
                        Math.min(bounds.z1, pos.getMaxBlockZ()));
                start.postProcess(target, context.generator(), random, clip, pos);
            }
        }
        if (backdrop != null) {
            backdrop.retainWalls(bounds, (pos, state) -> {
                if (level.getBlockState(pos).isAir()) {
                    level.setBlock(pos, state, 2);
                }
            });
        }
        return start.getPieces().size();
    }


    /**
     * 按需背景路径的只读/记录代理：结构写入仍落到临时世界，同时把每次写方块通知给背景，
     * 以便最后只保留紧贴挖空腔体的一层原岩。按方法签名识别写入，兼容 Fabric/Forge 映射差异。
     */
    private static LevelAccessor backdropView(final LevelAccessor delegate, final StructureBackdrop backdrop) {
        return (LevelAccessor) java.lang.reflect.Proxy.newProxyInstance(
                LevelAccessor.class.getClassLoader(), new Class<?>[]{LevelAccessor.class},
                (proxy, method, args) -> {
                    Class<?>[] types = method.getParameterTypes();
                    if (method.getReturnType() == boolean.class && args != null && args.length >= 3
                            && types[0] == BlockPos.class && types[1] == net.minecraft.world.level.block.state.BlockState.class
                            && types[2] == int.class) {
                        try {
                            boolean changed = Boolean.TRUE.equals(method.invoke(delegate, args));
                            BlockPos pos = (BlockPos) args[0];
                            net.minecraft.world.level.block.state.BlockState state =
                                    (net.minecraft.world.level.block.state.BlockState) args[1];
                            if (changed || delegate.getBlockState(pos) == state) {
                                backdrop.record(pos, state);
                            }
                            return changed;
                        } catch (java.lang.reflect.InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (java.lang.reflect.InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }

    /** 返回 {群系装饰步特征列表中的索引, 装饰步序号}，对应 1.15.2 的 setFeatureSeed。 */
    static int[] featurePlacement(StructureGeneration context, StructureFeature<?> feature) {
        Biome biome = context.biome();
        if (biome != null) {
            for (GenerationStep.Decoration step : GenerationStep.Decoration.values()) {
                java.util.List<net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?>> features =
                        biome.getFeaturesForStep(step);
                if (features == null) {
                    continue;
                }
                for (int i = 0; i < features.size(); i++) {
                    net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?> configured = features.get(i);
                    if (matchesFeature(configured, feature)) {
                        return new int[]{i, step.ordinal()};
                    }
                }
            }
        }
        // 退路：按结构注册顺序与地表装饰步近似。
        int index = 0;
        for (StructureFeature<?> candidate : Feature.STRUCTURES_REGISTRY.values()) {
            if (candidate == feature) {
                break;
            }
            index++;
        }
        return new int[]{index, GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal()};
    }


    /**
     * 群系特征列表里结构通常被 {@code Feature.DECORATED} 包装一层（{@code makeComposite} /
     * {@code decorated(NOPE)}），真实结构特征在 {@code DecoratedFeatureConfiguration.feature} 里。
     */
    private static boolean matchesFeature(net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?> configured, StructureFeature<?> feature) {
        if (configured == null) {
            return false;
        }
        if (configured.feature == feature) {
            return true;
        }
        if (configured.config instanceof net.minecraft.world.level.levelgen.feature.configurations.DecoratedFeatureConfiguration) {
            net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?> inner = ((net.minecraft.world.level.levelgen.feature.configurations.DecoratedFeatureConfiguration) configured.config).feature;
            return inner != null && inner.feature == feature;
        }
        return false;
    }

    /** 按指定方式把结构部件写进世界，返回部件数量。 */
    private static int placeAll(int strategy, StructureStart start, List<StructurePiece> pieces,
                                ServerLevel level, ChunkGenerator generator,
                                BoundingBox box, ChunkPos chunkPos) {
        if (strategy == 0) {
            start.postProcess(level, generator, new Random(1234L), box, chunkPos);
            return pieces.size();
        }
        int count = 0;
        if (strategy == 2) {
            // 模板件兜底：直接拿它自己那份模板贴，轴心取模板位置、不裁剪。
            // 原版那套「轴心 + 裁剪盒」对单模板结构经常把方块全裁掉。
            for (StructurePiece piece : pieces) {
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
                    template.placeInWorld(level, position, settings, 2);
                    count++;
                } catch (Throwable t) {
                    ExporterLog.LOG.debug("模板直贴失败: {}", t.toString());
                }
            }
            return count;
        }
        for (StructurePiece piece : pieces) {
            Random random = new Random(1234L + piece.getGenDepth());
            BoundingBox bb = piece.getBoundingBox();
            try {
                piece.postProcess(level, generator, random, bb, chunkPos);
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
    private static List<BlockPos> layPlatform(ServerLevel level, BoundingBox area, List<StructurePiece> pieces,
                                              int floor) {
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
        for (StructurePiece piece : pieces) {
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
                    if (state.isAir() || state.getBlock() == Blocks.BARRIER) {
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

    /** 单个模板直接放置（模组只有 .nbt 零件时的备用路径）。 */
    public static StructureData captureTemplate(MinecraftServer server, ResourceLocation id) {
        ServerLevel level = workLevel(server);
        StructureManager manager = level.getStructureManager();
        StructureTemplate template = manager.get(id);
        if (template == null) {
            throw new IllegalStateException("结构模板不存在：" + id);
        }
        try {
            StructureData direct = directTemplate(id, template, "template");
            return MissingTemplateBlocks.annotate(server.getResources(), id, direct);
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
            throw new IllegalStateException("结构高 " + sy + " 超过可用高度，跳过");
        }
        BlockPos origin = new BlockPos(ORIGIN_X, ORIGIN_Y, ORIGIN_Z);
        StructureData data = new StructureData(id, sx, sy, sz);
        clear(level, origin, sx, sy, sz);
        List<Entity> placedEntities = new ArrayList<>();
        try {
            StructurePlaceSettings settings = new StructurePlaceSettings().setIgnoreEntities(false);
            template.placeInWorld(level, origin, settings, 2);
            readRegion(level, origin, sx, sy, sz, data, placedEntities, true, true);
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
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }
        Block block = state.getBlock();
        if (block == Blocks.STRUCTURE_VOID || block == Blocks.BARRIER
                || block == Blocks.JIGSAW || block == Blocks.STRUCTURE_BLOCK) {
            return false;
        }
        if (state.is(BlockTags.SAND) || state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS)) {
            return false;
        }
        return block != Blocks.GRAVEL && block != Blocks.COBBLESTONE
                && block != Blocks.MOSSY_COBBLESTONE && block != Blocks.CLAY
                && block != Blocks.TERRACOTTA && block != Blocks.SNOW
                && block != Blocks.SNOW_BLOCK && block != Blocks.STONE
                && block != Blocks.DIRT && block != Blocks.NETHERRACK;
    }

    /** 读回放置区域：方块、方块实体、实体。 */
    static void readRegion(ServerLevel level, BlockPos origin, int sx, int sy, int sz,
                           StructureData data, List<Entity> placedEntities) {
        readRegion(level, origin, sx, sy, sz, data, placedEntities, true, false);
    }

    static void readRegion(ServerLevel level, BlockPos origin, int sx, int sy, int sz,
                           StructureData data, List<Entity> placedEntities,
                           boolean includeEntities) {
        readRegion(level, origin, sx, sy, sz, data, placedEntities, includeEntities, false);
    }

    static void readRegion(ServerLevel level, BlockPos origin, int sx, int sy, int sz,
                           StructureData data, List<Entity> placedEntities,
                           boolean includeEntities, boolean connectBars) {
        readRegion(level, origin, sx, sy, sz, data, placedEntities, includeEntities, connectBars, false);
    }

    /**
     * @param settle 是否按邻居重新结算连接/形状属性。地貌采样读的是存档里的原始世界：
     *               世界生成跳过邻居更新，荆棘/力场/栅栏等会停在未连接状态；结构预览在
     *               临时维度里放置时已触发更新，不需要再结算。真实世界的采样只读不写。
     */
    static void readRegion(ServerLevel level, BlockPos origin, int sx, int sy, int sz,
                           StructureData data, List<Entity> placedEntities,
                           boolean includeEntities, boolean connectBars, boolean settle) {
        net.minecraft.world.level.LevelAccessor neighborView = settle ? NeighborStates.readOnly(level) : null;
        java.util.Map<BlockState, Integer> palette = new java.util.IdentityHashMap<>();
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    BlockPos pos = origin.offset(x, y, z);
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) {
                        continue;
                    }
                    Block block = state.getBlock();
                    if (block == Blocks.STRUCTURE_VOID || block == Blocks.BARRIER
                            || block == Blocks.JIGSAW || block == Blocks.STRUCTURE_BLOCK) {
                        continue;
                    }
                    if (connectBars && state.getBlock() instanceof IronBarsBlock) {
                        // 仅修正快照里的连接状态，不触发世界邻居更新，并保留含水等其它属性。
                        state = connectBars(level, pos, state, (IronBarsBlock) state.getBlock());
                    }
                    if (neighborView != null) {
                        state = NeighborStates.settle(neighborView, pos, state);
                        if (state.isAir()) {
                            continue;
                        }
                        Block settled = state.getBlock();
                        if (settled == Blocks.STRUCTURE_VOID || settled == Blocks.BARRIER
                                || settled == Blocks.JIGSAW || settled == Blocks.STRUCTURE_BLOCK) {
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

    /** 按最终放置后的邻居状态重算铁栏杆/玻璃板的四向连接，只改快照状态本身。 */
    static BlockState connectBars(BlockGetter level, BlockPos pos, BlockState state, IronBarsBlock bars) {
        for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos next = pos.relative(direction);
            BlockState neighbor = level.getBlockState(next);
            boolean solid = neighbor.isFaceSturdy(level, next, direction.getOpposite());
            state = state.setValue(PipeBlock.PROPERTY_BY_DIRECTION.get(direction),
                    bars.attachsTo(neighbor, solid));
        }
        return state;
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
     * 结构放置用的工作维度：优先平台提供的虚空维度，没有时回退主世界。
     * 1.15.2 没有数据包维度，Forge 侧用 ModDimension 建了虚空维度；Fabric 侧没有，
     * 回退主世界并在远离出生点的槽位区操作，读完清空。
     */
    /**
     * 整座结构无法生成时优先同名模板直接读取，再按原版起始池沿拼图连接块合成。
     * 1.15.2 没有 worldgen 数据包结构定义，起始池由 {@link StructureResources} 按结构 ID 映射。
     */
    private static StructureData fallbackTemplate(MinecraftServer server, ResourceLocation id) {
        StructureManager manager = workLevel(server).getStructureManager();
        return StructureResources.fallbackTemplate(id, manager::get, server.getResources());
    }

    private static StructureData directTemplate(ResourceLocation id, StructureTemplate template, String mode) {
        BlockPos origin = new BlockPos(ORIGIN_X, ORIGIN_Y, ORIGIN_Z);
        TemplateSnapshot.Part part = TemplateSnapshot.read(id, template, origin,
                new StructurePlaceSettings(), false);
        return TemplateSnapshot.compose(id, java.util.Collections.singletonList(part), mode);
    }

    /** 清理临时工作区：覆盖 scanHeight 会读取的整个高度，避免残留旧结构。 */
    private static void resetWorkspace(ServerLevel level, BlockPos origin, int sx, int sz) {
        int x0 = origin.getX();
        int z0 = origin.getZ();
        // 1.15.2 世界高度固定 0..255
        clear(level, new BlockPos(x0, 0, z0), sx, 256, sz);
        discardInBox(level, new BlockPos(x0, 0, z0), sx, 256, sz);
    }

    private static ServerLevel workLevel(MinecraftServer server) {
        ServerLevel level = Services.PLATFORM.voidLevel(server);
        if (level != null) {
            return level;
        }
        ServerLevel overworld = server.getLevel(DimensionType.OVERWORLD);
        if (overworld == null) {
            throw new IllegalStateException("工作维度不可用");
        }
        return overworld;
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
