package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureFeatureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Predicate;

/** 只在内存中的 ProtoChunk 上运行原版噪声、含水层与地表规则。不会切换存档的生成器。 */
final class TerrainPreview {
    private TerrainPreview() {}

    // 只供噪声阶段的 Beardifier 查询相邻结构。预览没有结构起点，也不能读写存档区块。
    private static final StructureFeatureManager NO_STRUCTURES = new StructureFeatureManager(null, null, null) {
        @Override
        public List<StructureStart> startsForFeature(SectionPos pos, Predicate<ConfiguredStructureFeature<?, ?>> filter) {
            return List.of();
        }
    };

    record Profile(ResourceLocation dimension, Holder<NoiseGeneratorSettings> settings) {}

    static Profile preset(RegistryAccess access, Holder<Biome> biome) {
        var key = biome.is(BiomeTags.IS_NETHER) ? NoiseGeneratorSettings.NETHER
                : isEnd(biome) ? NoiseGeneratorSettings.END : NoiseGeneratorSettings.OVERWORLD;
        return new Profile(null, access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY)
                .getHolder(key).orElseThrow());
    }

    // 1.18.2 还没有 is_end 群系标签，按原版末地群系键判断。
    private static boolean isEnd(Holder<Biome> biome) {
        return biome.unwrapKey().map(key -> {
            ResourceLocation id = key.location();
            if (!id.getNamespace().equals("minecraft")) return false;
            return switch (id.getPath()) {
                case "the_end", "end_barrens", "end_highlands", "end_midlands", "small_end_islands" -> true;
                default -> false;
            };
        }).orElse(false);
    }

    static StructureData generate(RegistryAccess access, long seed, ResourceLocation id, Profile profile,
                                  BiomeSource source, Holder<Biome> target, JsonObject meta,
                                  ServerLevel contextLevel) {
        var settings = profile.settings().value();
        // 虚空维度的基底和流体都为空气，不能凭空补一片主世界草地。
        if (settings.defaultBlock().isAir() && settings.defaultFluid().isAir()) return null;
        try {
            if (contextLevel != null) {
                var noises = access.registryOrThrow(Registry.NOISE_REGISTRY);
                var generator = new NoiseBasedChunkGenerator(access.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY),
                        noises, source, seed, profile.settings());
                var noise = settings.noiseSettings();
                var height = LevelHeightAccessor.create(noise.minY(), noise.height());
                var location = pick(generator, height, target);
                if (location != null) {
                    var chunks = buildChunks(access, generator, height, location, contextLevel);
                    var data = snapshot(id, chunks, height);
                    if (data != null) {
                        boolean fixed = target != null;
                        mark(meta, fixed ? "fixed" : "noise", fixed ? "指定群系生成" : "维度噪声重建",
                                profile.dimension(), location.getMinBlockX(), location.getMinBlockZ());
                        return data;
                    }
                }
            }
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("内存地形生成失败 {}，尝试定义参考切片", id, failure);
        }
        try {
            var biome = target;
            if (biome == null && source.possibleBiomes().size() == 1) biome = source.possibleBiomes().iterator().next();
            var data = TerrainReference.build(id, settings, biome, seed);
            if (data != null) mark(meta, "reference", "按定义合成的参考地形", profile.dimension(), null, null);
            return data;
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("地形定义合成失败 {}", id, failure);
            return null;
        }
    }

    static StructureData fixed(RegistryAccess access, long seed, ResourceLocation id, Profile profile,
                               Holder<Biome> target, JsonObject meta, ServerLevel contextLevel) {
        return generate(access, seed, id, profile, new FixedBiomeSource(target), target, meta, contextLevel);
    }

    private static ChunkPos pick(NoiseBasedChunkGenerator generator, LevelHeightAccessor height, Holder<Biome> biome) {
        boolean submerged = biome != null && (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_RIVER));
        ChunkPos first = null;
        for (int i = 0; i < 32; i++) {
            var pos = new ChunkPos((i * 37) % 129 - 64, (i * 59) % 127 - 63);
            if (i == 0) pos = new ChunkPos(0, 0);
            int y = generator.getBaseHeight(pos.getMinBlockX() + 16, pos.getMinBlockZ() + 16,
                    Heightmap.Types.WORLD_SURFACE_WG, height);
            if (y <= height.getMinBuildHeight()) continue;
            if (first == null) first = pos;
            if (submerged == (y <= generator.getSeaLevel())) return pos;
        }
        return first;
    }

    /**
     * 生成目标 2×2 区块并完成地表规则。
     *
     * <p>1.18.2 的 {@code buildSurface} 会通过 {@code Blender.of(region)} 查询中心 ±8 区块的混合数据，
     * 因此外圈用共享的空白区块占位，只对目标 2×2 及一圈邻接区块真正执行噪声与群系填充。
     */
    private static ProtoChunk[] buildChunks(RegistryAccess access, NoiseBasedChunkGenerator generator,
                                            LevelHeightAccessor height, ChunkPos location,
                                            ServerLevel contextLevel) {
        var biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
        final int radius = 8;
        final int size = radius * 2 + 1;
        int firstX = location.x - radius;
        int firstZ = location.z - radius;
        var targets = new ProtoChunk[4];
        ProtoChunk origin = new ProtoChunk(new ChunkPos(firstX, firstZ), UpgradeData.EMPTY, height, biomes, null);
        ProtoChunk corner = new ProtoChunk(new ChunkPos(firstX + size - 1, firstZ + size - 1),
                UpgradeData.EMPTY, height, biomes, null);
        ProtoChunk dummy = new ProtoChunk(new ChunkPos(firstX + radius, firstZ), UpgradeData.EMPTY, height, biomes, null);
        List<ChunkAccess> cache = new ArrayList<>(size * size);
        for (int dz = 0; dz < size; dz++) {
            for (int dx = 0; dx < size; dx++) {
                int cx = firstX + dx;
                int cz = firstZ + dz;
                boolean real = cx >= location.x - 1 && cx <= location.x + 2
                        && cz >= location.z - 1 && cz <= location.z + 2;
                ProtoChunk chunk;
                if (real) {
                    chunk = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, height, biomes, null);
                    generator.createBiomes(biomes, Runnable::run, Blender.empty(), NO_STRUCTURES, chunk).join();
                    chunk.setStatus(ChunkStatus.BIOMES);
                    generator.fillFromNoise(Runnable::run, Blender.empty(), NO_STRUCTURES, chunk).join();
                    chunk.setStatus(ChunkStatus.NOISE);
                    int tx = cx - location.x;
                    int tz = cz - location.z;
                    if (tx >= 0 && tx < 2 && tz >= 0 && tz < 2) targets[tx + tz * 2] = chunk;
                } else if (dx == 0 && dz == 0) {
                    chunk = origin;
                } else if (dx == size - 1 && dz == size - 1) {
                    chunk = corner;
                } else {
                    chunk = dummy;
                }
                cache.add(chunk);
            }
        }
        var region = new WorldGenRegion(contextLevel, cache, ChunkStatus.SURFACE, 0);
        for (var chunk : targets) {
            generator.buildSurface(region, NO_STRUCTURES, chunk);
            chunk.setStatus(ChunkStatus.SURFACE);
        }
        return targets;
    }

    private static StructureData snapshot(ResourceLocation id, ProtoChunk[] chunks, LevelHeightAccessor height) {
        int top = height.getMinBuildHeight() - 1;
        for (var chunk : chunks) {
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                top = Math.max(top, chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z));
            }
        }
        if (top < height.getMinBuildHeight()) return null;
        int bottom = Math.max(height.getMinBuildHeight(), top - 47);
        var data = new StructureData(id, 32, top - bottom + 1, 32);
        var palette = new IdentityHashMap<BlockState, Integer>();
        var at = new BlockPos.MutableBlockPos();
        for (var chunk : chunks) {
            int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
            for (int y = bottom; y <= top; y++) for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                var state = chunk.getBlockState(at.set(x0 + x, y, z0 + z));
                if (state.isAir()) continue;
                int index = palette.computeIfAbsent(state, block -> {
                    data.states.add(block);
                    return data.states.size() - 1;
                });
                data.setCell(data.index(x0 + x - chunks[0].getPos().getMinBlockX(), y - bottom,
                        z0 + z - chunks[0].getPos().getMinBlockZ()), index);
                data.nonAirCount++;
            }
        }
        return data.nonAirCount == 0 ? null : StructureVolume.compact(data);
    }

    static void mark(JsonObject meta, String mode, String label, ResourceLocation dimension, Integer x, Integer z) {
        JsonObject source = new JsonObject();
        source.addProperty("mode", mode);
        source.addProperty("label", label);
        if (dimension != null) source.addProperty("dimension", dimension.toString());
        if (x != null && z != null) {
            source.addProperty("x", x);
            source.addProperty("z", z);
        }
        meta.add("terrainSource", source);
    }
}
