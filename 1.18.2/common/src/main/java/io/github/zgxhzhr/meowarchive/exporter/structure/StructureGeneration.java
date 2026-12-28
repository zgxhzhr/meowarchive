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
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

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
            if (key.equals(Level.OVERWORLD) || key.location().getNamespace().equals("meowarchive")) continue;
            Set<Holder<Biome>> possible = level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes();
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
                StructureGeneration result = findIn(environment, structure,
                        level.getChunkSource().getGenerator(), center);
                if (result != null) return result;
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.warn("结构 {} 在 {} 展开失败，继续尝试其他环境", id,
                        level.dimension().location(), failure);
            }
        }
        return null;
    }

    static StructureGeneration findIn(Environment environment, ConfiguredStructureFeature<?, ?> structure,
                                      ChunkGenerator generator, ChunkPos center) {
        BiomeSource source = generator.getBiomeSource();
        HolderSet<Biome> biomes = structure.biomes();
        Climate.Sampler sampler = generator.climateSampler();
        int attempts = 0;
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
                    StructureGeneration result = generate(environment, structure, generator, pos, false);
                    if (result != null) return result;
                }
            }
        }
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

    private static StructureGeneration generate(Environment environment, ConfiguredStructureFeature<?, ?> structure,
                                                ChunkGenerator generator, ChunkPos chunk, boolean fixed) {
        StructureStart start;
        try {
            start = structure.generate(environment.registries(), generator, generator.getBiomeSource(),
                    environment.templates(), environment.seed(), chunk, 0, environment.height(),
                    structure.biomes()::contains);
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("结构在区块 {} 展开失败: {}", chunk, failure.toString());
            return null;
        }
        if (start == null || !start.isValid() || start.getPieces().isEmpty()) return null;
        return new StructureGeneration(start, generator, structure, environment.dimension(), environment.seed(),
                fixed, environment.level(), environment.height());
    }

    /** 固定群系重试需要原生成器的噪声设置；正式运行时由 Mixin 访问器读取。 */
    private static Holder<NoiseGeneratorSettings> settingsOf(NoiseBasedChunkGenerator noise,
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
