package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSourceSettings;
import net.minecraft.world.level.biome.FuzzyOffsetConstantColumnBiomeZoomer;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.OverworldGeneratorSettings;
import net.minecraft.world.level.levelgen.OverworldLevelSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Random;
import java.util.Collections;
import java.util.stream.Collectors;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 只借用匹配维度的生成参数。展开不访问存档区块，放置仍在专用临时维度。
 *
 * <p>1.15.2 没有可枚举的结构注册表与 {@code Structure.generate}：结构按
 * {@link StructureFeature} + 群系 {@code validFeatureStarts} 配置，由
 * {@code StructureStartFactory.create(结构, chunkX, chunkZ, BoundingBox, 引用数, 种子)}
 * 构造后调 {@code generatePieces(生成器, 模板管理器, chunkX, chunkZ, 群系)} 展开。
 * 这里按已加载维度的真实群系源与群系有效性匹配候选维度，优先同命名空间维度；
 * 筛不出候选时退回固定群系生成器（沿用原有逻辑）。
 */
final class StructureGeneration {
    private final StructureStart start;
    private final ChunkGenerator<?> generator;
    private final ResourceLocation dimension;
    private final long seed;
    private final boolean fixedBiome;
    private ChunkPos searchPosition;
    private final LevelAccessor level;
    /** 展开时通过群系校验的群系，供放置阶段按该群系的装饰步与特征索引取随机种子。 */
    private final Biome biome;

    StructureGeneration(StructureStart start, ChunkGenerator<?> generator, ResourceLocation dimension,
                        long seed, boolean fixedBiome, LevelAccessor level, Biome biome) {
        this.start = start;
        this.generator = generator;
        this.dimension = dimension;
        this.seed = seed;
        this.fixedBiome = fixedBiome;
        this.level = level;
        this.biome = biome;
    }

    StructureStart start() {
        return start;
    }

    ChunkGenerator<?> generator() {
        return generator;
    }

    ResourceLocation dimension() {
        return dimension;
    }

    long seed() {
        return seed;
    }

    boolean fixedBiome() {
        return fixedBiome;
    }

    LevelAccessor level() {
        return level;
    }

    Biome biome() {
        return biome;
    }

    BiomeSource biomes() {
        return generator.getBiomeSource();
    }

    /** 展开所需环境：上下文维度、模板管理器、维度 ID 与种子。 */
    static final class Environment {
        final LevelAccessor level;
        final StructureManager templates;
        final ResourceLocation dimension;
        final long seed;

        Environment(LevelAccessor level, StructureManager templates, ResourceLocation dimension, long seed) {
            this.level = level;
            this.templates = templates;
            this.dimension = dimension;
            this.seed = seed;
        }
    }

