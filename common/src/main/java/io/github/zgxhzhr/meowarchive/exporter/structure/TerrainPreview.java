package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.FixedBiomeSourceSettings;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorType;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NetherGeneratorSettings;
import net.minecraft.world.level.levelgen.OverworldGeneratorSettings;
import net.minecraft.world.level.levelgen.TheEndGeneratorSettings;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 在内存里的 {@link ProtoChunk} 上运行原版噪声、群系与地表规则，生成 2×2 区块预览切片。
 *
 * <p>1.15.2 没有可独立构造的噪声设置对象，走的是原版生成器：主世界用
 * {@code ChunkGeneratorType.SURFACE}，下界用 {@code CAVES}，末地用 {@code FLOATING_ISLANDS}，
 * 再按目标群系或维度群系源填充。生成的区块不会写入存档。
 *
 * <p>1.15.2 的地表规则需要真实的 {@link WorldGenRegion}（依赖同维度的 {@link ServerLevel}），
 * 没有可用的上下文维度时跳过内存生成，由调用方回退参考地形。
 */
final class TerrainPreview {
    private static final int SAMPLE_CHUNKS = 2;
    /** 目标 2×2 区块外侧各留两格，5×5 缓存里中间 4×4 参与真实填充。 */
    private static final int CACHE_RADIUS = 2;
    private static final int BELOW_SURFACE = 47;

    private TerrainPreview() {
    }

    /**
     * 指定群系固定生成：用只产出目标群系的群系源跑原版生成器。
     * 没有上下文维度或内存生成失败时回退 {@link TerrainReference} 参考地形。
     */
    static StructureData fixed(ServerLevel contextLevel, long seed, ResourceLocation id,
                               Biome biome, JsonObject meta) {
        StructureData data = null;
        if (contextLevel != null && biome != null) {
            try {
                FixedBiomeSourceSettings sourceSettings = new FixedBiomeSourceSettings(contextLevel.getLevelData());
                sourceSettings.setBiome(biome);
                BiomeSource source = new FixedBiomeSource(sourceSettings);
                ChunkGenerator<?> generator = profile(contextLevel, biome, source);
                data = generate(contextLevel, seed, id, generator, biome, meta,
                        "fixed", "指定群系生成", null);
            } catch (RuntimeException failure) {
                ExporterLog.LOG.warn("群系 {} 内存地形生成失败，尝试参考地形：{}", id, failure.toString());
            }
        }
        if (data != null) {
            return data;
        }
        return reference(id, biome, seed, meta);
    }

    /** 按定义合成参考地形；生成后写入 {@code reference} 来源标记。 */
    static StructureData reference(ResourceLocation id, Biome biome, long seed, JsonObject meta) {
        try {
            StructureData data = TerrainReference.build(id, biome, seed);
            if (data != null) {
                mark(meta, "reference", "按定义合成的参考地形", null, null, null);
            }
            return data;
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("地形参考图生成失败 {}：{}", id, failure.toString());
            return null;
        }
    }

    private static ChunkGenerator<?> profile(ServerLevel contextLevel, Biome biome, BiomeSource source) {
        Biome.BiomeCategory category = biome == null ? Biome.BiomeCategory.NONE : biome.getBiomeCategory();
        if (category == Biome.BiomeCategory.NETHER) {
            return ChunkGeneratorType.CAVES.create(contextLevel, source, new NetherGeneratorSettings());
        }
        if (category == Biome.BiomeCategory.THEEND) {
            return ChunkGeneratorType.FLOATING_ISLANDS.create(contextLevel, source, new TheEndGeneratorSettings());
        }
        return ChunkGeneratorType.SURFACE.create(contextLevel, source, new OverworldGeneratorSettings());
    }

    /**
     * 用给定生成器在内存里生成 2×2 区块并读回切片。
     *
     * @param target    固定群系生成时的目标群系；维度重建时传 null
     * @param dimension 写入来源的维度 ID；群系切片传 null
     */
    static StructureData generate(ServerLevel contextLevel, long seed, ResourceLocation id,
                                  ChunkGenerator<?> generator, Biome target, JsonObject meta,
                                  String mode, String label, ResourceLocation dimension) {
        if (contextLevel == null || generator == null) {
            return null;
        }
        try {
            ChunkPos location = pick(generator, target);
            if (location == null) {
                return null;
            }
            ProtoChunk[] chunks = buildChunks(contextLevel, generator, location);
            StructureData data = snapshot(id, chunks);
            if (data != null) {
                mark(meta, mode, label, dimension, location.x << 4, location.z << 4);
                return data;
            }
        } catch (RuntimeException failure) {
            ExporterLog.LOG.warn("内存地形生成失败 {}，尝试定义参考切片：{}", id, failure.toString());
        }
        return null;
    }

