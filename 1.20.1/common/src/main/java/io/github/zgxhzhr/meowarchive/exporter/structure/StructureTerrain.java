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
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;

import java.util.BitSet;
import java.util.List;
import java.util.function.Predicate;

/** 同一随机状态分别运行有、无本次结构的噪声阶段，找出模组塑造的山体和挖出的空腔。 */
final class StructureTerrain {
    private final BlockState[] ground;
    private final BitSet changed = new BitSet();
    private final BitSet surfaceFill = new BitSet();
    private final int width, depth;
    private final BlockPos origin;

    StructureTerrain(BoundingBox box) {
        width = box.getXSpan();
        depth = box.getZSpan();
        origin = new BlockPos(box.minX(), box.minY(), box.minZ());
        ground = new BlockState[width * depth * box.getYSpan()];
    }

    static StructureManager manager(RegistryAccess access, StructureStart start) {
        return new StructureManager(null, null, null) {
            // 噪声钩子可能在筛选结构时查询注册表。内存区块没有可供父类转发的世界。
            @Override public RegistryAccess registryAccess() { return access; }

            @Override public List<StructureStart> startsForStructure(ChunkPos pos, Predicate<Structure> filter) {
                return start != null && filter.test(start.getStructure()) ? List.of(start) : List.of();
            }
            @Override public List<StructureStart> startsForStructure(SectionPos pos, Structure structure) {
                return start != null && structure == start.getStructure() ? List.of(start) : List.of();
            }
        };
    }

    static StructureTerrain generate(RegistryAccess access, StructureGeneration context, BoundingBox box) {
        return generate(access, context, box, null, null);
    }

    static boolean useBurial(Structure structure, ChunkGenerator generator) {
        // 不匹配的辅助群系只提供地下基质。把主世界的山体包到异维度迷宫外面会遮住整座建筑。
        return structure.terrainAdaptation() != TerrainAdjustment.BURY
                || generator.getBiomeSource().possibleBiomes().stream().anyMatch(structure.biomes()::contains);
    }

    static boolean usesRegion(ChunkGenerator generator) {
        return !(generator instanceof NoiseBasedChunkGenerator) && generator.getClass() != FlatLevelSource.class
                && generator.getClass() != DebugLevelSource.class;
    }

