package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.mixin.NoiseBasedChunkGeneratorAccess;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureFeatureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.BiomeZoomer;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.feature.configurations.StructureFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Random;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

/**
 * 只借用匹配维度的生成参数。1.16.5 没有 {@code Structure} 类，结构由
 * {@link ConfiguredStructureFeature} + {@link StructureFeature} 描述；展开不访问存档区块，
 * 放置仍在专用临时维度。世界高度固定 0..255，所以没有高度访问器参数。
 */
final class StructureGeneration {
    private final StructureStart<?> start;
    private final ChunkGenerator generator;
    private final ConfiguredStructureFeature<?, ?> structure;
    private final ResourceLocation dimension;
    private final long seed;
    private final boolean fixedBiome;
    private final BiomeSource biomeSource;
    private final BiomeZoomer zoomer;
    private final ServerLevel level;

    StructureGeneration(StructureStart<?> start, ChunkGenerator generator,
                        ConfiguredStructureFeature<?, ?> structure, ResourceLocation dimension,
                        long seed, boolean fixedBiome, BiomeSource biomeSource,
                        BiomeZoomer zoomer, ServerLevel level) {
        this.start = start;
        this.generator = generator;
        this.structure = structure;
        this.dimension = dimension;
        this.seed = seed;
        this.fixedBiome = fixedBiome;
        this.biomeSource = biomeSource;
        this.zoomer = zoomer;
        this.level = level;
    }

    StructureStart<?> start() {
        return start;
    }

    ChunkGenerator generator() {
        return generator;
    }

    ConfiguredStructureFeature<?, ?> structure() {
        return structure;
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

    BiomeSource biomeSource() {
        return biomeSource;
    }

    /** 匹配到的原维度；Surface 阶段需要 WorldGenRegion 载体，离线测试可为 null。 */
    ServerLevel level() {
        return level;
    }

    static final class Environment {
        final RegistryAccess registries;
        final StructureManager templates;
        final ResourceLocation dimension;
        final long seed;
        final ServerLevel level;
        final Supplier<NoiseGeneratorSettings> noiseSettings;
        final BiomeZoomer zoomer;

        Environment(RegistryAccess registries, StructureManager templates, ResourceLocation dimension, long seed,
                    ServerLevel level, Supplier<NoiseGeneratorSettings> noiseSettings, BiomeZoomer zoomer) {
            this.registries = registries;
            this.templates = templates;
            this.dimension = dimension;
            this.seed = seed;
            this.level = level;
            this.noiseSettings = noiseSettings;
            this.zoomer = zoomer;
        }
    }

    BiomeManager biomes() {
        BiomeZoomer actual = zoomer != null ? zoomer
                : (zoomSeed, x, y, z, source) -> source.getNoiseBiome(x, y, z);
        return new BiomeManager(biomeSource, BiomeManager.obfuscateSeed(seed), actual);
    }

    static StructureGeneration find(MinecraftServer server, ConfiguredStructureFeature<?, ?> structure,
                                    ResourceLocation id, ChunkPos center) {
        Registry<Biome> biomeRegistry = server.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY);
        List<ServerLevel> candidates = new ArrayList<ServerLevel>();
        for (ServerLevel level : server.getAllLevels()) {
            ResourceKey<Level> key = level.dimension();
            if (key.location().getNamespace().equals("meowarchive")) {
                continue;
            }
            ChunkGenerator candidateGenerator = level.getChunkSource().getGenerator();
            if (key.equals(Level.OVERWORLD) && !StructureTerrain.usesRegion(candidateGenerator)) {
                continue;
            }
            List<Biome> possible = candidateGenerator.getBiomeSource().possibleBiomes();
            if (possible.stream().noneMatch(biome -> valid(structure, biome))) {
                continue;
            }
            // 不把同样包含平原等主世界群系的无关维度认作来源。
            if (key.location().getNamespace().equals(id.getNamespace())
                    || key.equals(Level.NETHER) || key.equals(Level.END)
                    || possible.stream().anyMatch(biome -> valid(structure, biome)
                    && belongsTo(biomeRegistry, biome, key.location().getNamespace()))) {
                candidates.add(level);
            }
        }
        candidates.sort(new Comparator<ServerLevel>() {
            @Override
            public int compare(ServerLevel a, ServerLevel b) {
                boolean aOther = !a.dimension().location().getNamespace().equals(id.getNamespace());
                boolean bOther = !b.dimension().location().getNamespace().equals(id.getNamespace());
                if (aOther != bOther) {
                    return aOther ? 1 : -1;
                }
                return a.dimension().location().compareTo(b.dimension().location());
            }
        });
        for (ServerLevel level : candidates) {
            try {
                ChunkGenerator generator = level.getChunkSource().getGenerator();
                Environment environment = new Environment(server.registryAccess(), server.getStructureManager(),
                        level.dimension().location(), level.getSeed(), level,
                        settingsOf(generator), level.dimensionType().getBiomeZoomer());
                if (StructureTerrain.usesRegion(generator)) {
                    try {
                        StructureGeneration placed = findPlacement(environment, structure, generator, center);
                        if (placed != null) {
                            return placed;
                        }
                    } catch (RuntimeException | LinkageError failure) {
                        ExporterLog.LOG.debug("结构 {} 的区块定位失败，继续按群系展开", id, failure);
                    }
                }
                StructureGeneration result = findIn(environment, structure, generator, center);
                if (result != null) {
                    return result;
                }
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.warn("结构 {} 在 {} 展开失败，继续尝试其他环境", id,
                        level.dimension().location(), failure);
            }
        }
        return null;
    }