    /**
     * 在服务端已加载的维度里找最匹配的生成环境：真实群系源能产出该结构合法的群系，
     * 排除辅助维度与固定群系镜像，优先同命名空间维度。匹配属于推断，结果记入 generation。
     */
    static StructureGeneration find(MinecraftServer server, StructureFeature<?> structure,
                                    ResourceLocation id, ChunkPos center) {
        List<ServerLevel> candidates = new ArrayList<ServerLevel>();
        Set<ResourceLocation> seen = new HashSet<ResourceLocation>();
        for (ServerLevel level : server.getAllLevels()) {
            if (Services.PLATFORM.isVoidLevel(level)) {
                continue;
            }
            DimensionType type = level.getDimension().getType();
            ResourceLocation dimension = DimensionType.getName(type);
            if (dimension == null || !seen.add(dimension)) {
                continue;
            }
            // 辅助维度（地形镜像等）与主世界只提供通用地形，不当作结构原生环境。
            if ("meowarchive".equals(dimension.getNamespace()) || type == DimensionType.OVERWORLD) {
                continue;
            }
            ChunkGenerator<?> generator = level.getChunkSource().getGenerator();
            BiomeSource source = generator.getBiomeSource();
            Set<Biome> possible;
            try {
                possible = source.getBiomesWithin(0, 0, 0, 512);
            } catch (Throwable failure) {
                possible = Collections.emptySet();
            }
            boolean intersects = false;
            boolean ownBiome = false;
            for (Biome biome : possible) {
                if (biome == null || !isValidStart(biome, structure)) {
                    continue;
                }
                intersects = true;
                ResourceLocation key = Registry.BIOME.getKey(biome);
                if (key != null && key.getNamespace().equals(dimension.getNamespace())) {
                    ownBiome = true;
                }
            }
            if (!intersects) {
                continue;
            }
            if (dimension.getNamespace().equals(id.getNamespace())
                    || type == DimensionType.NETHER || type == DimensionType.THE_END || ownBiome) {
                candidates.add(level);
            }
        }
        Collections.sort(candidates, new Comparator<ServerLevel>() {
            @Override
            public int compare(ServerLevel a, ServerLevel b) {
                boolean aOwn = dimensionName(a).getNamespace().equals(id.getNamespace());
                boolean bOwn = dimensionName(b).getNamespace().equals(id.getNamespace());
                if (aOwn != bOwn) {
                    return aOwn ? -1 : 1;
                }
                return dimensionName(a).toString().compareTo(dimensionName(b).toString());
            }
        });
        for (ServerLevel level : candidates) {
            try {
                ChunkGenerator<?> generator = level.getChunkSource().getGenerator();
                Environment environment = new Environment(level, level.getStructureManager(),
                        dimensionName(level), level.getSeed());
                StructureGeneration result = null;
                try {
                    result = findPlacement(environment, structure, generator, center);
                } catch (RuntimeException | LinkageError failure) {
                    ExporterLog.LOG.debug("结构 {} 按放置规则定位失败，改走群系采样：{}", id, failure.toString());
                }
                if (result == null) {
                    result = findIn(environment, structure, generator, center);
                }
                if (result != null) {
                    return result;
                }
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.warn("结构 {} 在 {} 展开失败，继续尝试其他环境", id,
                        dimensionName(level), failure);
            }
        }
        return null;
    }

    private static final int PLACEMENT_RADIUS = 128;
    private static final int PLACEMENT_PROBES = 16_384;
    private static final long PLACEMENT_SEARCH_NANOS = 400_000_000L;

