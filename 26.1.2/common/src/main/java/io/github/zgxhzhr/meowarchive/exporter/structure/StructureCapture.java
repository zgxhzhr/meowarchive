package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 服务端结构抓取。
 *
 * <p>主路径是「整体结构」：从 {@code worldgen/structure} 注册表取结构定义，用世界生成逻辑
 * 展开 Jigsaw 拼图（村庄、远古城市、前哨站这类），再把展开后的每个模板按位置/旋转放进
 * 虚空维度，读回方块、方块实体和实体。
 *
 * <p>模板直接从游戏解析后的状态和实体列表合成；仅在接口不可用时才走临时维度。
 *
 * <p>与虚空拍照分开：结构用一个专门的 {@code meowarchive:meow_structure} 维度，
 * 底部铺 32 层石头当「地表」——矿洞、要塞、海底神殿这些结构要查地表高度，
 * 纯虚空里高度图全是世界底部，生成出来的东西会掉到世界外面。
 * 读完立刻清空，存档里不会留下结构。所有方法必须在服务端线程调用。
 */
public final class StructureCapture {
    private static final ResourceKey<Level> VOID_KEY = ResourceKey.create(Registries.DIMENSION,
            Identifier.fromNamespaceAndPath("meowarchive", "meow_structure"));
    /** 实心岩层兜底维度：仅用于需要检查地下岩层的自定义结构展开。 */
    private static final ResourceKey<Level> SOLID_KEY = ResourceKey.create(Registries.DIMENSION,
            Identifier.fromNamespaceAndPath("meowarchive", "meow_structure_solid"));
    /** 独立于玩家存档类型（超平坦/放大化等）的噪声主世界地形维度。 */
    private static final ResourceKey<Level> TERRAIN_KEY = ResourceKey.create(Registries.DIMENSION,
            Identifier.fromNamespaceAndPath("meowarchive", "meow_terrain"));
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
    private static final int PLATFORM_Y = 80;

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
    public static List<Identifier> listStructures(MinecraftServer server, String namespace) {
        Registry<Structure> registry = server.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        var files = server.getResourceManager()
                .listResources("worldgen/structure", file -> file.getPath().endsWith(".json")).keySet();
        return StructureResources.merge(registry.keySet(), files, namespace);
    }

    /** 列出一个命名空间里的裸模板（structures/*.nbt）。 */
    public static List<Identifier> listTemplates(MinecraftServer server, String namespace) {
        StructureTemplateManager manager = server.getStructureManager();
        return manager.listTemplates()
                .filter(id -> namespace == null || namespace.isBlank()
                        || id.getNamespace().equals(namespace))
                .sorted(Comparator.comparing(Identifier::toString))
                .toList();
    }

    /**
     * 整体抓取一个 worldgen 结构：先展开，再把所有部件合成到一个坐标空间里读回来。
     *
     * <p>直接生成在原点所在的区块里，部件坐标就是世界绝对坐标，读回时用结构真实包围盒。
     * 所有部件统一走原版 {@code StructurePiece.postProcess}：拼图件用自己那份模板/处理器，
     * 矿洞、要塞这类自己画方块，因此不再只认拼图结构。
     */
    private static StructureStart tryGenerate(MinecraftServer server, Holder<Structure> holder,
                                              net.minecraft.world.level.chunk.ChunkGenerator generator,
                                              RandomState randomState, StructureTemplateManager manager,
                                              ServerLevel level, ChunkPos chunkPos,
                                              net.minecraft.world.level.biome.BiomeSource biomeSource) {
        try {
            return holder.value().generate(holder, level.dimension(), server.registryAccess(),
                    generator, biomeSource, randomState, manager, level.getSeed(), chunkPos, 0, level,
                    (Holder<Biome> b) -> true);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("结构展开尝试失败: {}", t.toString());
            return null;
        }
    }

