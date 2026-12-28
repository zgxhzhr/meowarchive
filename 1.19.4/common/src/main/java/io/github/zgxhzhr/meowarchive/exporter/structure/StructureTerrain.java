package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.BitSet;
import java.util.List;
import java.util.function.Predicate;

/** 同一随机状态分别运行有、无本次结构的噪声阶段，找出模组塑造的山体和挖出的空腔。 */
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

    private static StructureManager manager(StructureStart start) {
        return new StructureManager(null, null, null) {
            @Override public List<StructureStart> startsForStructure(ChunkPos pos, Predicate<Structure> filter) {
                return start != null && filter.test(start.getStructure()) ? List.of(start) : List.of();
            }
            @Override public List<StructureStart> startsForStructure(SectionPos pos, Structure structure) {
                return start != null && structure == start.getStructure() ? List.of(start) : List.of();
            }
        };
    }

    static StructureTerrain generate(RegistryAccess access, StructureGeneration context, BoundingBox box) {
        if (!(context.generator() instanceof NoiseBasedChunkGenerator noise)) return null;
        var settings = noise.generatorSettings().value().noiseSettings();
        var height = LevelHeightAccessor.create(settings.minY(), settings.height());
        var empty = manager(null);
        var placed = manager(context.start());
        var result = new StructureTerrain(box);
        var cursor = new BlockPos.MutableBlockPos();
        var biomes = context.biomes();
        var biomeRegistry = access.registryOrThrow(Registries.BIOME);
        for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
            for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
                var pos = new ChunkPos(cx, cz);
                var base = chunk(context, noise, height, pos, biomeRegistry, biomes, empty);
                var shaped = chunk(context, noise, height, pos, biomeRegistry, biomes, placed);
                for (int y = Math.max(box.minY(), height.getMinBuildHeight()); y <= Math.min(box.maxY(), height.getMaxBuildHeight() - 1); y++) {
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

    private static ProtoChunk chunk(StructureGeneration context, NoiseBasedChunkGenerator noise,
                                    LevelHeightAccessor height, ChunkPos pos, Registry<net.minecraft.world.level.biome.Biome> biomeRegistry,
                                    BiomeManager biomes, StructureManager manager) {
        var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, biomeRegistry, null);
        chunk.fillBiomesFromNoise(noise.getBiomeSource(), context.random().sampler());
        chunk.setStatus(ChunkStatus.BIOMES);
        noise.fillFromNoise(Runnable::run, Blender.empty(), context.random(), manager, chunk).join();
        chunk.setStatus(ChunkStatus.NOISE);
        noise.buildSurface(chunk, new WorldGenerationContext(noise, height), context.random(), manager,
                biomes, biomeRegistry, Blender.empty());
        return chunk;
    }

    void record(int cell, BlockState base, BlockState shaped) {
        if (!shaped.isAir()) ground[cell] = shaped;
        if (base != shaped && !(base.isAir() && shaped.isAir())) changed.set(cell);
    }

    void install(ServerLevel level) {
        StructureCapture.requireWorkspace(level);
        var cursor = new BlockPos.MutableBlockPos();
        for (int i = 0; i < ground.length; i++) {
            if (ground[i] == null) continue;
            cursor.set(origin.getX() + i % width, origin.getY() + i / (width * depth), origin.getZ() + i / width % depth);
            level.setBlock(cursor, ground[i], Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
    }

    /** 只保留结构改动与紧贴新空腔的表面，不能把整块背景山石当成建筑。 */
    void retainStructure(StructureData data) {
        int plane = width * depth;
        var keep = (BitSet) changed.clone();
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