    /**
     * 按本版放置规则在内存区块里查找真实起点：优先调用自定义生成器覆写的
     * {@code createStructures}，否则复现原版 {@code createStructures} 对目标结构的判定
     * （群系源可生成、群系在区块中点合法、{@code StructureFeature.isFeatureChunk}）。
     * 不读写存档区块，也不重抽起始池。
     */
    static StructureGeneration findPlacement(Environment environment, StructureFeature<?> structure,
                                             ChunkGenerator<?> generator, ChunkPos center) {
        if (environment == null || environment.level == null || structure == null
                || generator == null || center == null) {
            return null;
        }
        BiomeSource source = generator.getBiomeSource();
        try {
            if (!source.canGenerateStructure(structure)) {
                return null;
            }
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构 {} 的群系源不支持放置判定：{}", structure.getFeatureName(),
                    failure.toString());
            return null;
        }
        BiomeManager resolved = null;
        try {
            resolved = environment.level.getBiomeManager();
        } catch (RuntimeException | LinkageError unavailable) {
            // 离线代理环境没有群系管理器，用生成器群系源构造等价的缩放视图。
        }
        final BiomeManager biomeManager = resolved == null
                ? new BiomeManager(source, environment.seed, FuzzyOffsetConstantColumnBiomeZoomer.INSTANCE)
                : resolved;
        boolean custom = overridesCreateStructures(generator);
        Layouts layouts = new Layouts();
        Function<ChunkPos, StructureGeneration> at = p -> {
            try {
                Biome biome = biomeManager.getBiome(new BlockPos(p.getMinBlockX() + 9, 0,
                        p.getMinBlockZ() + 9));
                if (biome == null) return null;
                if (custom) {
                    StructureStart start = customStart(environment, generator, structure, p, biomeManager);
                    return start != null && start.isValid() && !start.getPieces().isEmpty()
                            ? new StructureGeneration(start, generator, environment.dimension,
                                    generator.getSeed(), false, environment.level, biome)
                            : null;
                }
                return isFeatureChunk(structure, generator, biomeManager, p, biome)
                        ? generate(environment, structure, generator, p, biome, false) : null;
            } catch (RuntimeException | LinkageError failure) {
                return null;
            }
        };
        Predicate<ChunkPos> eligible = p -> {
            try {
                return biomeManager.getBiome(new BlockPos(p.getMinBlockX() + 9, 0,
                        p.getMinBlockZ() + 9)) != null;
            } catch (RuntimeException failure) {
                return false;
            }
        };
        int probes = 0;
        long deadline = System.nanoTime() + PLACEMENT_SEARCH_NANOS;
        search:
        for (int r = 0; r <= PLACEMENT_RADIUS; r++) {
            for (int dx = -r; dx <= r; dx++) {
                int step = Math.abs(dx) == r ? 1 : 2 * r;
                for (int dz = -r; dz <= r; dz += step) {
                    if (probes >= PLACEMENT_PROBES) {
                        break search;
                    }
                    if ((probes & 63) == 0 && System.nanoTime() > deadline) {
                        break search;
                    }
                    probes++;
                    ChunkPos pos = new ChunkPos(center.x + dx, center.z + dz);
                    Biome biome;
                    try {
                        biome = biomeManager.getBiome(new BlockPos(pos.getMinBlockX() + 9, 0,
                                pos.getMinBlockZ() + 9));
                    } catch (RuntimeException failure) {
                        continue;
                    }
                    if (biome == null || (!custom && !isFeatureChunk(structure, generator, biomeManager, pos, biome))) {
                        continue;
                    }
                    StructureGeneration result = at.apply(pos);
                    if (result == null) continue;
                    if (layouts.accept(result)) return layouts.best;
                    if (layouts.count == 1 && axisOverlap(result.start)
                            && layouts.checkNearbyAxes(center, eligible, at)) {
                        return layouts.best;
                    }
                }
            }
        }
        return layouts.best;
    }

    // 只有部件投影之间空出超过八个区块才复查。按完整布局选择，不搬移、截断或拼接部件。
    static final int GAP_LIMIT = 128;

    static int gap(StructureStart start) {
        List<BoundingBox> boxes = new ArrayList<BoundingBox>();
        for (Object piece : start.getPieces()) {
            boxes.add(((net.minecraft.world.level.levelgen.structure.StructurePiece) piece).getBoundingBox());
        }
        return gap(boxes);
    }

    static int gap(List<BoundingBox> boxes) {
        ArrayList<BoundingBox> sorted = new ArrayList<BoundingBox>(boxes);
        int widest = 0;
        for (boolean x : new boolean[]{true, false}) {
            sorted.sort(Comparator.comparingInt(b -> x ? b.x0 : b.z0));
            int end = Integer.MIN_VALUE;
            for (BoundingBox box : sorted) {
                if (end != Integer.MIN_VALUE) widest = Math.max(widest, (x ? box.x0 : box.z0) - end - 1);
                end = Math.max(end, x ? box.x1 : box.z1);
            }
        }
        return widest;
    }

    // 1.15.2 的 StructureStart 没有 getChunkPos()，用包围盒中心所在区块近似起点。
    private static ChunkPos origin(StructureStart start) {
        BoundingBox bb = start.getBoundingBox();
        return new ChunkPos((bb.x0 + bb.x1) >> 5, (bb.z0 + bb.z1) >> 5);
    }

    // 若远离主体的部件恰好落在 X≈Z 上，可能有生成器将同一轴用作两个坐标。
    // 不改模组坐标，只优先复查两轴相近的合法起点。近似条件本身不能决定选用哪座建筑。
    private static boolean axisOverlap(StructureStart start) {
        ChunkPos origin = origin(start);
        if (Math.abs(origin.x - origin.z) <= 8) return false;
        for (Object piece : start.getPieces()) {
            BoundingBox box = ((net.minecraft.world.level.levelgen.structure.StructurePiece) piece).getBoundingBox();
            if (box.x0 > box.z1 + 16 || box.z0 > box.x1 + 16) continue;
            net.minecraft.core.Vec3i pos = box.getCenter();
            boolean alongX = Math.abs(pos.getX() - (origin.x << 4) + 8) > GAP_LIMIT;
            boolean alongZ = Math.abs(pos.getZ() - (origin.z << 4) + 8) > GAP_LIMIT;
            if (alongX != alongZ) return true;
        }
        return false;
    }

    private static final class Layouts {
        StructureGeneration best;
        int bestGap, minimumPieces, count;

        boolean accept(StructureGeneration result) {
            int pieces = result.start.getPieces().size();
            if (best == null) minimumPieces = Math.max(2, (pieces + 1) / 2);
            int distance = gap(result.start);
            if (best == null || (pieces >= minimumPieces && distance < bestGap)) {
                best = result;
                bestGap = distance;
            }
            count++;
            if (distance > GAP_LIMIT || count > 1) {
                ExporterLog.LOG.debug("结构起点复查 {}，{} 件，水平间隔 {}，当前选择 {}",
                        origin(result.start), pieces, distance, origin(best.start));
            }
            return bestGap == 0 || (count == 1 && bestGap <= GAP_LIMIT) || count >= 8;
        }

        boolean checkNearbyAxes(ChunkPos center, Predicate<ChunkPos> eligible,
                                Function<ChunkPos, StructureGeneration> at) {
            int probes = 0;
            int mid = (center.x + center.z) / 2;
            for (int i = 0; i <= 2048; i++) {
                int x = mid + (i % 2 == 0 ? i / 2 : -(i + 1) / 2);
                for (int z = x - 6; z <= x + 6; z++) {
                    ChunkPos pos = new ChunkPos(x, z);
                    if (!eligible.test(pos)) continue;
                    StructureGeneration result = at.apply(pos);
                    if (result != null && accept(result)) return true;
                    if (++probes >= 16) return false;
                }
            }
            return false;
        }
    }

    private static boolean overridesCreateStructures(ChunkGenerator<?> generator) {
        try {
            return generator.getClass().getMethod("createStructures", BiomeManager.class,
                    ChunkAccess.class, ChunkGenerator.class, StructureManager.class)
                    .getDeclaringClass() != ChunkGenerator.class;
        } catch (NoSuchMethodException | SecurityException missing) {
            return false;
        }
    }

    private static StructureStart customStart(Environment environment, ChunkGenerator<?> generator,
                                              StructureFeature<?> structure, ChunkPos pos,
                                              BiomeManager biomeManager) {
        try {
            ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY);
            generator.createBiomes(chunk);
            chunk.setStatus(ChunkStatus.BIOMES);
            generator.createStructures(biomeManager, chunk, generator, environment.templates);
            StructureStart start = chunk.getStartForFeature(structure.getFeatureName());
            return start != null && start.isValid() && !start.getPieces().isEmpty() ? start : null;
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构 {} 的自定义放置规则失败：{}", structure.getFeatureName(),
                    failure.toString());
            return null;
        }
    }

    private static boolean isFeatureChunk(StructureFeature<?> structure, ChunkGenerator<?> generator,
                                          BiomeManager biomeManager, ChunkPos pos, Biome biome) {
        try {
            return structure.isFeatureChunk(biomeManager, generator, new WorldgenRandom(),
                    pos.x, pos.z, biome);
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构 {} 的放置判定失败：{}", structure.getFeatureName(),
                    failure.toString());
            return false;
        }
    }

    private static ResourceLocation dimensionName(Level level) {
        ResourceLocation name = DimensionType.getName(level.getDimension().getType());
        return name == null ? new ResourceLocation("minecraft", "unknown") : name;
    }

    /**
     * 在给定真实生成器上按噪声群系筛候选区块并展开。需要固定群系时用同一群系源参数
     * 另建固定群系生成器（部分结构直接查生成器自身的群系设置）。
     */
    static StructureGeneration findIn(Environment environment, StructureFeature<?> structure,
                                      ChunkGenerator<?> generator, ChunkPos center) {
        BiomeSource source = generator.getBiomeSource();
        int attempts = 0;
        Layouts layouts = new Layouts();
        Function<ChunkPos, StructureGeneration> at = p -> {
            try {
                Biome biome = source.getNoiseBiome((p.x << 2) + 2, 0, (p.z << 2) + 2);
                return biome == null || !canStart(generator, biome, structure)
                        ? null : generate(environment, structure, generator, p, biome, false);
            } catch (RuntimeException | LinkageError failure) {
                return null;
            }
        };
        Predicate<ChunkPos> eligible = p -> {
            try {
                Biome biome = source.getNoiseBiome((p.x << 2) + 2, 0, (p.z << 2) + 2);
                return biome != null && canStart(generator, biome, structure);
            } catch (RuntimeException failure) {
                return false;
            }
        };
        for (int r = 0; r <= 10 && attempts < 8; r++) {
            for (int dx = -r; dx <= r && attempts < 8; dx++) {
                for (int dz = -r; dz <= r && attempts < 8; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
                        continue;
                    }
                    ChunkPos pos = new ChunkPos(center.x + dx * 8, center.z + dz * 8);
                    Biome biome;
                    try {
                        // 1.15.2 群系源按 quart 坐标取噪声群系。
                        biome = source.getNoiseBiome((pos.x << 2) + 2, 0, (pos.z << 2) + 2);
                    } catch (RuntimeException failure) {
                        continue;
                    }
                    if (biome == null || !canStart(generator, biome, structure)) {
                        continue;
                    }
                    attempts++;
                    StructureGeneration result = at.apply(pos);
                    if (result == null) continue;
                    if (layouts.accept(result)) return layouts.best;
                    if (layouts.count == 1 && axisOverlap(result.start)
                            && layouts.checkNearbyAxes(center, eligible, at)) {
                        return layouts.best;
                    }
                }
            }
        }
        if (layouts.best != null) return layouts.best;
        // 有些结构直接从生成器自己的群系源取群系。只替换独立参数时它们仍会拒绝生成，
        // 用匹配维度真实群系源的候选群系另建固定群系生成器再试。
        Set<Biome> possible;
        try {
            possible = source.getBiomesWithin(0, 0, 0, 512);
        } catch (Throwable failure) {
            possible = Collections.emptySet();
        }
        int tries = 0;
        for (ResourceLocation key : Registry.BIOME.keySet()) {
            Biome biome = Registry.BIOME.get(key);
            if (biome == null || !possible.contains(biome) || !isValidStart(biome, structure)) {
                continue;
            }
            if (++tries > 8) {
                break;
            }
            try {
                FixedBiomeSourceSettings settings = new FixedBiomeSourceSettings(null);
                settings.setBiome(biome);
                BiomeSource fixed = new FixedBiomeSource(settings);
                ChunkGenerator<?> fixedGenerator = new OverworldLevelSource(environment.level, fixed,
                        new OverworldGeneratorSettings());
                StructureGeneration result = generate(environment, structure, fixedGenerator, center, biome, true);
                if (result != null) {
                    return result;
                }
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.debug("固定群系展开失败 {}: {}", key, failure.toString());
            }
        }
        return null;
    }


    String terrainSearch(ChunkPos center) {

        ChunkPos pos = searchPosition;
        if (pos == null) return null;
        int radius = Math.max(Math.abs(pos.x - center.x), Math.abs(pos.z - center.z));
        return radius == 0 ? "origin" : radius <= 64 ? "nearby" : "distant";
    }

    static StructureGeneration findTerrain(MinecraftServer server, StructureFeature<?> structure, ServerLevel level, ChunkPos center) {
        ChunkGenerator<?> generator = level.getChunkSource().getGenerator();
        Environment env = new Environment(level, level.getStructureManager(), dimensionName(level), level.getSeed());
        net.minecraft.world.level.biome.BiomeSource source = generator.getBiomeSource();
        Random random = new Random(level.getSeed());
        HashSet<ChunkPos> visited = new HashSet<ChunkPos>();
        long begin = System.nanoTime();
        boolean filter = false;
        for (int r = 0; r <= 64; r++) {
            for (int dx = -r; dx <= r; dx++) {
                int step = Math.abs(dx) == r ? 1 : 2 * r;
                for (int dz = -r; dz <= r; dz += step) {
                    long now = System.nanoTime();
                    if (!filter && (r > 8 || now - begin >= 1_200_000_000L)) {
                        filter = true;
                        begin = now;
                    }
                    if (filter && now - begin >= 2_400_000_000L) break;
                    ChunkPos pos = new ChunkPos(center.x + dx, center.z + dz);
                    try {
                        Biome biome = source.getNoiseBiome((pos.x << 2) + 2, 0, (pos.z << 2) + 2);
                        if (biome == null || (filter && !(canStart(generator, biome, structure)))) continue;
                        StructureGeneration found = generate(env, structure, generator, pos, biome, false);
                        if (found != null) { found.searchPosition = pos; return found; }
                    } catch (RuntimeException | LinkageError failure) {
                        ExporterLog.LOG.debug("辅助地形区块 {} 展开失败", pos, failure);
                    }
                }
                if (filter && System.nanoTime() - begin >= 2_400_000_000L) break;
            }
            if (filter && System.nanoTime() - begin >= 2_400_000_000L) break;
        }
        begin = System.nanoTime();
        int attempts = 0;
        for (int i = 0; i < 4096 && attempts < 96 && System.nanoTime() - begin < 2_400_000_000L; i++) {
            int dx = random.nextInt(1025) - 512, dz = random.nextInt(1025) - 512;
            if (Math.max(Math.abs(dx), Math.abs(dz)) <= 64) continue;
            ChunkPos pos = new ChunkPos(center.x + dx, center.z + dz);
            if (!visited.add(pos)) continue;
            try {
                Biome biome = source.getNoiseBiome((pos.x << 2) + 2, 0, (pos.z << 2) + 2);
                if (biome == null || !(canStart(generator, biome, structure))) continue;
                attempts++;
                StructureGeneration found = generate(env, structure, generator, pos, biome, false);
                if (found != null) { found.searchPosition = pos; return found; }
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.debug("远处地形区块 {} 展开失败", pos, failure);
            }
        }
        return null;
    }

    private static StructureGeneration generate(Environment environment, StructureFeature<?> structure,
                                                ChunkGenerator<?> generator, ChunkPos chunk, Biome biome,
                                                boolean fixed) {
        StructureStart start;
        try {
            // 1.15.2 的 StructureStartFactory#create 不接收群系参数，群系在 generatePieces 时传入。
            start = structure.getStartFactory().create(structure, chunk.x, chunk.z,
                    BoundingBox.getUnknownBox(), 0, generator.getSeed());
            if (start == null) {
                return null;
            }
            start.generatePieces(generator, environment.templates, chunk.x, chunk.z, biome);
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构展开尝试失败: {}", failure.toString());
            return null;
        }
        if (!start.isValid() || start.getPieces().isEmpty()) {
            return null;
        }
        return new StructureGeneration(start, generator, environment.dimension, generator.getSeed(), fixed,
                environment.level, biome);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static boolean isValidStart(Biome biome, StructureFeature<?> structure) {
        try {
            return biome.isValidStart((StructureFeature) structure);
        } catch (Throwable failure) {
            return false;
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static boolean canStart(ChunkGenerator<?> generator, Biome biome, StructureFeature<?> structure) {
        try {
            return generator.isBiomeValidStartForStructure(biome, (StructureFeature) structure);
        } catch (Throwable failure) {
            return false;
        }
    }
}
