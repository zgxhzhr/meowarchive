package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.mixin.NoiseBasedChunkGeneratorAccess;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureFeatureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Random;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 只借用匹配维度的生成参数。1.18.2 没有 {@code Structure} 和 {@code RandomState}，结构由
 * {@link ConfiguredStructureFeature} 描述；展开不访问存档区块，放置仍在专用临时维度。
 */
record StructureGeneration(StructureStart start, ChunkGenerator generator,
                           ConfiguredStructureFeature<?, ?> structure, ResourceLocation dimension,
                           long seed, boolean fixedBiome, ServerLevel level, LevelHeightAccessor height) {
    record Environment(RegistryAccess registries, StructureManager templates, ResourceLocation dimension,
                       long seed, ServerLevel level, LevelHeightAccessor height) {}

    BiomeManager biomes() {
        BiomeSource source = generator.getBiomeSource();
        if (generator instanceof NoiseBasedChunkGenerator noise) {
            Climate.Sampler sampler = noise.climateSampler();
            return new BiomeManager((x, y, z) -> source.getNoiseBiome(x, y, z, sampler),
                    BiomeManager.obfuscateSeed(seed));
        }
        // 非噪声生成器没有气候采样器，退化到群系源里的第一个固定群系。
        Holder<Biome> fixed = source.possibleBiomes().stream().findFirst().orElse(null);
        return new BiomeManager((x, y, z) -> fixed, BiomeManager.obfuscateSeed(seed));
    }

    static StructureGeneration find(MinecraftServer server, ConfiguredStructureFeature<?, ?> structure,
                                    ResourceLocation id, ChunkPos center) {
        List<ServerLevel> candidates = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            ResourceKey<Level> key = level.dimension();
            if (key.location().getNamespace().equals("meowarchive")) continue;
            ChunkGenerator generator = level.getChunkSource().getGenerator();
            if (key.equals(Level.OVERWORLD) && !StructureTerrain.usesRegion(generator)) continue;
            Set<Holder<Biome>> possible = generator.getBiomeSource().possibleBiomes();
            if (possible.stream().noneMatch(structure.biomes()::contains)) continue;
            // 不把同样包含平原等主世界群系的无关维度认作来源。
            if (key.location().getNamespace().equals(id.getNamespace())
                    || key.equals(Level.NETHER) || key.equals(Level.END)
                    || possible.stream().anyMatch(b -> structure.biomes().contains(b)
                    && b.unwrapKey().map(k -> k.location().getNamespace().equals(key.location().getNamespace()))
                    .orElse(false))) {
                candidates.add(level);
            }
        }
        candidates.sort(Comparator.comparing((ServerLevel l) ->
                        !l.dimension().location().getNamespace().equals(id.getNamespace()))
                .thenComparing(l -> l.dimension().location()));
        for (ServerLevel level : candidates) {
            try {
                Environment environment = new Environment(server.registryAccess(), server.getStructureManager(),
                        level.dimension().location(), level.getSeed(), level,
                        LevelHeightAccessor.create(level.getMinBuildHeight(), level.getHeight()));
                ChunkGenerator generator = level.getChunkSource().getGenerator();
                if (StructureTerrain.usesRegion(generator)) {
                    try {
                        StructureGeneration placed = findPlacement(environment, structure, generator, center);
                        if (placed != null) return placed;
                    } catch (RuntimeException | LinkageError failure) {
                        ExporterLog.LOG.debug("结构 {} 的区块定位失败，继续按群系展开", id, failure);
                    }
                }
                StructureGeneration result = findIn(environment, structure, generator, center);
                if (result != null) return result;
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.warn("结构 {} 在 {} 展开失败，继续尝试其他环境", id,
                        level.dimension().location(), failure);
            }
        }
        return null;
    }

    // 由生成器自己决定候选是否有效，保留结构集的权重和自定义放置规则。只构造内存区块。
    static StructureGeneration findPlacement(Environment environment, ConfiguredStructureFeature<?, ?> structure,
                                             ChunkGenerator generator, ChunkPos center) {
        RegistryAccess access = environment.registries();
        StructureFeatureManager manager = StructureTerrain.manager(access, null);
        Registry<Biome> registry = access.registryOrThrow(Registry.BIOME_REGISTRY);
        BiomeSource source = generator.getBiomeSource();
        Climate.Sampler sampler = generator.climateSampler();
        HolderSet<Biome> allowed = structure.biomes();
        List<StructurePlacement> placements = new ArrayList<>();
        for (Holder<StructureSet> holder : generator.possibleStructureSets().toList()) {
            StructureSet set = holder.value();
            if (set.structures().stream().anyMatch(entry -> entry.structure().value() == structure)) {
                placements.add(set.placement());
            }
        }
        Function<ChunkPos, StructureGeneration> at = pos -> {
            ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, environment.height(), registry, null);
            generator.createStructures(access, manager, chunk, environment.templates(), environment.seed());
            StructureStart start = chunk.getStartForFeature(structure);
            if (start == null || !start.isValid() || start.getPieces().isEmpty()) return null;
            return new StructureGeneration(start, generator, structure, environment.dimension(),
                    environment.seed(), false, environment.level(), environment.height());
        };
        BiPredicate<Integer, Integer> validSite = (x, z) -> {
            for (StructurePlacement placement : placements) {
                if (placement.isFeatureChunk(generator, environment.seed(), x, z)) return true;
            }
            return false;
        };
        int probes = 0, placementProbes = 0;
        var layouts = new Layouts();
        search:
        for (int r = 0; r <= 192; r++) {
            for (int dx = -r; dx <= r; dx++) {
                // 每圈只看边界，避免固定步长跳过合法起点。
                int step = Math.abs(dx) == r ? 1 : 2 * r;
                for (int dz = -r; dz <= r; dz += step) {
                    int x = center.x + dx, z = center.z + dz;
                    // 常见群系会很快耗尽盲探预算。为放置规则明确命中的稀有起点预留独立预算。
                    boolean candidate = validSite.test(x, z);
                    if (candidate ? placementProbes >= 512 : probes >= 4096) continue;
                    if (!candidate) {
                        Holder<Biome> biome = source.getNoiseBiome((x << 2) + 2, generator.getSeaLevel() >> 2,
                                (z << 2) + 2, sampler);
                        if (!allowed.contains(biome)) continue;
                    }
                    if (candidate) placementProbes++;
                    else probes++;
                    try {
                        var result = at.apply(new ChunkPos(x, z));
                        if (result != null) {
                            if (layouts.accept(result)) break search;
                            if (layouts.count == 1 && axisOverlap(result.start)) {
                                if (layouts.checkNearbyAxes(center, pos -> validSite.test(pos.x, pos.z)
                                        && allowed.contains(source.getNoiseBiome((pos.x << 2) + 2,
                                        generator.getSeaLevel() >> 2, (pos.z << 2) + 2, sampler)), at)) break search;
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

    static int gap(List<BoundingBox> boxes) {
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
        if (Math.abs(origin.x - origin.z) <= 8) return false;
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

        boolean checkNearbyAxes(ChunkPos center, Predicate<ChunkPos> eligible,
                                Function<ChunkPos, StructureGeneration> at) {
            int probes = 0;
            int mid = (center.x + center.z) / 2;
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

    static StructureGeneration findIn(Environment environment, ConfiguredStructureFeature<?, ?> structure,
                                      ChunkGenerator generator, ChunkPos center) {
        BiomeSource source = generator.getBiomeSource();
        HolderSet<Biome> biomes = structure.biomes();
        Climate.Sampler sampler = generator.climateSampler();
        var placements = new ArrayList<StructurePlacement>();
        for (Holder<StructureSet> holder : generator.possibleStructureSets().toList()) {
            StructureSet set = holder.value();
            if (set.structures().stream().anyMatch(entry -> entry.structure().value() == structure)) {
                placements.add(set.placement());
            }
        }
        int attempts = 0;
        var layouts = new Layouts();
        // 按群系预筛，避免对每个候选都运行完整的结构展开。
        for (int r = 0; r <= 10 && attempts < 8; r++) {
            for (int dx = -r; dx <= r && attempts < 8; dx++) {
                for (int dz = -r; dz <= r && attempts < 8; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    ChunkPos pos = new ChunkPos(center.x + dx * 8, center.z + dz * 8);
                    Holder<Biome> biome = source.getNoiseBiome(pos.getMiddleBlockX() >> 2,
                            generator.getSeaLevel() >> 2, pos.getMiddleBlockZ() >> 2, sampler);
                    if (!biomes.contains(biome)) continue;
                    attempts++;
                    try {
                        StructureGeneration result = generate(environment, structure, generator, pos, false);
                        if (result == null) continue;
                        if (layouts.accept(result)) return layouts.best;
                        if (layouts.count == 1 && axisOverlap(result.start)) {
                            if (layouts.checkNearbyAxes(center, p -> {
                                if (placements.isEmpty() && p.x != p.z) return false;
                                if (!placements.isEmpty() && placements.stream().noneMatch(rule ->
                                        rule.isFeatureChunk(generator, environment.seed(), p.x, p.z))) return false;
                                return biomes.contains(source.getNoiseBiome(p.getMiddleBlockX() >> 2,
                                        generator.getSeaLevel() >> 2, p.getMiddleBlockZ() >> 2, sampler));
                            }, p -> generate(environment, structure, generator, p, false))) {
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
        // 有些结构直接从 generator 取群系（例如要塞的 checkLocation）。仅替换独立参数时它们仍会拒绝生成。
        if (generator instanceof NoiseBasedChunkGenerator) {
            Holder<NoiseGeneratorSettings> settings = settingsOf((NoiseBasedChunkGenerator) generator, environment);
            if (settings != null) {
                int tries = 0;
                for (Holder<Biome> biome : biomes) {
                    if (!source.possibleBiomes().contains(biome)) continue;
                    if (++tries > 8) break;
                    NoiseBasedChunkGenerator fixed = new NoiseBasedChunkGenerator(
                            environment.registries().registryOrThrow(Registry.STRUCTURE_SET_REGISTRY),
                            environment.registries().registryOrThrow(Registry.NOISE_REGISTRY),
                            new FixedBiomeSource(biome), environment.seed(), settings);
                    StructureGeneration result = generate(environment, structure, fixed, center, true);
                    if (result != null) return result;
                }
            }
        }
        return null;
    }

    String terrainSearch(ChunkPos center) {

        var pos = start.getChunkPos();
        int radius = Math.max(Math.abs(pos.x - center.x), Math.abs(pos.z - center.z));
        return radius == 0 ? "origin" : radius <= 64 ? "nearby" : "distant";
    }

    static StructureGeneration findTerrain(MinecraftServer server, ConfiguredStructureFeature<?, ?> structure, ServerLevel level, ChunkPos center) {
        var generator = level.getChunkSource().getGenerator();
        var env = new Environment(server.registryAccess(), server.getStructureManager(), level.dimension().location(), level.getSeed(), level, LevelHeightAccessor.create(level.getMinBuildHeight(), level.getHeight()));
        var source = generator.getBiomeSource();
        var random = new Random(level.getSeed());
        var visited = new HashSet<ChunkPos>();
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
                    var pos = new ChunkPos(center.x + dx, center.z + dz);
                    try {
                        var biome = source.getNoiseBiome((pos.x << 2) + 2, generator.getSeaLevel() >> 2, (pos.z << 2) + 2, generator.climateSampler());
                        if (biome == null || (filter && !(structure.biomes().contains(biome)))) continue;
                        var found = generateTerrain(env, structure, generator, pos, filter);
                        if (found != null) return found;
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
            var pos = new ChunkPos(center.x + dx, center.z + dz);
            if (!visited.add(pos)) continue;
            try {
                var biome = source.getNoiseBiome((pos.x << 2) + 2, generator.getSeaLevel() >> 2, (pos.z << 2) + 2, generator.climateSampler());
                if (biome == null || !(structure.biomes().contains(biome))) continue;
                attempts++;
                var found = generateTerrain(env, structure, generator, pos, filter);
                if (found != null) return found;
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.debug("远处地形区块 {} 展开失败", pos, failure);
            }
        }
        return null;
    }

    private static StructureGeneration generate(Environment environment, ConfiguredStructureFeature<?, ?> structure,
                                                ChunkGenerator generator, ChunkPos chunk, boolean fixed) {
        return generateTerrain(environment, structure, generator, chunk, true, fixed);
    }

    private static StructureGeneration generateTerrain(Environment environment, ConfiguredStructureFeature<?, ?> structure,
                                                       ChunkGenerator generator, ChunkPos chunk, boolean filter) {
        return generateTerrain(environment, structure, generator, chunk, filter, false);
    }
    private static StructureGeneration generateTerrain(Environment environment, ConfiguredStructureFeature<?, ?> structure,
                                                       ChunkGenerator generator, ChunkPos chunk, boolean filter, boolean fixed) {
        StructureStart start;
        try {
            start = structure.generate(environment.registries(), generator, generator.getBiomeSource(),
                    environment.templates(), environment.seed(), chunk, 0, environment.height(),
                    filter ? structure.biomes()::contains : biome -> true);
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构在区块 {} 展开失败: {}", chunk, failure.toString());
            return null;
        }
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) return null;
        return new StructureGeneration(start, generator, structure, environment.dimension(), environment.seed(),
                fixed, environment.level(), environment.height());
    }

    /** 固定群系重试需要原生成器的噪声设置；正式运行时由 Mixin 访问器读取。 */
    static Holder<NoiseGeneratorSettings> settingsOf(NoiseBasedChunkGenerator noise,
                                                             Environment environment) {
        if (!((Object) noise instanceof NoiseBasedChunkGeneratorAccess)) {
            // 单元测试没有加载 Mixin：退回默认设置，仅覆盖固定群系重试的构造。
            return environment.registries().registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                    .getHolder(NoiseGeneratorSettings.OVERWORLD).orElse(null);
        }
        try {
            return ((NoiseBasedChunkGeneratorAccess) (Object) noise).meowarchive$settings();
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("无法读取噪声设置: {}", failure.toString());
            return null;
        }
    }
}
