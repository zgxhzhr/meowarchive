package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.CachedChunkBiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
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
            @Override public List<StructureStart> startsForStructure(int sectionX, int sectionZ, Predicate<Structure> filter) {
                return start != null && filter.test(start.getStructure()) ? List.of(start) : List.of();
            }
            @Override public List<StructureStart> startsForStructure(int sectionX, int sectionZ, Structure structure) {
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
        var factory = PalettedContainerFactory.create(access);
        var result = new StructureTerrain(box);
        var cursor = new BlockPos.MutableBlockPos();
        var biomes = context.biomes();
        for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
            for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
                var pos = new ChunkPos(cx, cz);
                var base = chunk(access, context, noise, height, pos, factory, empty);
                var shaped = chunk(access, context, noise, height, pos, factory, placed);
                for (int y = Math.max(box.minY(), height.getMinY()); y <= Math.min(box.maxY(), height.getMaxY()); y++) {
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

    private static ProtoChunk chunk(RegistryAccess access, StructureGeneration context, NoiseBasedChunkGenerator noise,
                                    LevelHeightAccessor height, ChunkPos pos, PalettedContainerFactory factory,
                                    StructureManager manager) {
        var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, factory, null);
        // 26.4 把群系拆成噪声群系与区块群系两步；表层材质规则读取区块群系，这里直接同步填充区块群系。
        var resolver = noise.getBiomeSource().createCachingResolver(context.random());
        chunk.fillBiomes(new CachedChunkBiomeResolver(chunk, resolver,
                BiomeManager.obfuscateSeed(context.seed())));
        chunk.setPersistedStatus(ChunkStatus.BIOMES);
        // 26.4 的 buildTerrain 不再接收 BiomeManager，地区域传 null 时雕刻改用噪声群系源取配置。
        noise.buildTerrain(chunk, Blender.empty(), context.random(), manager, null,
                noise.getBiomeSource().possibleBiomes()).join();
        chunk.setPersistedStatus(ChunkStatus.TERRAIN);
        // 26.4 在 buildTerrain 之后才统一初始化高度图，截取前手动补上这一步。
        Heightmap.primeHeightmaps(chunk, ChunkStatus.FINAL_HEIGHTMAPS);
        Heightmap.copyHeightmap(chunk, Heightmap.Types.WORLD_SURFACE, Heightmap.Types.WORLD_SURFACE_WG);
        Heightmap.copyHeightmap(chunk, Heightmap.Types.OCEAN_FLOOR, Heightmap.Types.OCEAN_FLOOR_WG);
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
