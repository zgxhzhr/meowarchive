package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Predicate;

/** 只在内存中的 ProtoChunk 上运行原版噪声、含水层与地表规则。不会切换存档的生成器。 */
final class TerrainPreview {
    private TerrainPreview() {}

    // 只供噪声阶段的 Beardifier 查询相邻结构。预览没有结构起点，也不能读写存档区块。
    private static final StructureManager NO_STRUCTURES = new StructureManager(null, null, null) {
        @Override
        public List<StructureStart> startsForStructure(ChunkPos pos, Predicate<Structure> filter) {
            return List.of();
        }

        @Override
        public List<StructureStart> startsForStructure(net.minecraft.core.SectionPos pos, Structure structure) {
            return List.of();
        }
    };

    record Profile(Identifier dimension, Holder<NoiseGeneratorSettings> settings) {}

    static Profile preset(RegistryAccess access, Holder<Biome> biome) {
        var key = biome.is(BiomeTags.IS_NETHER) ? NoiseGeneratorSettings.NETHER
                : biome.is(BiomeTags.IS_END) ? NoiseGeneratorSettings.END : NoiseGeneratorSettings.OVERWORLD;
        return new Profile(null, access.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(key));
    }

    static StructureData generate(RegistryAccess access, long seed, Identifier id, Profile profile,
                                  BiomeSource source, Holder<Biome> target, JsonObject meta) {
        var settings = profile.settings().value();
        // 虚空维度的基底和流体都为空气，不能凭空补一片主世界草地。
        if (settings.defaultBlock().isAir() && settings.defaultFluid().isAir()) return null;
        try {
            var noises = access.lookupOrThrow(Registries.NOISE);
            var generator = new NoiseBasedChunkGenerator(source, profile.settings());
            var random = RandomState.create(settings, noises, seed);
            var noise = settings.noiseSettings();
            var height = LevelHeightAccessor.create(noise.minY(), noise.height());
            var location = pick(generator, random, height, target);
            if (location != null) {
                var chunks = new ProtoChunk[4];
                var factory = PalettedContainerFactory.create(access);
                var biomes = access.lookupOrThrow(Registries.BIOME);
                var manager = new BiomeManager((x, y, z) -> source.getNoiseBiome(x, y, z, random.sampler()),
                        BiomeManager.obfuscateSeed(seed));
                var context = new WorldGenerationContext(generator, height);
                for (int i = 0; i < chunks.length; i++) {
                    var pos = new ChunkPos(location.x() + (i & 1), location.z() + (i >> 1));
                    var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, factory, null);
                    chunk.fillBiomesFromNoise(source, random.sampler());
                    chunk.setPersistedStatus(ChunkStatus.BIOMES);
                    generator.fillFromNoise(Blender.empty(), random, NO_STRUCTURES, chunk).join();
                    chunk.setPersistedStatus(ChunkStatus.NOISE);
                    generator.buildSurface(chunk, context, random, NO_STRUCTURES, manager, biomes,
                            Blender.empty());
                    chunk.setPersistedStatus(ChunkStatus.SURFACE);
                    chunks[i] = chunk;
                }
                var data = snapshot(id, chunks, height);
                if (data != null) {
                    boolean fixed = target != null;
                    mark(meta, fixed ? "fixed" : "noise", fixed ? "指定群系生成" : "维度噪声重建",
                            profile.dimension(), location.getMinBlockX(), location.getMinBlockZ());
                    return data;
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

    static StructureData fixed(RegistryAccess access, long seed, Identifier id, Profile profile,
                               Holder<Biome> target, JsonObject meta) {
        return generate(access, seed, id, profile, new FixedBiomeSource(target), target, meta);
    }

    private static ChunkPos pick(NoiseBasedChunkGenerator generator, RandomState random,
                                 LevelHeightAccessor height, Holder<Biome> biome) {
        boolean submerged = biome != null && (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_RIVER));
        ChunkPos first = null;
        for (int i = 0; i < 32; i++) {
            var pos = new ChunkPos((i * 37) % 129 - 64, (i * 59) % 127 - 63);
            if (i == 0) pos = new ChunkPos(0, 0);
            int y = generator.getBaseHeight(pos.getMinBlockX() + 16, pos.getMinBlockZ() + 16,
                    Heightmap.Types.WORLD_SURFACE_WG, height, random);
            if (y <= height.getMinY()) continue;
            if (first == null) first = pos;
            if (submerged == (y <= generator.getSeaLevel())) return pos;
        }
        return first;
    }

    private static StructureData snapshot(Identifier id, ProtoChunk[] chunks, LevelHeightAccessor height) {
        int top = height.getMinY() - 1;
        for (var chunk : chunks) {
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                top = Math.max(top, chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z));
            }
        }
        if (top < height.getMinY()) return null;
        int bottom = Math.max(height.getMinY(), top - 47);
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
        return data.nonAirCount == 0 ? null : StructureCapture.compact(data);
    }

    static void mark(JsonObject meta, String mode, String label, Identifier dimension, Integer x, Integer z) {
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