    static StructureTerrain generate(RegistryAccess access, StructureGeneration context, BoundingBox box,
                                     ServerLevel workspace, ServerLevel source) {
        var generator = context.generator();
        LevelHeightAccessor height;
        if (generator instanceof NoiseBasedChunkGenerator noise) {
            var settings = noise.generatorSettings().value().noiseSettings();
            height = LevelHeightAccessor.create(settings.minY(), settings.height());
        } else {
            if (!usesRegion(generator) || source == null || workspace == null) return null;
            height = LevelHeightAccessor.create(source.getMinBuildHeight(), source.getHeight());
        }
        var empty = manager(access, null);
        var placed = manager(access, context.start());
        boolean shape = useBurial(context.start().getStructure(), generator);
        var result = new StructureTerrain(box);
        var cursor = new BlockPos.MutableBlockPos();
        var biomes = context.biomes();
        for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
            for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
                var pos = new ChunkPos(cx, cz);
                var base = noiseChunk(access, context, height, pos, empty);
                var shaped = shape ? noiseChunk(access, context, height, pos, placed) : base;
                // 部分生成器在地表阶段按坐标塑形，即使没有结构起点也会生成同一洞穴。
                // 另记地表前的实心位置，后续只比较空实变化，避免将普通草皮换色误认成建筑。
                BitSet solid = shape && usesRegion(generator) ? occupancy(base, height, pos, box) : null;
                surface(access, context, base, height, biomes, empty, workspace, source);
                if (shape) surface(access, context, shaped, height, biomes, placed, workspace, source);
                for (int y = Math.max(box.minY(), height.getMinBuildHeight()); y <= Math.min(box.maxY(), height.getMaxBuildHeight() - 1); y++) {
                    for (int z = Math.max(box.minZ(), cz << 4); z <= Math.min(box.maxZ(), pos.getMaxBlockZ()); z++) {
                        for (int x = Math.max(box.minX(), cx << 4); x <= Math.min(box.maxX(), pos.getMaxBlockX()); x++) {
                            cursor.set(x, y, z);
                            int cell = ((y - box.minY()) * result.depth + z - box.minZ()) * result.width + x - box.minX();
                            var state = shaped.getBlockState(cursor);
                            result.record(cell, base.getBlockState(cursor), state);
                            if (solid != null) result.recordSurface(cell, solid.get(localIndex(x, y, z, height)));
                        }
                    }
                }
            }
        }
        var bounds = context.start().getBoundingBox();
        if (box.minX() < bounds.minX() && box.maxX() > bounds.maxX()
                && box.minZ() < bounds.minZ() && box.maxZ() > bounds.maxZ()) {
            result.excludeBackground();
        }
        return result;
    }

    void recordSurface(int cell, boolean wasSolid) {
        if (changed.get(cell)) return; // 有无起点确实改变了这一格，不能作为环境层剔除。
        if (ground[cell] == null) {
            if (wasSolid) changed.set(cell);
        } else if (!wasSolid) {
            surfaceFill.set(cell);
            changed.set(cell);
        }
    }

    // 两次地表生成都出现的新增实体若连通到工作区相对两端，通常是跨区块的环境层。
    // 仍安装它供部件定位，读回时才排除。仅沿六面相邻格遍历，洞壁和局部隆起保留。
    void excludeBackground() {
        int plane = width * depth;
        var pending = (BitSet) surfaceFill.clone();
        int[] queue = new int[Math.min(1024, pending.cardinality())];
        for (int first = pending.nextSetBit(0); first >= 0; first = pending.nextSetBit(first + 1)) {
            int x0 = first % width, z0 = first / width % depth;
            if (x0 != 0 && z0 != 0) continue;
            int end = 1, edges = 0;
            queue[0] = first;
            pending.clear(first);
            for (int head = 0; head < end; head++) {
                int i = queue[head], x = i % width, z = i / width % depth;
                if (x == 0) edges |= 1;
                if (x == width - 1) edges |= 2;
                if (z == 0) edges |= 4;
                if (z == depth - 1) edges |= 8;
                if (end + 6 > queue.length) queue = java.util.Arrays.copyOf(queue, Math.max(16, queue.length * 2));
                if (x > 0) end = enqueue(pending, queue, end, i - 1);
                if (x + 1 < width) end = enqueue(pending, queue, end, i + 1);
                if (z > 0) end = enqueue(pending, queue, end, i - width);
                if (z + 1 < depth) end = enqueue(pending, queue, end, i + width);
                if (i >= plane) end = enqueue(pending, queue, end, i - plane);
                if (i + plane < ground.length) end = enqueue(pending, queue, end, i + plane);
            }
            if ((edges & 3) == 3 || (edges & 12) == 12) {
                for (int k = 0; k < end; k++) changed.clear(queue[k]);
            }
        }
    }

    private static int enqueue(BitSet pending, int[] queue, int end, int index) {
        if (pending.get(index)) {
            pending.clear(index);
            queue[end++] = index;
        }
        return end;
    }

    private static int localIndex(int x, int y, int z, LevelHeightAccessor height) {
        return ((y - height.getMinBuildHeight()) << 8) | ((z & 15) << 4) | (x & 15);
    }

    private static BitSet occupancy(ProtoChunk chunk, LevelHeightAccessor height, ChunkPos pos, BoundingBox box) {
        var solid = new BitSet();
        var cursor = new BlockPos.MutableBlockPos();
        for (int y = Math.max(box.minY(), height.getMinBuildHeight()); y <= Math.min(box.maxY(), height.getMaxBuildHeight() - 1); y++) {
            for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
                for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) {
                    if (!chunk.getBlockState(cursor.set(x, y, z)).isAir()) solid.set(localIndex(x, y, z, height));
                }
            }
        }
        return solid;
    }

    private static ProtoChunk noiseChunk(RegistryAccess access, StructureGeneration context,
                                         LevelHeightAccessor height, ChunkPos pos, StructureManager manager) {
        var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, access.registryOrThrow(Registries.BIOME), null);
        var generator = context.generator();
        generator.createBiomes(Runnable::run, context.random(), Blender.empty(), manager, chunk).join();
        chunk.setStatus(ChunkStatus.BIOMES);
        generator.fillFromNoise(Runnable::run, Blender.empty(), context.random(), manager, chunk).join();
        chunk.setStatus(ChunkStatus.NOISE);
        return chunk;
    }

    private static void surface(RegistryAccess access, StructureGeneration context, ProtoChunk chunk,
                                LevelHeightAccessor height, BiomeManager biomes, StructureManager manager,
                                ServerLevel workspace, ServerLevel source) {
        if (context.generator() instanceof NoiseBasedChunkGenerator noise) {
            noise.buildSurface(chunk, new WorldGenerationContext(noise, height), context.random(), manager,
                    biomes, access.registryOrThrow(Registries.BIOME), Blender.empty());
        } else {
            context.generator().buildSurface(StructureRegion.surface(workspace, source, biomes, chunk),
                    manager, context.random(), chunk);
        }
        chunk.setStatus(ChunkStatus.SURFACE);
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
            } else if (changed.get(i) || (ground[i] != null && !surfaceFill.get(i))) {
                if (i % width > 0) keep.set(i - 1);
                if (i % width + 1 < width) keep.set(i + 1);
                if (i / width % depth > 0) keep.set(i - width);
                if (i / width % depth + 1 < depth) keep.set(i + width);
                if (i >= plane) keep.set(i - plane);
                if (i + plane < ground.length) keep.set(i + plane);
            }
        }
        // 建筑挖掉环境层时，不在洞口边缘残留一圈树冠。覆盖环境层的新方块仍然保留。
        for (int i = 0; i < ground.length; i++) {
            if (data.cells[i] >= 0 && (!keep.get(i) || (surfaceFill.get(i) && !changed.get(i)
                    && data.states.get(data.cells[i]) == ground[i]))) {
                data.cells[i] = -1;
                data.nonAirCount--;
                if (!data.blockEntities.isEmpty()) data.blockEntities.remove(i);
            }
        }
    }
}
