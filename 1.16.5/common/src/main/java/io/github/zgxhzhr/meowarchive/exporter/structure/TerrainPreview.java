package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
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
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * 只在内存中的 ProtoChunk 上运行原版噪声、含水层与地表规则。不会切换存档的生成器。
 *
 * <p>1.16.5 没有 Holder 与 RandomSource，世界高度固定为 0..255，区块用
 * {@link ProtoChunk}（官方映射名）构造；群系直接是 {@link Biome}，噪声设置由
 * {@link Supplier} 提供。
 */
final class TerrainPreview {
    private TerrainPreview() {
    }

    // 只供噪声阶段的 Beardifier 查询相邻结构。预览没有结构起点，也不能读写存档区块。
    private static final StructureFeatureManager NO_STRUCTURES = new StructureFeatureManager(null, null) {
        @Override
        public Stream<? extends StructureStart<?>> startsForFeature(SectionPos pos, StructureFeature<?> feature) {
            return Stream.empty();
        }
    };

    static final class Profile {
        final ResourceLocation dimension;
        final Supplier<NoiseGeneratorSettings> settings;

        Profile(ResourceLocation dimension, Supplier<NoiseGeneratorSettings> settings) {
            this.dimension = dimension;
            this.settings = settings;
        }
    }

    /** 按群系 ID 归类原版预设：下界 / 末地 / 主世界。 */
    static ResourceKey<NoiseGeneratorSettings> presetKey(ResourceLocation biomeId) {
        String path = biomeId == null ? "" : biomeId.getPath();
        if (path.equals("the_end") || path.equals("end_barrens") || path.equals("end_highlands")
                || path.equals("end_midlands") || path.equals("small_end_islands")) {
            return NoiseGeneratorSettings.END;
        }
        if (path.equals("nether_wastes") || path.equals("crimson_forest") || path.equals("warped_forest")
                || path.equals("soul_sand_valley") || path.equals("basalt_deltas")) {
            return NoiseGeneratorSettings.NETHER;
        }
        return NoiseGeneratorSettings.OVERWORLD;
    }