    // 由生成器自己决定候选是否有效，保留本版的放置配置和自定义规则。只构造内存区块。
    static StructureGeneration findPlacement(Environment environment, ConfiguredStructureFeature<?, ?> structure,
                                             ChunkGenerator generator, ChunkPos center) {
        RegistryAccess access = environment.registries;
        StructureFeatureManager manager = StructureTerrain.manager(null);
        BiomeSource source = generator.getBiomeSource();
        StructureFeatureConfiguration config = configuration(generator, structure);
        int probes = 0, placementProbes = 0;
        for (int r = 0; r <= 192; r++) {
            for (int dx = -r; dx <= r; dx++) {
                // 每圈只看边界，避免固定步长跳过合法起点。
                int step = Math.abs(dx) == r ? 1 : 2 * r;
                for (int dz = -r; dz <= r; dz += step) {
                    ChunkPos pos = new ChunkPos(center.x + dx, center.z + dz);
                    boolean candidate = structure.feature.getPotentialFeatureChunk(config, environment.seed,
                            new WorldgenRandom(), pos.x, pos.z).equals(pos);
                    if (candidate ? placementProbes >= 512 : probes >= 4096) {
                        continue;
                    }
                    if (!candidate) {
                        Biome biome = source.getNoiseBiome((pos.getMinBlockX() + 8) >> 2,
                                generator.getSeaLevel() >> 2, (pos.getMinBlockZ() + 8) >> 2);
                        if (!valid(structure, biome)) {
                            continue;
                        }
                    }
                    if (candidate) {
                        placementProbes++;
                    } else {
                        probes++;
                    }
                    ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY);
                    generator.createStructures(access, manager, chunk, environment.templates, environment.seed);
                    StructureStart<?> start = chunk.getStartForFeature(structure.feature);
                    if (start != null && start.isValid() && !start.getPieces().isEmpty()) {
                        return new StructureGeneration(start, generator, structure, environment.dimension,
                                environment.seed, false, source, environment.zoomer, environment.level);
                    }
                    if (probes >= 4096 && placementProbes >= 512) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    static StructureGeneration findIn(Environment environment, ConfiguredStructureFeature<?, ?> structure,
                                      ChunkGenerator generator, ChunkPos center) {
        BiomeSource source = generator.getBiomeSource();
        StructureFeatureConfiguration config = configuration(generator, structure);
        int attempts = 0;
        // 按群系预筛，避免对每个候选都运行完整的结构展开。
        for (int r = 0; r <= 10 && attempts < 8; r++) {
            for (int dx = -r; dx <= r && attempts < 8; dx++) {
                for (int dz = -r; dz <= r && attempts < 8; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
                        continue;
                    }
                    ChunkPos region = new ChunkPos(center.x + dx * 8, center.z + dz * 8);
                    ChunkPos pos = structure.feature.getPotentialFeatureChunk(config, environment.seed,
                            new WorldgenRandom(), region.x, region.z);
                    Biome biome = source.getNoiseBiome((pos.getMinBlockX() + 8) >> 2,
                            generator.getSeaLevel() >> 2, (pos.getMinBlockZ() + 8) >> 2);
                    if (!valid(structure, biome)) {
                        continue;
                    }
                    attempts++;
                    StructureGeneration result = generate(environment, structure, generator, pos, biome, false);
                    if (result != null) {
                        return result;
                    }
                }
            }
        }
        // 有些结构直接从 generator 取群系。只替换传入的 biomeSource 参数无效，另建固定群系生成器。
        if (generator instanceof NoiseBasedChunkGenerator && environment.noiseSettings != null) {
            int tries = 0;
            for (Biome biome : source.possibleBiomes()) {
                if (!valid(structure, biome)) {
                    continue;
                }
                if (++tries > 8) {
                    break;
                }
                NoiseBasedChunkGenerator fixed = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome),
                        environment.seed, environment.noiseSettings);
                ChunkPos pos = structure.feature.getPotentialFeatureChunk(config, environment.seed,
                        new WorldgenRandom(), center.x, center.z);
                StructureGeneration result = generate(environment, structure, fixed, pos, biome, true);
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }


    String terrainSearch(ChunkPos center) {

        ChunkPos pos = new ChunkPos(start.getChunkX(), start.getChunkZ());
        int radius = Math.max(Math.abs(pos.x - center.x), Math.abs(pos.z - center.z));
        return radius == 0 ? "origin" : radius <= 64 ? "nearby" : "distant";
    }

    static StructureGeneration findTerrain(MinecraftServer server, ConfiguredStructureFeature<?, ?> structure, ServerLevel level, ChunkPos center) {
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        Environment env = new Environment(server.registryAccess(), server.getStructureManager(), level.dimension().location(), level.getSeed(), level, settingsOf(generator), level.dimensionType().getBiomeZoomer());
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
                        Biome biome = source.getNoiseBiome((pos.x << 2) + 2, generator.getSeaLevel() >> 2, (pos.z << 2) + 2);
                        if (biome == null || (filter && !(valid(structure, biome)))) continue;
                        StructureGeneration found = generate(env, structure, generator, pos, biome, false);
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
            ChunkPos pos = new ChunkPos(center.x + dx, center.z + dz);
            if (!visited.add(pos)) continue;
            try {
                Biome biome = source.getNoiseBiome((pos.x << 2) + 2, generator.getSeaLevel() >> 2, (pos.z << 2) + 2);
                if (biome == null || !(valid(structure, biome))) continue;
                attempts++;
                StructureGeneration found = generate(env, structure, generator, pos, biome, false);
                if (found != null) return found;
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.debug("远处地形区块 {} 展开失败", pos, failure);
            }
        }
        return null;
    }

    private static StructureGeneration generate(Environment environment, ConfiguredStructureFeature<?, ?> structure,
                                                ChunkGenerator generator, ChunkPos chunk, Biome biome, boolean fixed) {
        StructureFeatureConfiguration config = configuration(generator, structure);
        StructureStart<?> start;
        try {
            // 1.16.5 的 generate 要求传入的区块就是结构按间距算出的候选区块，否则直接返回 INVALID_START。
            start = structure.generate(environment.registries, generator, generator.getBiomeSource(),
                    environment.templates, environment.seed, chunk, biome, generator.getSeaLevel(), config);
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构在区块 {} 展开失败: {}", chunk, failure.toString());
            return null;
        }
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) {
            return null;
        }
        return new StructureGeneration(start, generator, structure, environment.dimension, environment.seed,
                fixed, generator.getBiomeSource(), environment.zoomer, environment.level);
    }

    private static StructureFeatureConfiguration configuration(ChunkGenerator generator,
                                                               ConfiguredStructureFeature<?, ?> structure) {
        StructureFeatureConfiguration config = generator.getSettings().getConfig(structure.feature);
        if (config == null) {
            config = new StructureFeatureConfiguration(32, 8, 0);
        }
        return config;
    }

    private static boolean valid(ConfiguredStructureFeature<?, ?> structure, Biome biome) {
        try {
            return biome.getGenerationSettings().isValidStart(structure.feature);
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }

    private static boolean belongsTo(Registry<Biome> registry, Biome biome, String namespace) {
        try {
            ResourceLocation key = registry.getKey(biome);
            return key != null && key.getNamespace().equals(namespace);
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }

    private static Supplier<NoiseGeneratorSettings> settingsOf(ChunkGenerator generator) {
        if (generator instanceof NoiseBasedChunkGenerator
                && (Object) generator instanceof NoiseBasedChunkGeneratorAccess) {
            try {
                return ((NoiseBasedChunkGeneratorAccess) (Object) generator).meowarchive$settings();
            } catch (RuntimeException | LinkageError failure) {
                return null;
            }
        }
        return null;
    }
}