    /** 挑一块有地表高度的区块：海底/河床群系优先选海平面以下，其余优先选海平面以上。 */
    private static ChunkPos pick(ChunkGenerator<?> generator, Biome target) {
        boolean submerged = target != null && (target.getBiomeCategory() == Biome.BiomeCategory.OCEAN
                || target.getBiomeCategory() == Biome.BiomeCategory.RIVER);
        ChunkPos first = null;
        int seaLevel = generator.getSeaLevel();
        for (int i = 0; i < 32; i++) {
            ChunkPos pos = new ChunkPos((i * 37) % 129 - 64, (i * 59) % 127 - 63);
            if (i == 0) {
                pos = new ChunkPos(0, 0);
            }
            int y;
            try {
                y = generator.getBaseHeight((pos.x << 4) + 16, (pos.z << 4) + 16,
                        Heightmap.Types.WORLD_SURFACE_WG);
            } catch (RuntimeException failure) {
                continue;
            }
            if (y <= 0) {
                continue;
            }
            if (first == null) {
                first = pos;
            }
            if (submerged == (y <= seaLevel)) {
                return pos;
            }
        }
        return first;
    }

    /**
     * 生成目标 2×2 区块与一圈邻接区块；外圈用未填充的占位区块补齐 5×5 缓存，
     * 满足 {@link WorldGenRegion} 对正方形缓存与中心区块的要求。
     */
    private static ProtoChunk[] buildChunks(ServerLevel contextLevel, ChunkGenerator<?> generator,
                                            ChunkPos location) {
        final int radius = CACHE_RADIUS;
        final int size = radius * 2 + 1;
        int firstX = location.x - radius;
        int firstZ = location.z - radius;
        ProtoChunk[] targets = new ProtoChunk[SAMPLE_CHUNKS * SAMPLE_CHUNKS];
        List<ChunkAccess> cache = new ArrayList<>(size * size);
        for (int dz = 0; dz < size; dz++) {
            for (int dx = 0; dx < size; dx++) {
                ChunkPos pos = new ChunkPos(firstX + dx, firstZ + dz);
                boolean real = dx >= 1 && dz >= 1;
                ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY);
                if (real) {
                    generator.createBiomes(chunk);
                    chunk.setStatus(ChunkStatus.BIOMES);
                }
                cache.add(chunk);
                if (real && dx >= radius && dx <= radius + SAMPLE_CHUNKS - 1
                        && dz >= radius && dz <= radius + SAMPLE_CHUNKS - 1) {
                    targets[(dx - radius) + (dz - radius) * SAMPLE_CHUNKS] = chunk;
                }
            }
        }
        WorldGenRegion region = new WorldGenRegion(contextLevel, cache);
        for (int dz = 1; dz < size; dz++) {
            for (int dx = 1; dx < size; dx++) {
                ProtoChunk chunk = (ProtoChunk) cache.get(dz * size + dx);
                generator.fillFromNoise(region, chunk);
                chunk.setStatus(ChunkStatus.NOISE);
            }
        }
        for (ProtoChunk chunk : targets) {
            generator.buildSurfaceAndBedrock(region, chunk);
            chunk.setStatus(ChunkStatus.SURFACE);
        }
        return targets;
    }

    private static StructureData snapshot(ResourceLocation id, ProtoChunk[] chunks) {
        int top = 0;
        int minX = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        for (ProtoChunk chunk : chunks) {
            int x0 = chunk.getPos().x << 4;
            int z0 = chunk.getPos().z << 4;
            minX = Math.min(minX, x0);
            minZ = Math.min(minZ, z0);
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    top = Math.max(top, chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z));
                }
            }
        }
        if (top <= 0 || minX == Integer.MAX_VALUE) {
            return null;
        }
        int bottom = Math.max(0, top - BELOW_SURFACE);
        StructureData data = new StructureData(id, SAMPLE_CHUNKS * 16, top - bottom + 1, SAMPLE_CHUNKS * 16);
        Map<BlockState, Integer> palette = new IdentityHashMap<>();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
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
                        int index = palette.computeIfAbsent(state, block -> {
                            data.states.add(block);
                            return data.states.size() - 1;
                        });
                        data.cells[data.index(x0 + x - minX, y - bottom, z0 + z - minZ)] = index;
                        data.nonAirCount++;
                    }
                }
            }
        }
        return data.nonAirCount == 0 ? null : StructureVolume.compact(data);
    }

    static void mark(JsonObject meta, String mode, String label, ResourceLocation dimension,
                     Integer x, Integer z) {
        JsonObject source = new JsonObject();
        source.addProperty("mode", mode);
        source.addProperty("label", label);
        if (dimension != null) {
            source.addProperty("dimension", dimension.toString());
        }
        if (x != null && z != null) {
            source.addProperty("x", x);
            source.addProperty("z", z);
        }
        meta.add("terrainSource", source);
    }
}