    static Profile preset(RegistryAccess access, ResourceLocation biomeId, Biome biome) {
        ResourceKey<NoiseGeneratorSettings> key = presetKey(biomeId);
        NoiseGeneratorSettings settings = null;
        try {
            settings = access.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY).get(key);
        } catch (RuntimeException failure) {
            ExporterLog.LOG.debug("读取噪声设置注册表失败：{}", failure.toString());
        }
        if (settings == null) {
            settings = net.minecraft.data.BuiltinRegistries.NOISE_GENERATOR_SETTINGS.get(key);
        }
        if (settings == null) {
            throw new IllegalStateException("噪声设置不存在：" + key.location());
        }
        return new Profile(null, constant(settings));
    }

    private static <T> Supplier<T> constant(final T value) {
        return new Supplier<T>() {
            @Override
            public T get() {
                return value;
            }
        };
    }

    static StructureData generate(RegistryAccess access, long seed, ResourceLocation id, Profile profile,
                                  BiomeSource source, Biome target, JsonObject meta, ServerLevel contextLevel) {
        final NoiseGeneratorSettings settings = profile.settings.get();
        // 虚空维度的基底和流体都为空气，不能凭空补一片主世界草地。
        if (settings.getDefaultBlock().isAir() && settings.getDefaultFluid().isAir()) {
            return null;
        }
        try {
            if (contextLevel != null) {
                final NoiseBasedChunkGenerator generator =
                        new NoiseBasedChunkGenerator(source, seed, profile.settings);
                Registry<Biome> biomes = access.registryOrThrow(Registry.BIOME_REGISTRY);
                ChunkPos location = pick(generator, target, id);
                if (location != null) {
                    ProtoChunk[] chunks = buildChunks(generator, biomes, location, contextLevel);
                    StructureData data = snapshot(id, chunks);
                    if (data != null) {
                        boolean fixed = target != null;
                        mark(meta, fixed ? "fixed" : "noise", fixed ? "指定群系生成" : "维度噪声重建",
                                profile.dimension, Integer.valueOf(location.getMinBlockX()),
                                Integer.valueOf(location.getMinBlockZ()));
                        return data;
                    }
                }
            }
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("内存地形生成失败 {}，尝试定义参考切片", id, failure);
        }
        try {
            Biome biome = target;
            if (biome == null && source.possibleBiomes().size() == 1) {
                biome = source.possibleBiomes().get(0);
            }
            StructureData data = TerrainReference.build(id, settings, biome, seed);
            if (data != null) {
                mark(meta, "reference", "按定义合成的参考地形", profile.dimension, null, null);
            }
            return data;
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("地形定义合成失败 {}", id, failure);
            return null;
        }
    }

    static StructureData fixed(RegistryAccess access, long seed, ResourceLocation id, Profile profile,
                               Biome target, JsonObject meta, ServerLevel contextLevel) {
        return generate(access, seed, id, profile, new FixedBiomeSource(target), target, meta, contextLevel);
    }

    private static ChunkPos pick(NoiseBasedChunkGenerator generator, Biome biome, ResourceLocation id) {
        boolean submerged = TerrainReference.isOceanOrRiver(id);
        ChunkPos first = null;
        for (int i = 0; i < 32; i++) {
            ChunkPos pos = new ChunkPos((i * 37) % 129 - 64, (i * 59) % 127 - 63);
            if (i == 0) {
                pos = new ChunkPos(0, 0);
            }
            int y = generator.getBaseHeight(pos.getMinBlockX() + 16, pos.getMinBlockZ() + 16,
                    Heightmap.Types.WORLD_SURFACE_WG);
            if (y <= 0) {
                continue;
            }
            if (first == null) {
                first = pos;
            }
            if (submerged == (y <= generator.getSeaLevel())) {
                return pos;
            }
        }
        return first;
    }

    /**
     * 生成目标 2×2 区块并完成地表规则。
     *
     * <p>1.16.5 的 {@code buildSurfaceAndBedrock} 只通过 {@code WorldGenRegion} 查询群系和种子，
     * 并对单个区块写入；因此每块用一个只含自身的区域，同时把区域内的群系查询重定向到
     * 本次预览使用的群系源，避免用上下文维度（通常是主世界）的群系决定地表方块。
     */
    private static ProtoChunk[] buildChunks(final NoiseBasedChunkGenerator generator, Registry<Biome> biomes,
                                            ChunkPos location, final ServerLevel contextLevel) {
        ProtoChunk[] targets = new ProtoChunk[4];
        for (int dx = 0; dx < 2; dx++) {
            for (int dz = 0; dz < 2; dz++) {
                ProtoChunk chunk = new ProtoChunk(new ChunkPos(location.x + dx, location.z + dz),
                        UpgradeData.EMPTY);
                generator.createBiomes(biomes, chunk);
                chunk.setStatus(ChunkStatus.BIOMES);
                WorldGenRegion noiseRegion = new WorldGenRegion(contextLevel,
                        Collections.<ChunkAccess>singletonList(chunk)) {
                    @Override
                    public Biome getUncachedNoiseBiome(int x, int y, int z) {
                        return generator.getBiomeSource().getNoiseBiome(x, y, z);
                    }
                };
                generator.fillFromNoise(noiseRegion, NO_STRUCTURES, chunk);
                chunk.setStatus(ChunkStatus.NOISE);
                targets[dx + dz * 2] = chunk;
            }
        }
        for (ProtoChunk chunk : targets) {
            WorldGenRegion region = new WorldGenRegion(contextLevel,
                    Collections.<ChunkAccess>singletonList(chunk)) {
                @Override
                public Biome getUncachedNoiseBiome(int x, int y, int z) {
                    return generator.getBiomeSource().getNoiseBiome(x, y, z);
                }
            };
            generator.buildSurfaceAndBedrock(region, chunk);
            chunk.setStatus(ChunkStatus.SURFACE);
        }
        return targets;
    }

    private static StructureData snapshot(ResourceLocation id, ProtoChunk[] chunks) {
        int top = -1;
        for (ProtoChunk chunk : chunks) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    top = Math.max(top, chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z));
                }
            }
        }
        if (top < 0) {
            return null;
        }
        int bottom = Math.max(0, top - 47);
        StructureData data = new StructureData(id, 32, top - bottom + 1, 32);
        IdentityHashMap<BlockState, Integer> palette = new IdentityHashMap<BlockState, Integer>();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        int baseX = chunks[0].getPos().x << 4;
        int baseZ = chunks[0].getPos().z << 4;
        for (ProtoChunk chunk : chunks) {
            int x0 = chunk.getPos().x << 4;
            int z0 = chunk.getPos().z << 4;
            for (int y = bottom; y <= top; y++) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        BlockState state = chunk.getBlockState(at.set(x0 + x, y, z0 + z));
                        if (state.isAir()) {
                            continue;
                        }
                        Integer index = palette.get(state);
                        if (index == null) {
                            index = Integer.valueOf(data.states.size());
                            data.states.add(state);
                            palette.put(state, index);
                        }
                        data.cells[data.index(x0 + x - baseX, y - bottom, z0 + z - baseZ)] = index.intValue();
                        data.nonAirCount++;
                    }
                }
            }
        }
        return data.nonAirCount == 0 ? null : StructureVolume.compact(data);
    }

    static void mark(JsonObject meta, String mode, String label, ResourceLocation dimension, Integer x, Integer z) {
        JsonObject source = new JsonObject();
        source.addProperty("mode", mode);
        source.addProperty("label", label);
        if (dimension != null) {
            source.addProperty("dimension", dimension.toString());
        }
        if (x != null && z != null) {
            source.addProperty("x", x.intValue());
            source.addProperty("z", z.intValue());
        }
        meta.add("terrainSource", source);
    }
}
