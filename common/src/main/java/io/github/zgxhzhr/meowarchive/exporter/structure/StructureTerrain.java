package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureFeatureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** 同一随机状态分别运行有、无本次结构的噪声与地表阶段，找出模组塑造的山体和挖出的空腔。 */
final class StructureTerrain {
    private final BlockState[] ground;
    private final BitSet changed = new BitSet();
    private final int width, depth;
    private final BlockPos origin;

    StructureTerrain(BoundingBox box) {
        width = box.getXSpan();
        depth = box.getZSpan();
        origin = new BlockPos(box.minX(), box.minY(), box.minZ());
        ground = new BlockState[width * depth * box.getYSpan()];
    }

    static StructureFeatureManager manager(StructureStart start) {
        return new StructureFeatureManager(null, null, null) {
            @Override
            public List<StructureStart> startsForFeature(SectionPos pos,
                                                         Predicate<ConfiguredStructureFeature<?, ?>> filter) {
                return start != null && filter.test(start.getFeature()) ? List.of(start) : List.of();
            }

            @Override
            public List<StructureStart> startsForFeature(SectionPos pos, ConfiguredStructureFeature<?, ?> feature) {
                return start != null && feature == start.getFeature() ? List.of(start) : List.of();
            }
        };
    }

    static StructureTerrain generate(RegistryAccess access, StructureGeneration context, BoundingBox box) {
        // 1.18.2 的地表阶段 buildSurface 必须经由 WorldGenRegion 读取群系/维度载体；
        // 离线测试没有已加载的 ServerLevel 时返回 null，由调用方回退到平台布局。
        if (!(context.generator() instanceof NoiseBasedChunkGenerator) || context.level() == null) return null;
        NoiseBasedChunkGenerator noise = (NoiseBasedChunkGenerator) context.generator();
        LevelHeightAccessor height = context.height();
        StructureFeatureManager empty = manager(null);
        StructureFeatureManager placed = manager(context.start());
        StructureTerrain result = new StructureTerrain(box);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
            for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
                ChunkPos pos = new ChunkPos(cx, cz);
                ProtoChunk base = chunk(access, context, noise, height, pos, empty);
                ProtoChunk shaped = chunk(access, context, noise, height, pos, placed);
                for (int y = Math.max(box.minY(), height.getMinBuildHeight());
                     y <= Math.min(box.maxY(), height.getMaxBuildHeight() - 1); y++) {
                    for (int z = Math.max(box.minZ(), cz << 4); z <= Math.min(box.maxZ(), pos.getMaxBlockZ()); z++) {
                        for (int x = Math.max(box.minX(), cx << 4); x <= Math.min(box.maxX(), pos.getMaxBlockX()); x++) {
                            cursor.set(x, y, z);
                            int cell = ((y - box.minY()) * result.depth + z - box.minZ()) * result.width + x - box.minX();
                            result.record(cell, base.getBlockState(cursor), shaped.getBlockState(cursor));
                        }
                    }
                }
            }
        }
        return result;
    }

    private static ProtoChunk chunk(RegistryAccess access, StructureGeneration context,
                                    NoiseBasedChunkGenerator noise, LevelHeightAccessor height,
                                    ChunkPos pos, StructureFeatureManager manager) {
        Registry<Biome> biomeRegistry = access.registryOrThrow(Registry.BIOME_REGISTRY);
        BiomeSource source = noise.getBiomeSource();
        Climate.Sampler sampler = noise.climateSampler();
        BiomeManager biomes = context.biomes();
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, biomeRegistry, null);
        chunk.fillBiomesFromNoise(source, sampler);
        chunk.setStatus(ChunkStatus.BIOMES);
        noise.fillFromNoise(Runnable::run, Blender.empty(), manager, chunk).join();
        chunk.setStatus(ChunkStatus.NOISE);
        // 只读内存区块：WorldGenRegion 只作为地表阶段的种子/维度载体，群系查询重定向到本次生成器，
        // 邻接区块用占位 ProtoChunk 满足 Blender 的缓存范围检查，不读写任何存档区块。
        ServerLevel level = context.level();
        WorldGenRegion region = new WorldGenRegion(level, List.of(chunk), ChunkStatus.SURFACE, 0) {
            private final Map<Long, ProtoChunk> neighbors = new HashMap<>();

            @Override
            public ChunkAccess getChunk(int x, int z) {
                if (x == pos.x && z == pos.z) return chunk;
                return neighbors.computeIfAbsent(ChunkPos.asLong(x, z),
                        key -> new ProtoChunk(new ChunkPos(x, z), UpgradeData.EMPTY, height, biomeRegistry, null));
            }

            @Override
            public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) {
                return getChunk(x, z);
            }

            @Override
            public BiomeManager getBiomeManager() {
                return biomes;
            }

            @Override
            public Holder<Biome> getNoiseBiome(int x, int y, int z) {
                return source.getNoiseBiome(x, y, z, sampler);
            }

            @Override
            public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
                return source.getNoiseBiome(x, y, z, sampler);
            }
        };
        noise.buildSurface(region, manager, chunk);
        chunk.setStatus(ChunkStatus.SURFACE);
        return chunk;
    }

    void record(int cell, BlockState base, BlockState shaped) {
        if (!shaped.isAir()) ground[cell] = shaped;
        if (base != shaped && !(base.isAir() && shaped.isAir())) changed.set(cell);
    }

    void install(ServerLevel level) {
        StructureCapture.requireWorkspace(level);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int i = 0; i < ground.length; i++) {
            if (ground[i] == null) continue;
            cursor.set(origin.getX() + i % width, origin.getY() + i / (width * depth), origin.getZ() + i / width % depth);
            level.setBlock(cursor, ground[i], Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
    }

    /** 只保留结构改动与紧贴新空腔的表面，不能把整块背景山石当成建筑。 */
    void retainStructure(StructureData data) {
        int plane = width * depth;
        BitSet keep = (BitSet) changed.clone();
        for (int i = 0; i < ground.length; i++) {
            int state = data.cells[i];
            if (state >= 0) {
                if (data.states.get(state) != ground[i]) keep.set(i);
            } else if (ground[i] != null || changed.get(i)) {
                if (i % width > 0) keep.set(i - 1);
                if (i % width + 1 < width) keep.set(i + 1);
                if (i / width % depth > 0) keep.set(i - width);
                if (i / width % depth + 1 < depth) keep.set(i + width);
                if (i >= plane) keep.set(i - plane);
                if (i + plane < ground.length) keep.set(i + plane);
            }
        }
        for (int i = 0; i < ground.length; i++) {
            if (data.cells[i] >= 0 && !keep.get(i)) {
                data.cells[i] = -1;
                data.nonAirCount--;
                if (!data.blockEntities.isEmpty()) data.blockEntities.remove(i);
            }
        }
    }
}