    /** 在指定结构维度先直接展开，再尝试结构群系与原版群系兜底（不做跨区块搜索）。 */
    private static StructureStart expand(MinecraftServer server, Holder<Structure> holder,
                                         net.minecraft.world.level.chunk.ChunkGenerator generator,
                                         RandomState randomState, StructureTemplateManager manager,
                                         ServerLevel level, ChunkPos chunkPos) {
        StructureStart start = tryGenerate(server, holder, generator, randomState, manager, level,
                chunkPos, generator.getBiomeSource());
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            start = retryGeneration(server, holder, generator, randomState, manager, level, chunkPos, false);
        }
        return start;
    }

    /**
     * 换群系重试展开：先按结构自己声明的群系（模组群系也在里面，不限于原版），
     * 再兜底一批常见原版群系。命中第一个能出部件的就返回。
     */
    private static StructureStart retryGeneration(MinecraftServer server, Holder<Structure> holder,
                                                  net.minecraft.world.level.chunk.ChunkGenerator generator,
                                                  RandomState randomState,
                                                  StructureTemplateManager manager, ServerLevel level,
                                                  ChunkPos chunkPos) {
        return retryGeneration(server, holder, generator, randomState, manager, level, chunkPos, true);
    }

    private static StructureStart retryGeneration(MinecraftServer server, Holder<Structure> holder,
                                                  net.minecraft.world.level.chunk.ChunkGenerator generator,
                                                  RandomState randomState,
                                                  StructureTemplateManager manager, ServerLevel level,
                                                  ChunkPos chunkPos, boolean search) {
        int tries = 0;
        for (Holder<Biome> biome : holder.value().biomes()) {
            if (++tries > MAX_BIOME_TRIES) {
                break;
            }
            StructureStart retry = tryGenerate(server, holder, generator, randomState, manager,
                    level, chunkPos, new FixedBiomeSource(biome));
            if (retry != null && retry.isValid() && !retry.getPieces().isEmpty()) {
                return retry;
            }
        }
        for (String name : FALLBACK_BIOMES) {
            Holder<Biome> biome = server.registryAccess().lookupOrThrow(Registries.BIOME)
                    .get(Identifier.fromNamespaceAndPath("minecraft", name)).orElse(null);
            if (biome == null) {
                continue;
            }
            StructureStart retry = tryGenerate(server, holder, generator, randomState, manager,
                    level, chunkPos, new FixedBiomeSource(biome));
            if (retry != null && retry.isValid() && !retry.getPieces().isEmpty()) {
                return retry;
            }
        }
        return search ? searchNearbyChunks(server, holder, generator, randomState, manager, level, chunkPos) : null;
    }

    /**
     * 通用兜底：自带特殊候选区块规则的模组结构不在原点区块展开；
     * 从原点附近逐圈搜索区块，直接调用结构自己的生成逻辑判断。
     */
    private static StructureStart searchNearbyChunks(MinecraftServer server, Holder<Structure> holder,
                                                     net.minecraft.world.level.chunk.ChunkGenerator generator,
                                                     RandomState randomState, StructureTemplateManager manager,
                                                     ServerLevel level, ChunkPos around) {
        List<Holder<Biome>> holders = new ArrayList<>();
        int tries = 0;
        for (Holder<Biome> biome : holder.value().biomes()) {
            if (++tries > MAX_BIOME_TRIES) {
                break;
            }
            holders.add(biome);
        }
        for (String name : FALLBACK_BIOMES) {
            Holder<Biome> biome = server.registryAccess().lookupOrThrow(Registries.BIOME)
                    .get(Identifier.fromNamespaceAndPath("minecraft", name)).orElse(null);
            if (biome != null) {
                holders.add(biome);
            }
        }
        if (holders.isEmpty()) {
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
                    ChunkPos candidate = new ChunkPos(around.x() + dx, around.z() + dz);
                    for (Holder<Biome> biome : holders) {
                        StructureStart start = tryGenerate(server, holder, generator, randomState, manager,
                                level, candidate, new FixedBiomeSource(biome));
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

    /** 固定群系来源：骗过那些自己查群系的结构。 */
    private static final class FixedBiomeSource extends net.minecraft.world.level.biome.BiomeSource {
        private final Holder<Biome> biome;

        FixedBiomeSource(Holder<Biome> biome) {
            this.biome = biome;
        }

        @Override
        protected com.mojang.serialization.MapCodec<? extends net.minecraft.world.level.biome.BiomeSource> codec() {
            throw new UnsupportedOperationException();
        }

        @Override
        protected java.util.stream.Stream<Holder<Biome>> collectPossibleBiomes() {
            return java.util.stream.Stream.of(biome);
        }

        @Override
        public Holder<Biome> getNoiseBiome(int x, int y, int z,
                                           net.minecraft.world.level.biome.Climate.Sampler sampler) {
            return biome;
        }

        @Override
        public java.util.Set<Holder<Biome>> getBiomesWithin(int x, int y, int z, int radius,
                                                            net.minecraft.world.level.biome.Climate.Sampler sampler) {
            return java.util.Set.of(biome);
        }
    }

    public static StructureData captureStructure(MinecraftServer server, Identifier id) {
        Registry<Structure> registry = server.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        Holder<Structure> structure = registry.get(id).orElse(null);
        if (structure == null) {
            return StructureResources.previewUnregistered(server.getResourceManager(),
                    server.getStructureManager()::get, id,
                    server.registryAccess().lookupOrThrow(Registries.BLOCK));
        }
        try {
            var data = generate(server, id, structure);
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

    private static StructureData generate(MinecraftServer server, Identifier id, Holder<Structure> structure) {
        ServerLevel level = voidLevel(server);
        StructureTemplateManager manager = server.getStructureManager();

        ChunkPos chunkPos = new ChunkPos(ORIGIN_X >> 4, ORIGIN_Z >> 4);
        try {
            var nativeGeneration = StructureGeneration.find(server, structure, id, chunkPos);
            if (nativeGeneration != null) {
                return placeStructure(id, nativeGeneration.start(), level, nativeGeneration.generator(), nativeGeneration);
            }
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.warn("结构 {} 原维度预览失败，尝试通用生成环境", id, failure);
        }
        RandomState randomState = level.getChunkSource().randomState();
        var generator = level.getChunkSource().getGenerator();
        var placementGenerator = generator;
        StructureGeneration generation = null;
        StructureStart start = null;
        // 1) 优先真实地形：借用模组自带的噪声主世界维度生成器展开，独立于玩家存档是超平坦
        // 还是其他世界类型。只取 generator/randomState 做纯计算，高度访问器仍用临时维度，
        // 不读取也不写入地形维度中的方块，因此不会被上次导出残留内容影响。
        ServerLevel terrain = server.getLevel(TERRAIN_KEY);
        if (terrain != null) {
            RandomState terrainRandom = terrain.getChunkSource().randomState();
            var terrainGenerator = terrain.getChunkSource().getGenerator();
            start = expand(server, structure, terrainGenerator, terrainRandom, manager, level, chunkPos);
            placementGenerator = terrainGenerator;
            // 换群系不会改变高度差。原点未展开时先在有起伏的地形上找，再退到平地。
            if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
                var env = new StructureGeneration.Environment(server.registryAccess(), manager,
                        terrain.dimension().identifier(), terrain.getSeed(),
                        net.minecraft.world.level.LevelHeightAccessor.create(terrain.getMinY(), terrain.getHeight()));
                var nearby = StructureGeneration.findNearbyTerrain(env, structure, terrainGenerator, terrainRandom, chunkPos);
                if (nearby != null) {
                    // NONE 表示不调整噪声地形，但部件仍可能需要按真实地面铺路、挖洞。
                    try {
                        ExporterLog.LOG.info("结构 {} 在辅助地形区块 {} 展开，搜索方式 {}，部件 {}",
                                id, nearby.start().getChunkPos(), nearby.terrainSearch(chunkPos), nearby.start().getPieces().size());
                        return placeStructure(id, nearby.start(), level, terrainGenerator, nearby);
                    } catch (RuntimeException | LinkageError failure) {
                        ExporterLog.LOG.warn("结构 {} 附近地形放置失败，继续尝试平台", id, failure);
                    }
                }
            }
            // 原点和附近命中都需要实际地面。NONE 只表示结构不要求改变地形噪声。
            if (start != null && start.isValid() && !start.getPieces().isEmpty()) {
                generation = new StructureGeneration(start, terrainGenerator, terrainRandom,
                        terrain.dimension().identifier(), terrain.getSeed(), false);
            }
        }
        // 2) 原结构维度薄平台
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            start = expand(server, structure, generator, randomState, manager, level, chunkPos);
            placementGenerator = generator;
        }
        // 3) 实心地下兜底：顶层地表高度与普通结构维度完全一致
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            ServerLevel solid = server.getLevel(SOLID_KEY);
            if (solid != null) {
                RandomState solidRandom = solid.getChunkSource().randomState();
                var solidGenerator = solid.getChunkSource().getGenerator();
                start = expand(server, structure, solidGenerator, solidRandom, manager, level, chunkPos);
                placementGenerator = solidGenerator;
            }
        }
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            start = searchNearbyChunks(server, structure, generator, randomState, manager, level, chunkPos);
            placementGenerator = generator;
        }
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            throw new IllegalStateException("结构没有展开出任何部件：" + id);
        }
        try {
            return placeStructure(id, start, level, placementGenerator, generation);
        } catch (RuntimeException failure) {
            try {
                StructureData snapshot = TemplateSnapshot.pieces(id, start.getPieces(), manager,
                        server.registryAccess().lookupOrThrow(Registries.BLOCK));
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

    private static StructureData placeStructure(Identifier id, StructureStart start, ServerLevel level,
                                                net.minecraft.world.level.chunk.ChunkGenerator generator,
                                                StructureGeneration context) {
        StructureData original = placeOnce(id, start, level, generator, context);
        // 只在正常放置、同布局重放和标记解析都结束后，才考虑重新展开。
        if (context == null || context.fixedBiome() || original.generation == null
                || !original.generation.has("possiblyIncomplete")
                || !suspicious(start.getBoundingBox(), original.nonAirCount)) return original;
        try {
            var server = level.getServer();
            var source = server.getLevel(ResourceKey.create(Registries.DIMENSION, context.dimension()));
            if (source == null) return original;
            var env = new StructureGeneration.Environment(server.registryAccess(), server.getStructureManager(),
                    context.dimension(), context.seed(), net.minecraft.world.level.LevelHeightAccessor.create(
                    source.getMinY(), source.getHeight()));
            return context.retrySparse(env, original, candidate ->
                    placeOnce(id, candidate.start(), level, candidate.generator(), candidate));
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.warn("结构 {} 指定群系复查失败，保留首次放置结果", id, failure);
            return original;
        }
    }

    private static StructureData placeOnce(Identifier id, StructureStart start, ServerLevel level,
                                           net.minecraft.world.level.chunk.ChunkGenerator generator,
                                           StructureGeneration context) {
        // 兜底搜索可能在别的区块展开，放置阶段必须使用结构实际所在的区块
        ChunkPos chunkPos = start.getChunkPos();

        BoundingBox raw = start.getBoundingBox();
        // 生成时上下展开可能越界，越界部分直接裁掉
        int minY = Math.max(raw.minY(), level.getMinY() + 1);
        int maxY = Math.min(raw.maxY(), level.getMaxY());
        if (maxY < minY) {
            throw new IllegalStateException("结构完全在世界高度之外：" + id
                    + "（包围盒 y " + raw.minY() + "~" + raw.maxY() + "，世界 "
                    + level.getMinY() + "~" + level.getMaxY() + "）");
        }
        BoundingBox box = new BoundingBox(raw.minX(), minY, raw.minZ(), raw.maxX(), maxY, raw.maxZ());
        // 跨上百区块的超大结构整座体积会爆掉内存预算。以前直接抛异常，调用方便退回
        // 通用生成环境重新展开出另一套布局，丢掉原维度的真实地形和地下部分。
        // 改为按部件密度聚焦到预算内的窗口，保留原维度生成环境继续走地形重建。
        boolean focused = (long) box.getXSpan() * box.getYSpan() * box.getZSpan() > MAX_STRUCTURE_VOLUME;
        if (focused) {
            var parts = new java.util.ArrayList<BoundingBox>(start.getPieces().size());
            for (var piece : start.getPieces()) parts.add(piece.getBoundingBox());
            var window = StructureBounds.focusWindow(box, MAX_VOLUME, parts);
            if (window == null) {
                throw new IllegalStateException("结构过大且无法聚焦（" + box.getXSpan() + "x"
                        + box.getYSpan() + "x" + box.getZSpan() + "），跳过");
            }
            box = window;
        }
        // 放置区域要留余量：沙漠神殿、女巫小屋这类部件会在 postProcess 里
        // 按地表低点重新定位自己，贴出来的方块会超出结构包围盒。
        BoundingBox placeBox = new BoundingBox(
                box.minX() - PAD_XZ,
                Math.max(box.minY() - PAD_Y, level.getMinY()),
                box.minZ() - PAD_XZ,
                box.maxX() + PAD_XZ,
                Math.min(box.maxY() + PAD_Y, level.getMaxY()),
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

        StructureTerrain terrain = null;
        ServerLevel source = context != null && StructureTerrain.usesRegion(generator)
                ? level.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, context.dimension())) : null;
        long terrainLimit = source == null ? 5_000_000 : 12_000_000;
        var candidate = context == null ? null : StructureBounds.terrainWindow(box, placeBox, terrainLimit);
        if (candidate != null) {
            try {
                candidate = StructureBounds.measure(context, box, candidate, level, terrainLimit);
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.debug("结构 {} 测高失败，沿用原窗口", id, failure);
            }
            try {
                terrain = StructureTerrain.generate(level.registryAccess(), context, candidate, level, source);
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.warn("结构 {} 的地形无法重建，保留原维度布局", id, failure);
            }
        }
        // 清理范围不因地形预算而缩小。平台重试仍拥有完整的水平余量。
        BlockPos origin = new BlockPos(placeBox.minX(), placeBox.minY(), placeBox.minZ());
        int px = placeBox.getXSpan(), pz = placeBox.getZSpan();
        int floor = context == null ? PLATFORM_Y : Math.clamp(generator.getSeaLevel() - 3, level.getMinY(), level.getMaxY() - 3);
        var platformBox = StructureBounds.platformWindow(placeBox, level, floor);
        List<Entity> placedEntities = new ArrayList<>();
        int placed = 0;
        int failed = 0;
        StructureData data = null;
        try (var registration = new PreviewStructureIndex()) {
            registration.install(level, start, box);
            StructureManager structureManager = level.structureManager();
            // 原地形放置成功时先和同布局兜底核对。无有效结果时再逐级重试。
            // 0 = 原版 placeInChunk（轴心取首个部件包围盒中心）
            // 1 = 逐部件 postProcess，轴心取该部件自己的包围盒中心
            // 2 = 逐部件 postProcess，轴心取原点
            // 3 = 模板件按原版处理器直贴，仅适用于全部由模板件构成的结构
            // 过大的窗口无法安装整片地形。先按需查询原地形，失败或空结果再走原平台路径。
            var backgroundHeight = context != null && candidate == null && !focused
                    ? StructureTerrain.terrainHeight(generator, source) : null;
            for (int pass = backgroundHeight == null ? 0 : -1; pass < 4 && data == null; pass++) {
                int strategy = Math.max(0, pass);
                boolean lazyTerrain = pass < 0;
                if (strategy == 3 && !start.getPieces().stream().allMatch(TemplateStructurePiece.class::isInstance)) break;
                resetWorkspace(level, origin, px, pz);
                boolean withTerrain = terrain != null && strategy == 0;
                List<BlockPos> footholds = withTerrain || lazyTerrain ? List.of() : layPlatform(level, placeBox, start, floor);
                var bounds = withTerrain ? candidate : platformBox;
                if (withTerrain) terrain.install(level);
                discard(placedEntities);
                placedEntities.clear();
                try {
                    var backdrop = lazyTerrain ? new StructureBackdrop(level.registryAccess(), context, backgroundHeight, level, source) : null;
                    placed = strategy == 0 && context != null
                            ? placeChunks(context, level, bounds, source, withTerrain ? terrain : null, backdrop)
                            : placeAll(strategy, start, level, structureManager, generator, bounds, chunkPos);
                } catch (Throwable t) {
                    failed++;
                    placed = 0;
                    ExporterLog.LOG.warn("结构放置失败 {}（方式 {}）: {}", id, strategy, t.toString());
                }
                removeFootholds(level, footholds);
                if (placed == 0) continue;
                boolean clipped = false;
                if (!withTerrain) {
                    var written = scanHeight(level, placeBox);
                    if (written == null) continue;
                    clipped = StructureBounds.area(written) * written.getYSpan() > MAX_STRUCTURE_VOLUME;
                    bounds = clipped ? placeBox : StructureBounds.readWindow(written, placeBox, level);
                }
                var min = new BlockPos(bounds.minX(), bounds.minY(), bounds.minZ());
                var attempt = new StructureData(id, bounds.getXSpan(), bounds.getYSpan(), bounds.getZSpan());
                readRegion(level, min, attempt.sizeX, attempt.sizeY, attempt.sizeZ, attempt, placedEntities);
                attempt.tintOrigin = min;
                StructureComparison comparison = null;
                boolean replayed = false;
                if (withTerrain) {
                    StructureData reference = comparisonSource(level, context, bounds, attempt, floor, placedEntities);
                    if (reference != null) comparison = new StructureComparison(attempt, reference);
                    terrain.retainStructure(attempt, start.getStructure().terrainAdaptation(), comparison);
                    if (comparison != null && suspicious(box, attempt.nonAirCount) && comparison.preferReplay(attempt)) {
                        attempt = reference;
                        replayed = true;
                        ExporterLog.LOG.warn("结构 {} 原地形放置近乎为空，改用同布局完整的逐件放置", id);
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
                        if (TERRAIN_KEY.identifier().equals(context.dimension())) {
                            data.generation.addProperty("terrainSearch", context.terrainSearch(new ChunkPos(ORIGIN_X >> 4, ORIGIN_Z >> 4)));
                        }
                    }
                    if (clipped) data.generation.addProperty("possiblyIncomplete", true);
                    // 超大结构按预算聚焦过水平范围，明确标注以免把局部当成整座建筑。
                    if (focused) data.generation.addProperty("focusedWindow", true);
                    if (data.tintOrigin.getY() < placeBox.minY() || data.tintOrigin.getY()+data.sizeY-1 > placeBox.maxY()) {
                        data.generation.addProperty("expandedHeight", true);
                    }
                    if (withTerrain && StructureBounds.area(bounds) < StructureBounds.area(placeBox)) {
                        data.generation.addProperty("reducedTerrainMargin", true);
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
            if (placed < start.getPieces().size()) data.generation.addProperty("partialPlacement", true);
            int gap = StructureGeneration.gap(start);
            if (gap > StructureGeneration.GAP_LIMIT) data.generation.addProperty("pieceGap", gap);
            if (gap > StructureGeneration.GAP_LIMIT || suspicious(box, data.nonAirCount) || placed < start.getPieces().size()
                    || raw.minY() < minY || raw.maxY() > maxY || focused) {
                data.generation.addProperty("possiblyIncomplete", true);
                ExporterLog.LOG.warn("结构 {} 可能不完整，范围 {}x{}x{}，实际 {} 格，部件调用 {}/{}",
                        id, sx, sy, sz, data.nonAirCount, placed, start.getPieces().size());
            }
        } finally {
            discard(placedEntities);
            resetWorkspace(level, origin, px, pz);
        }
        ExporterLog.LOG.info("结构 {} 放置调用 {}/{}，失败尝试 {}，读回 {} 格，生成环境 {}",
                id, placed, start.getPieces().size(), failed, data.nonAirCount, data.generation);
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
            var marker = single.getTemplateLocation();
            if (marker == null || !DeferredMarker.matches(id.getNamespace(), id.getPath(),
                    marker.getNamespace(), marker.getPath())) return captured;
            var loaded = server.getStructureManager().get(id);
            if (loaded.isEmpty()) {
                ExporterLog.LOG.debug("结构 {} 缺少同名主体模板，保留抓取结果", id);
                return captured;
            }
            var template = loaded.get();
            var body = directTemplate(id, template, server.registryAccess().lookupOrThrow(Registries.BLOCK), "deferredMarker");
            if (body.nonAirCount <= captured.nonAirCount) {
                ExporterLog.LOG.debug("结构 {} 的主体模板为空或过小，保留抓取结果", id);
                return captured;
            }
            body.templateSource.addProperty("template", id.toString());
            body.templateSource.addProperty("marker", marker.toString());
            body.templateSource.addProperty("markerBlock", net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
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
        var start = context.start();
        try {
            var reference = TemplateSnapshot.pieces(actual.id, start.getPieces(), level.getServer().getStructureManager(),
                    level.registryAccess().lookupOrThrow(Registries.BLOCK), true);
            if (reference != null) return reference;
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构 {} 模板比对不可用，尝试逐件放置", actual.id, failure);
        }
        // 纯代码部件没有 NBT 模板。隔离会在 postProcess 中改位置或置位的部件，不能重用原起点。
        try {
            var codec = StructurePieceSerializationContext.fromLevel(level);
            var pos = start.getChunkPos();
            var copy = StructureStart.loadStaticStart(codec, start.createTag(codec, pos), context.seed());
            if (!sameLayout(start, copy)) return null;
            discard(entities);
            entities.clear();
            resetWorkspace(level, actual.tintOrigin, actual.sizeX, actual.sizeZ);
            var footholds = layPlatform(level, box, copy, floor);
            var region = StructureRegion.features(level, level, context.biomes(), pos, box, null, null);
            int placed = placeAll(1, copy, region, level.structureManager(), context.generator(), box, pos);
            removeFootholds(level, footholds);
            if (placed != copy.getPieces().size() || !sameLayout(start, copy)) return null;
            var replay = new StructureData(actual.id, actual.sizeX, actual.sizeY, actual.sizeZ);
            replay.tintOrigin = actual.tintOrigin;
            readRegion(level, replay.tintOrigin, replay.sizeX, replay.sizeY, replay.sizeZ, replay, entities);
            return replay.nonAirCount == 0 ? null : replay;
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构 {} 无法重放同一布局，保留原地形放置", actual.id, failure);
            return null;
        }
    }

    static boolean sameLayout(StructureStart original, StructureStart copy) {
        if (copy == null || !copy.isValid() || copy.getStructure() != original.getStructure()
                || !copy.getChunkPos().equals(original.getChunkPos())
                || copy.getPieces().size() != original.getPieces().size()) return false;
        for (int i = 0; i < original.getPieces().size(); i++) {
            var a = original.getPieces().get(i);
            var b = copy.getPieces().get(i);
            if (a.getClass() != b.getClass() || a.getOrientation() != b.getOrientation()
                    || !a.getBoundingBox().equals(b.getBoundingBox())) return false;
        }
        return true;
    }

    /** 和游戏装饰阶段一样，以每个区块的种子和裁剪区域调用结构。 */
    private static int placeChunks(StructureGeneration context, ServerLevel level, BoundingBox bounds,
                                   ServerLevel source, StructureTerrain terrain, StructureBackdrop backdrop) {
        var start = context.start();
        var structure = start.getStructure();
        int index = 0;
        for (var entry : level.registryAccess().lookupOrThrow(Registries.STRUCTURE)) {
            if (entry == structure) break;
            if (entry.step() == structure.step()) index++;
        }
        var random = new WorldgenRandom(new XoroshiroRandomSource(0L));
        var biomes = context.biomes();
        // 只调用裁剪窗口覆盖的区块。超大结构的包围盒可能横跨上百个区块，
        // 逐个调用既浪费又会在窗口外重复触发部件的装饰种子。
        for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
            for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) {
                var pos = new ChunkPos(x, z);
                var clip = new BoundingBox(Math.max(bounds.minX(), pos.getMinBlockX()), bounds.minY(),
                        Math.max(bounds.minZ(), pos.getMinBlockZ()), Math.min(bounds.maxX(), pos.getMaxBlockX()),
                        bounds.maxY(), Math.min(bounds.maxZ(), pos.getMaxBlockZ()));
                long seed = random.setDecorationSeed(context.seed(), pos.getMinBlockX(), pos.getMinBlockZ());
                random.setFeatureSeed(seed, index, structure.step().ordinal());
                var region = source == null && terrain == null && backdrop == null ? level : StructureRegion.features(level,
                        source == null ? level : source, biomes, pos, bounds, terrain, backdrop);
                start.placeInChunk(region, level.structureManager(), context.generator(), random, clip, pos);
            }
        }
        if (backdrop != null) {
            backdrop.retainWalls(bounds, (pos, state) -> {
                if (level.getBlockState(pos).isAir()) {
                    level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            });
        }
        return (int) start.getPieces().stream().filter(p -> p.getBoundingBox().intersects(bounds)).count();
    }

    /** 按指定方式把结构部件写进世界，返回部件数量。 */
    private static int placeAll(int strategy, StructureStart start, WorldGenLevel level,
                                StructureManager structureManager,
                                net.minecraft.world.level.chunk.ChunkGenerator generator,
                                BoundingBox box, ChunkPos chunkPos) {
        if (strategy == 0) {
            start.placeInChunk(level, structureManager, generator, RandomSource.create(1234L), box, chunkPos);
            return start.getPieces().size();
        }
        int count = 0;
        if (strategy == 3) {
            // 模板件兜底：直接拿它自己那份模板贴，轴心取模板位置、不裁剪。
            // 原版那套「轴心 + 裁剪盒」对单模板结构经常把方块全裁掉。
            for (StructurePiece piece : start.getPieces()) {
                if (!(piece instanceof TemplateStructurePiece part)) continue;
                try {
                    StructureTemplate template = part.template();
                    BlockPos position = part.templatePosition();
                    StructurePlaceSettings settings = part.placeSettings().copy().setBoundingBox(null);
                    if (template.placeInWorld(level, position, position, settings, RandomSource.create(1234L), 2)) count++;
                } catch (Throwable t) {
                    ExporterLog.LOG.debug("模板直贴失败: {}", t.toString());
                }
            }
            return count;
        }
        for (StructurePiece piece : start.getPieces()) {
            RandomSource random = RandomSource.create(1234L + piece.getGenDepth());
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
            for (StructurePiece piece : start.getPieces()) {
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
        for (StructurePiece piece : start.getPieces()) {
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
        requireWorkspace(level);
        var written = new StructureBounds.Written(area);
        for (int cx = area.minX() >> 4; cx <= area.maxX() >> 4; cx++) {
            for (int cz = area.minZ() >> 4; cz <= area.maxZ() >> 4; cz++) {
                var sections = level.getChunk(cx, cz).getSections();
                for (int i = 0; i < sections.length; i++) {
                    written.include(sections[i], cx << 4, level.getSectionYFromSectionIndex(i) << 4, cz << 4);
                }
            }
        }
        return written.result();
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
        dst.states.addAll(src.states);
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
    private static StructureData fallbackTemplate(MinecraftServer server, Holder<Structure> holder, Identifier id) {
        StructureTemplateManager manager = server.getStructureManager();
        var lookup = server.registryAccess().lookupOrThrow(Registries.BLOCK);
        var sameName = manager.get(id);
        if (sameName.isPresent()) {
            try {
                return MissingTemplateBlocks.annotate(server.getResourceManager(), id,
                        directTemplate(id, sameName.get(), lookup, "sameName"));
            } catch (RuntimeException e) {
                ExporterLog.LOG.debug("同名模板不可用 {}", id, e);
            }
        }
        var pool = startPool(server, holder.value());
        if (pool == null) return null;
        var definition = StructureResources.definition(server.getResourceManager(), id);
        for (var entry : pool.getTemplates()) {
            var element = entry.getFirst();
            try {
                List<TemplateSnapshot.Part> parts = new ArrayList<>();
                int missing = TemplateSnapshot.collect(parts, manager, element, BlockPos.ZERO, Rotation.NONE);
                if (parts.isEmpty()) continue;
                StructureData data = parts.size() == 1
                        ? TemplateAssembly.preview(server.getResourceManager(), manager::get, id, parts.getFirst(),
                                definition, lookup, "startPool")
                        : TemplateSnapshot.compose(id, parts, lookup, "startPool");
                data.templateSource.addProperty("unresolvedPieces", missing);
                if (element instanceof SinglePoolElement single) {
                    data.templateSource.addProperty("template", single.getTemplateLocation().toString());
                }
                return data;
            } catch (RuntimeException e) {
                ExporterLog.LOG.debug("结构 {} 起始模板读取失败", id, e);
            }
        }
        return null;
    }

    private static StructureTemplatePool startPool(MinecraftServer server, Structure structure) {
        if (structure instanceof JigsawStructure jigsaw) return jigsaw.getStartPool().value();
        // 自定义结构通过注册的编解码器读取声明的起始池，不猜测私有字段。
        var ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        if (Structure.DIRECT_CODEC.encodeStart(ops, structure).result().orElse(null) instanceof CompoundTag tag) {
            for (String key : List.of("start_pool", "startPool", "pool")) {
                if (!tag.contains(key)) continue;
                var pool = StructureTemplatePool.CODEC.parse(ops, tag.get(key)).result();
                if (pool.isPresent()) return pool.get().value();
            }
        }
        return null;
    }

    private static StructureData directTemplate(Identifier id, StructureTemplate template,
                                                net.minecraft.core.HolderLookup<Block> lookup, String mode) {
        BlockPos origin = new BlockPos(ORIGIN_X, ORIGIN_Y, ORIGIN_Z);
        var part = TemplateSnapshot.read(template, origin, new StructurePlaceSettings(), false);
        return TemplateSnapshot.compose(id, List.of(part), lookup, mode);
    }

    public static StructureData captureTemplate(MinecraftServer server, Identifier id) {
        StructureTemplateManager manager = server.getStructureManager();
        Optional<StructureTemplate> optional = manager.get(id);
        if (optional.isEmpty()) {
            throw new IllegalStateException("结构模板不存在：" + id);
        }
        StructureTemplate template = optional.get();
        try {
            return MissingTemplateBlocks.annotate(server.getResourceManager(), id,
                    directTemplate(id, template, server.registryAccess().lookupOrThrow(Registries.BLOCK), "template"));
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
            if (!template.placeInWorld(level, origin, origin, settings, RandomSource.create(1234L),
                    Block.UPDATE_CLIENTS)) throw new IllegalStateException("模板放置失败：" + id);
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
    public static StructureData captureRegion(ServerLevel level, Identifier id,
                                              BlockPos origin, int sx, int sy, int sz) {
        return captureRegion(level, id, origin, sx, sy, sz, true);
    }

    /** @param includeEntities 是否把选区内的非玩家实体一并记入导出数据 */
    public static StructureData captureRegion(ServerLevel level, Identifier id,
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
        DimensionSky.attach(data, level.dimension().identifier(), level.dimensionType(),
                level.getBiome(origin.offset(sx / 2, sy / 2, sz / 2)));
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
     *               世界生成可能跳过邻居更新，荆棘/力场/栅栏等会停在未连接状态。
     *               临时维度的结构放置只复查连接件，避免让依赖环境的其它方块脱落。
     */
    static void readRegion(ServerLevel level, BlockPos origin, int sx, int sy, int sz,
                           StructureData data, List<Entity> placedEntities,
                           boolean includeEntities, boolean settle) {
        boolean generated = level.dimension().equals(VOID_KEY);
        var neighborView = settle || generated ? NeighborStates.readOnly(level) : null;
        java.util.Map<BlockState, Integer> palette = new java.util.IdentityHashMap<>();
        // 按区块区段读取：空区段整段跳过，超大结构在大片空白处不再逐格查询世界。
        int x0 = origin.getX(), y0 = origin.getY(), z0 = origin.getZ();
        int x1 = x0 + sx - 1, y1 = y0 + sy - 1, z1 = z0 + sz - 1;
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
                var sections = level.getChunk(cx, cz).getSections();
                for (int si = 0; si < sections.length; si++) {
                    int baseY = level.getSectionYFromSectionIndex(si) << 4;
                    if (baseY + 15 < y0 || baseY > y1) continue;
                    var section = sections[si];
                    if (section.hasOnlyAir()) continue;
                    int xa = Math.max(x0, cx << 4), xb = Math.min(x1, (cx << 4) + 15);
                    int za = Math.max(z0, cz << 4), zb = Math.min(z1, (cz << 4) + 15);
                    int ya = Math.max(y0, baseY), yb = Math.min(y1, baseY + 15);
                    for (int y = ya; y <= yb; y++) {
                        int localY = y - y0;
                        for (int z = za; z <= zb; z++) {
                            int localZ = z - z0;
                            for (int x = xa; x <= xb; x++) {
                                BlockState state = section.getBlockState(x & 15, y & 15, z & 15);
                                if (StructureBounds.ignored(state)) {
                                    continue;
                                }
                                int localX = x - x0;
                                BlockPos pos = null;
                                if (generated && state.getBlock() instanceof net.minecraft.world.level.block.IronBarsBlock bars) {
                                    pos = new BlockPos(x, y, z);
                                    state = connectBars(level, pos, state, bars);
                                }
                                if (generated && !settle && NeighborStates.sixWay(state)) {
                                    pos = new BlockPos(x, y, z);
                                    try {
                                        var updated = NeighborStates.settle(neighborView, pos, state);
                                        if (updated.getBlock() == state.getBlock()) state = updated;
                                    } catch (RuntimeException | LinkageError ignored) {
                                        // 个别模组要求真实世界，保留原状态。
                                    }
                                }
                                if (settle) {
                                    if (pos == null) pos = new BlockPos(x, y, z);
                                    state = NeighborStates.settle(neighborView, pos, state);
                                    if (StructureBounds.ignored(state)) {
                                        continue;
                                    }
                                }
                                int stateIndex = palette.computeIfAbsent(state, s -> {
                                    data.states.add(s);
                                    return data.states.size() - 1;
                                });
                                int cell = data.index(localX, localY, localZ);
                                data.setCell(cell, stateIndex);
                                data.nonAirCount++;
                                if (state.hasBlockEntity()) {
                                    if (pos == null) pos = new BlockPos(x, y, z);
                                    BlockEntity blockEntity = level.getBlockEntity(pos);
                                    if (blockEntity != null) {
                                        try {
                                            data.blockEntities.put(cell,
                                                    blockEntity.saveWithFullMetadata(level.registryAccess()));
                                        } catch (Throwable t) {
                                            ExporterLog.LOG.debug("方块实体 NBT 读取失败 {}: {}", pos, t.toString());
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (includeEntities) readEntities(level, origin, sx, sy, sz, data, placedEntities);
    }

    static void readEntities(ServerLevel level, BlockPos origin, int sx, int sy, int sz,
                             StructureData data, List<Entity> placedEntities) {
        AABB box = new AABB(origin.getX(), origin.getY(), origin.getZ(),
                origin.getX() + sx, origin.getY() + sy, origin.getZ() + sz);
        for (Entity entity : level.getEntities((Entity) null, box,
                (Entity candidate) -> !(candidate instanceof Player)
                        && !(candidate instanceof ItemEntity))) {
            placedEntities.add(entity);
            Identifier type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            CompoundTag tag = new CompoundTag();
            try {
                TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING,
                        level.registryAccess());
                entity.saveWithoutId(output);
                tag = output.buildResult();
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
            throw new IllegalStateException("虚空维度不可用：" + VOID_KEY.identifier());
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
        for (var direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            var next = pos.relative(direction);
            var neighbor = level.getBlockState(next);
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
                    if (section.hasOnlyAir()) continue;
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
        discardInBox(level, new BlockPos(x0, level.getMinY(), z0), sx, level.getHeight(), sz);
    }
}
