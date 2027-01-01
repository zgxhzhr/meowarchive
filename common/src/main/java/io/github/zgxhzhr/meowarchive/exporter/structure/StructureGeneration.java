package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Random;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

/** 只借用匹配维度的生成参数。展开不访问存档区块，放置仍在专用临时维度。 */
record StructureGeneration(StructureStart start, ChunkGenerator generator, RandomState random,
                           Identifier dimension, long seed, boolean fixedBiome) {
    record Environment(RegistryAccess registries, StructureTemplateManager templates, Identifier dimension,
                       long seed, LevelHeightAccessor height) {}

    BiomeManager biomes() {
        var source = generator.getBiomeSource();
        return new BiomeManager(source.createCachingResolver(random), BiomeManager.obfuscateSeed(seed));
    }

    static StructureGeneration find(MinecraftServer server, Holder<Structure> structure, Identifier id, ChunkPos center) {
        var value = structure.value();
        var candidates = new ArrayList<ServerLevel>();
        for (var level : server.getAllLevels()) {
            var key = level.dimension();
            if (key.identifier().getNamespace().equals("meowarchive")) continue;
            var generator = level.getChunkSource().getGenerator();
            if (key.equals(Level.OVERWORLD) && !StructureTerrain.usesRegion(generator)) continue;
            var possible = generator.getBiomeSource().possibleBiomes();
            if (possible.stream().noneMatch(value.biomes()::contains)) continue;
            // 不把同样包含平原等主世界群系的无关维度认作来源。
            if (key.identifier().getNamespace().equals(id.getNamespace())
                    || key.equals(Level.OVERWORLD) || key.equals(Level.NETHER) || key.equals(Level.END)
                    || possible.stream().anyMatch(b -> value.biomes().contains(b)
                    && b.unwrapKey().map(k -> k.identifier().getNamespace().equals(key.identifier().getNamespace())).orElse(false))) {
                candidates.add(level);
            }
        }
        candidates.sort(Comparator.comparing((ServerLevel l) ->
                !l.dimension().identifier().getNamespace().equals(id.getNamespace()))
                .thenComparing(l -> l.dimension().identifier()));
        for (var level : candidates) {
            try {
                var environment = new Environment(server.registryAccess(), server.getStructureTemplateManager(),
                        level.dimension().identifier(), level.getSeed(),
                        LevelHeightAccessor.create(level.getMinY(), level.getHeight()));
                var generator = level.getChunkSource().getGenerator();
                if (StructureTerrain.usesRegion(generator)) {
                    try {
                        var active = level.getChunkSource().getGeneratorState();
                        var sets = environment.registries().lookupOrThrow(Registries.STRUCTURE_SET)
                                .filterElements(set -> set.structures().stream().anyMatch(e -> e.structure().value() == value)
                                        && active.possibleStructureSets().stream().anyMatch(h -> h.value() == set));
                        var state = generator.createState(sets, active.randomState(), active.getLevelSeed());
                        var placed = findPlacement(environment, structure, generator, state, center);
                        if (placed != null) return placed;
                    } catch (RuntimeException | LinkageError failure) {
                        ExporterLog.LOG.debug("结构 {} 的区块定位失败，继续按群系展开", id, failure);
                    }
                }
                var result = findIn(environment, structure, generator,
                        level.getChunkSource().randomState(), center, level.getChunkSource().getGeneratorState());
                if (result != null) return result;
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.warn("结构 {} 在 {} 展开失败，继续尝试其他环境", id, level.dimension().identifier(), failure);
            }
        }
        return null;
    }

    // 由生成器自己决定候选是否有效，保留结构集的权重和自定义放置规则。只构造内存区块。
    static StructureGeneration findPlacement(Environment env, Holder<Structure> structure, ChunkGenerator generator,
                                             ChunkGeneratorStructureState state, ChunkPos center) {
        if (state.possibleStructureSets().isEmpty()) return null;
        var value = structure.value();
        var manager = StructureTerrain.manager(env.registries(), null);
        var source = generator.getBiomeSource();
        var sampler = state.randomState().createClimateSampler(SamplerContext.EMPTY_UNCACHED);
        var resolver = source.createResolver(sampler);
        var allowed = value.biomes();
        int probes = 0, placementProbes = 0;
        var layouts = new Layouts();
        var placements = state.possibleStructureSets().stream().map(set -> set.value().placement()).distinct().toList();
        var factory = PalettedContainerFactory.create(env.registries());
        var dimension = ResourceKey.create(Registries.DIMENSION, env.dimension());
        Function<ChunkPos, StructureGeneration> at = pos -> {
            var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, env.height(), factory, null);
            generator.createStructures(env.registries(), state, manager, chunk, env.templates(), dimension);
            var start = chunk.getStartForStructure(value);
            if (start == null || !start.isValid() || start.getPieces().isEmpty()) return null;
            return new StructureGeneration(start, generator, state.randomState(), env.dimension(), env.seed(), false);
        };
        BiPredicate<Integer, Integer> validSite = (x, z) -> {
            for (var placement : placements) if (placement.isStructureChunk(state, x, z)) return true;
            return false;
        };
        search:
        for (int r = 0; r <= 192; r++) {
            for (int dx = -r; dx <= r; dx++) {
                // 每圈只看边界，避免固定步长跳过合法起点。
                int step = Math.abs(dx) == r ? 1 : 2 * r;
                for (int dz = -r; dz <= r; dz += step) {
                    int x = center.x() + dx, z = center.z() + dz;
                    // 常见群系会很快耗尽盲探预算。为放置规则明确命中的稀有起点预留独立预算。
                    boolean candidate = validSite.test(x, z);
                    if (candidate ? placementProbes >= 512 : probes >= 4096) continue;
                    var biome = resolver.getNoiseBiome((x << 2) + 2, generator.getSeaLevel() >> 2, (z << 2) + 2);
                    if (!candidate && !allowed.contains(biome)) continue;
                    if (candidate) placementProbes++;
                    else probes++;
                    try {
                        var result = at.apply(new ChunkPos(x, z));
                        if (result != null) {
                            if (layouts.accept(result)) break search;
                            if (layouts.count == 1 && axisOverlap(result.start)) {
                                if (layouts.checkNearbyAxes(center, pos -> validSite.test(pos.x(), pos.z())
                                        && allowed.contains(resolver.getNoiseBiome((pos.x() << 2) + 2,
                                        generator.getSeaLevel() >> 2, (pos.z() << 2) + 2)), at)) break search;
                            }
                        }
                    } catch (RuntimeException | LinkageError failure) {
                        if (layouts.best == null) throw failure;
                        ExporterLog.LOG.debug("复查结构起点失败，保留已找到的布局", failure);
                        break search;
                    }
                    if (probes >= 4096 && placementProbes >= 512) break search;
                }
            }
        }
        return layouts.best;
    }

    // 只有部件投影之间空出超过八个区块才复查。按完整布局选择，不搬移、截断或拼接部件。
    static final int GAP_LIMIT = 128;

    static int gap(StructureStart start) {
        return gap(start.getPieces().stream().map(p -> p.getBoundingBox()).toList());
    }

    static int gap(java.util.List<BoundingBox> boxes) {
        var sorted = new ArrayList<>(boxes);
        int widest = 0;
        for (boolean x : new boolean[]{true, false}) {
            sorted.sort(Comparator.comparingInt(b -> x ? b.minX() : b.minZ()));
            int end = Integer.MIN_VALUE;
            for (var box : sorted) {
                if (end != Integer.MIN_VALUE) widest = Math.max(widest, (x ? box.minX() : box.minZ()) - end - 1);
                end = Math.max(end, x ? box.maxX() : box.maxZ());
            }
        }
        return widest;
    }

    // 若远离主体的部件恰好落在 X≈Z 上，可能有生成器将同一轴用作两个坐标。
    // 不改模组坐标，只优先复查两轴相近的合法起点。近似条件本身不能决定选用哪座建筑。
    private static boolean axisOverlap(StructureStart start) {
        var origin = start.getChunkPos();
        if (Math.abs(origin.x() - origin.z()) <= 8) return false;
        for (var piece : start.getPieces()) {
            var box = piece.getBoundingBox();
            if (box.minX() > box.maxZ() + 16 || box.minZ() > box.maxX() + 16) continue;
            var pos = box.getCenter();
            boolean alongX = Math.abs(pos.getX() - origin.getMiddleBlockX()) > GAP_LIMIT;
            boolean alongZ = Math.abs(pos.getZ() - origin.getMiddleBlockZ()) > GAP_LIMIT;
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
                        result.start.getChunkPos(), pieces, distance, best.start.getChunkPos());
            }
            return bestGap == 0 || (count == 1 && bestGap <= GAP_LIMIT) || count >= 8;
        }

        boolean checkNearbyAxes(ChunkPos center, Predicate<ChunkPos> eligible, Function<ChunkPos, StructureGeneration> at) {
            int probes = 0;
            int mid = (center.x() + center.z()) / 2;
            for (int i = 0; i <= 2048; i++) {
                int x = mid + (i % 2 == 0 ? i / 2 : -(i + 1) / 2);
                for (int z = x - 6; z <= x + 6; z++) {
                    var pos = new ChunkPos(x, z);
                    if (!eligible.test(pos)) continue;
                    var result = at.apply(pos);
                    if (result != null && accept(result)) return true;
                    if (++probes >= 16) return false;
                }
            }
            return false;
        }
    }

    static StructureGeneration findIn(Environment environment, Holder<Structure> structure, ChunkGenerator generator,
                                      RandomState random, ChunkPos center) {
        return findIn(environment, structure, generator, random, center, null);
    }

    private static StructureGeneration findIn(Environment environment, Holder<Structure> structure, ChunkGenerator generator,
                                               RandomState random, ChunkPos center, ChunkGeneratorStructureState state) {
        var value = structure.value();
        var source = generator.getBiomeSource();
        var sampler = random.createClimateSampler(SamplerContext.EMPTY_UNCACHED);
        var resolver = source.createResolver(sampler);
        var biomes = value.biomes();
        int attempts = 0;
        var layouts = new Layouts();
        // 按群系预筛，避免对每个候选都运行完整的结构展开。
        for (int r = 0; r <= 10 && attempts < 8; r++) {
            for (int dx = -r; dx <= r && attempts < 8; dx++) {
                for (int dz = -r; dz <= r && attempts < 8; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    var pos = new ChunkPos(center.x() + dx * 8, center.z() + dz * 8);
                    var biome = resolver.getNoiseBiome(pos.getMiddleBlockX() >> 2, generator.getSeaLevel() >> 2,
                            pos.getMiddleBlockZ() >> 2);
                    if (!biomes.contains(biome)) continue;
                    attempts++;
                    try {
                        var result = generate(environment, structure, generator, random, pos, false, biomes::contains);
                        if (result == null) continue;
                        if (layouts.accept(result)) return layouts.best;
                        if (layouts.count == 1 && axisOverlap(result.start)) {
                            var placements = state == null ? java.util.List.<StructurePlacement>of()
                                    : state.getPlacementsForStructure(structure);
                            if (layouts.checkNearbyAxes(center, p -> {
                                if (placements.isEmpty() && p.x() != p.z()) return false;
                                if (!placements.isEmpty() && placements.stream().noneMatch(rule ->
                                        rule.isStructureChunk(state, p.x(), p.z()))) return false;
                                return biomes.contains(resolver.getNoiseBiome(p.getMiddleBlockX() >> 2,
                                        generator.getSeaLevel() >> 2, p.getMiddleBlockZ() >> 2));
                            }, p -> generate(environment, structure, generator, random, p, false, biomes::contains))) {
                                return layouts.best;
                            }
                        }
                    } catch (RuntimeException | LinkageError failure) {
                        if (layouts.best == null) throw failure;
                        return layouts.best;
                    }
                }
            }
        }
        if (layouts.best != null) return layouts.best;
        // 有些结构直接从 generator 取群系。仅替换独立参数时它们仍会拒绝生成。
        if (generator instanceof NoiseBasedChunkGenerator noise) {
            int tries = 0;
            for (Holder<Biome> biome : biomes) {
                if (!source.possibleBiomes().contains(biome)) continue;
                if (++tries > 8) break;
                var fixed = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), noise.generatorSettings());
                var result = generate(environment, structure, fixed, random, center, true, biomes::contains);
                if (result != null) return result;
            }
        }
        return null;
    }

    /** 群系边界可能让代码生成的长结构只剩起点。保持种子和区块，最多额外放置一次。 */
    StructureData retrySparse(Environment env, StructureData original, Function<StructureGeneration, StructureData> place) {
        if (fixedBiome || !(generator instanceof NoiseBasedChunkGenerator noise)) return original;
        var structure = env.registries().lookupOrThrow(Registries.STRUCTURE).wrapAsHolder(start.getStructure());
        int pieces = start.getPieces().size();
        int attempts = 0;
        // 辅助维度可能根本不包含目标模组群系，不能再按 possibleBiomes 过滤。
        for (var biome : structure.value().biomes()) {
            if (++attempts > 3) break;
            var fixed = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), noise.generatorSettings());
            StructureGeneration candidate;
            try {
                candidate = generate(env, structure, fixed, random, start.getChunkPos(), true, structure.value().biomes()::contains);
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.debug("结构 {} 在指定群系重新展开失败", original.id, failure);
                continue;
            }
            if (candidate == null || candidate.start().getPieces().size() <= pieces) continue;
            StructureData replacement = place.apply(candidate);
            // 地下结构的包围盒可能总是触及高度边界。要求部件、实物和水平跨度均有增长。
            if (replacement.generation == null || replacement.generation.has("partialPlacement")
                    || replacement.nonAirCount < Math.max(16, 2 * original.nonAirCount)
                    || Math.max(replacement.sizeX, replacement.sizeZ) <= Math.max(original.sizeX, original.sizeZ)) {
                return original;
            }
            var info = new com.google.gson.JsonObject();
            biome.unwrapKey().ifPresent(key -> info.addProperty("biome", key.identifier().toString()));
            info.addProperty("originalBlocks", original.nonAirCount);
            info.addProperty("originalPieces", pieces);
            info.addProperty("pieces", candidate.start().getPieces().size());
            replacement.generation.add("biomeRetry", info);
            ExporterLog.LOG.info("结构 {} 指定群系复查后采用新布局，{} 格变为 {} 格，{}", original.id,
                    original.nonAirCount, replacement.nonAirCount, info);
            return replacement;
        }
        return original;
    }

    private static final int BIOME_SEARCH_RADIUS = 64;
    private static final long BIOME_SEARCH_NANOS = 2_400_000_000L;
    private static final int DISTANT_RADIUS = 512;
    private static final int DISTANT_SAMPLES = 4096;
    private static final int DISTANT_ATTEMPTS = 96;

    String terrainSearch(ChunkPos center) {
        var chunk = start.getChunkPos();
        int radius = Math.max(Math.abs(chunk.x() - center.x()), Math.abs(chunk.z() - center.z()));
        if (radius == 0) return "origin";
        return radius <= BIOME_SEARCH_RADIUS ? "nearby" : "distant";
    }

    /** 近处放宽群系限制。近处未命中或用完预算后，沿同一圈继续，只尝试结构声明的群系。 */
    static StructureGeneration findNearbyTerrain(Environment env, Holder<Structure> structure, ChunkGenerator generator,
                                                 RandomState random, ChunkPos center) {
        var source = generator.getBiomeSource();
        var biomes = structure.value().biomes();
        boolean filter = false;
        long begin = System.nanoTime();
        nearby:
        for (int r = 1; r <= BIOME_SEARCH_RADIUS; r++) {
            for (int dx = -r; dx <= r; dx++) {
                int step = Math.abs(dx) == r ? 1 : 2 * r;
                for (int dz = -r; dz <= r; dz += step) {
                    long now = System.nanoTime();
                    if (!filter && (r > StructureCapture.MAX_SEARCH_RADIUS || now - begin >= StructureCapture.MAX_SEARCH_NANOS)) {
                        if (source.possibleBiomes().stream().noneMatch(biomes::contains)) return null;
                        filter = true;
                        begin = now;
                    }
                    if (filter && now - begin >= BIOME_SEARCH_NANOS) break nearby;
                    var chunk = new ChunkPos(center.x() + dx, center.z() + dz);
                    if (filter && !matchesBiome(structure, generator, random, chunk)) continue;
                    var result = tryTerrain(env, structure, generator, random, chunk, filter);
                    if (result != null) return result;
                }
            }
        }
        return findDistantTerrain(env, structure, generator, random, center);
    }

    // 连续几千个候选可能都在同一个平原或海洋。只换采样坐标，不改种子、不加载存档区块。
    static StructureGeneration findDistantTerrain(Environment env, Holder<Structure> structure, ChunkGenerator generator,
                                                  RandomState random, ChunkPos center) {
        var positions = new Random(env.seed());
        var visited = new HashSet<ChunkPos>();
        long begin = System.nanoTime();
        int attempts = 0;
        for (int i = 0; i < DISTANT_SAMPLES && attempts < DISTANT_ATTEMPTS; i++) {
            if (System.nanoTime() - begin >= BIOME_SEARCH_NANOS) break;
            int dx = (positions.nextInt(DISTANT_RADIUS * 2 + 1) - DISTANT_RADIUS);
            int dz = (positions.nextInt(DISTANT_RADIUS * 2 + 1) - DISTANT_RADIUS);
            if (Math.max(Math.abs(dx), Math.abs(dz)) <= BIOME_SEARCH_RADIUS) continue;
            var chunk = new ChunkPos(center.x() + dx, center.z() + dz);
            if (!visited.add(chunk) || !matchesBiome(structure, generator, random, chunk)) continue;
            attempts++;
            var result = tryTerrain(env, structure, generator, random, chunk, true);
            if (result != null) return result;
        }
        return null;
    }

    private static boolean matchesBiome(Holder<Structure> structure, ChunkGenerator generator,
                                        RandomState random, ChunkPos chunk) {
        try {
            var resolver = generator.getBiomeSource().createResolver(random.createClimateSampler(SamplerContext.EMPTY_UNCACHED));
            return structure.value().biomes().contains(resolver.getNoiseBiome(
                    chunk.getMiddleBlockX() >> 2, generator.getSeaLevel() >> 2, chunk.getMiddleBlockZ() >> 2));
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("辅助地形区块 {} 群系采样失败，跳过该位置", chunk, failure);
            return false;
        }
    }

    private static StructureGeneration tryTerrain(Environment env, Holder<Structure> structure, ChunkGenerator generator,
                                                  RandomState random, ChunkPos chunk, boolean filter) {
        try {
            return generate(env, structure, generator, random, chunk, false,
                    filter ? structure.value().biomes()::contains : biome -> true);
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("辅助地形区块 {} 展开失败，跳过该位置", chunk, failure);
            return null;
        }
    }

    static StructureGeneration findOriginTerrain(Environment env, Holder<Structure> structure, ChunkGenerator generator,
                                                 RandomState random, ChunkPos center) {
        return tryTerrain(env, structure, generator, random, center, false);
    }

    private static StructureGeneration generate(Environment environment, Holder<Structure> structure,
                                                ChunkGenerator generator, RandomState random,
                                                ChunkPos chunk, boolean fixed, Predicate<Holder<Biome>> validBiome) {
        var sampler = random.createClimateSampler(SamplerContext.EMPTY_UNCACHED);
        var start = structure.value().generate(structure, ResourceKey.create(Registries.DIMENSION, environment.dimension()),
                environment.registries(), generator, generator.getBiomeSource(), sampler, random,
                environment.templates(), environment.seed(), chunk, 0, environment.height(),
                validBiome);
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) return null;
        return new StructureGeneration(start, generator, random, environment.dimension(), environment.seed(), fixed);
    }
}
