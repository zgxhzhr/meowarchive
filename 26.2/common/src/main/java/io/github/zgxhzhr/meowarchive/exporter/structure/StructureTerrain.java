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
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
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
    private final BitSet placed = new BitSet();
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
        var height = terrainHeight(generator, source);
        if (height == null || (usesRegion(generator) && workspace == null)) return null;
        var empty = manager(access, null);
        var placed = manager(access, context.start());
        boolean shape = useBurial(context.start().getStructure(), generator);
        var factory = PalettedContainerFactory.create(access);
        var result = new StructureTerrain(box);
        var cursor = new BlockPos.MutableBlockPos();
        var biomes = context.biomes();
        for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
            for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
                var pos = new ChunkPos(cx, cz);
                var base = noiseChunk(access, context, height, pos, factory, empty);
                var shaped = shape ? noiseChunk(access, context, height, pos, factory, placed) : base;
                // 部分生成器在地表阶段按坐标塑形，即使没有结构起点也会生成同一洞穴。
                // 另记地表前的实心位置，后续只比较空实变化，避免将普通草皮换色误认成建筑。
                BitSet solid = shape && usesRegion(generator) ? occupancy(base, height, pos, box) : null;
                surface(access, context, base, height, biomes, empty, workspace, source);
                if (shape) surface(access, context, shaped, height, biomes, placed, workspace, source);
                for (int y = Math.max(box.minY(), height.getMinY()); y <= Math.min(box.maxY(), height.getMaxY()); y++) {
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

    void recordPlacement(BlockPos pos, BlockState state) {
        // StructureRegion 已按工作区边界裁剪。保留模板主动写入但和原地形相同的地板。
        int i = ((pos.getY() - origin.getY()) * depth + pos.getZ() - origin.getZ()) * width
                + pos.getX() - origin.getX();
        placed.set(i, !state.isAir());
    }

    // 两次地表生成都出现的新增实体若连通到工作区相对两端，通常是跨区块的环境层。
    // 仍安装它供部件定位，读回时才排除。仅沿六面相邻格遍历，洞壁和局部隆起保留。
    void excludeBackground() {
        filterComponents(surfaceFill, changed, null);
    }

    // 背景筛选只检查跨区连通层。地基筛选只去掉与任何实际部件都不连通的地形。
    private void filterComponents(BitSet candidates, BitSet keep, BitSet anchors) {
        int plane = width * depth;
        var pending = (BitSet) candidates.clone();
        int[] queue = new int[Math.min(1024, pending.cardinality())];
        for (int first = pending.nextSetBit(0); first >= 0; first = pending.nextSetBit(first + 1)) {
            int x0 = first % width, z0 = first / width % depth;
            if (anchors == null && x0 != 0 && z0 != 0) continue;
            int end = 1, edges = 0;
            boolean attached = false;
            queue[0] = first;
            pending.clear(first);
            for (int head = 0; head < end; head++) {
                int i = queue[head], x = i % width, z = i / width % depth;
                if (anchors != null && anchors.get(i)) attached = true;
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
            boolean spans = (edges & 3) == 3 || (edges & 12) == 12;
            if (anchors == null ? spans : !attached) {
                for (int k = 0; k < end; k++) keep.clear(queue[k]);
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
        return ((y - height.getMinY()) << 8) | ((z & 15) << 4) | (x & 15);
    }

    private static BitSet occupancy(ProtoChunk chunk, LevelHeightAccessor height, ChunkPos pos, BoundingBox box) {
        var solid = new BitSet();
        var cursor = new BlockPos.MutableBlockPos();
        for (int y = Math.max(box.minY(), height.getMinY()); y <= Math.min(box.maxY(), height.getMaxY()); y++) {
            for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
                for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) {
                    if (!chunk.getBlockState(cursor.set(x, y, z)).isAir()) solid.set(localIndex(x, y, z, height));
                }
            }
        }
        return solid;
    }

    static LevelHeightAccessor terrainHeight(ChunkGenerator generator, LevelHeightAccessor source) {
        if (generator instanceof NoiseBasedChunkGenerator noise) {
            var settings = noise.generatorSettings().value().noiseSettings();
            return LevelHeightAccessor.create(settings.minY(), settings.height());
        }
        if (!usesRegion(generator) || source == null) return null;
        return LevelHeightAccessor.create(source.getMinY(), source.getHeight());
    }

    /** 按需背景用：噪声 + 地表与该版本密集地形路径保持一致。 */
    static ProtoChunk terrainChunk(RegistryAccess access, StructureGeneration context, LevelHeightAccessor height,
                                   ChunkPos pos, PalettedContainerFactory factory, StructureManager manager,
                                   ServerLevel workspace, ServerLevel sourceLevel) {
        var chunk = noiseChunk(access, context, height, pos, factory, manager);
        surface(access, context, chunk, height, context.biomes(), manager, workspace, sourceLevel);
        return chunk;
    }

    private static ProtoChunk noiseChunk(RegistryAccess access, StructureGeneration context,
                                         LevelHeightAccessor height, ChunkPos pos,
                                         PalettedContainerFactory factory, StructureManager manager) {
        var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, factory, null);
        var generator = context.generator();
        if (generator instanceof NoiseBasedChunkGenerator noise) {
            chunk.fillBiomesFromNoise(noise.getBiomeSource(), context.random().sampler());
            chunk.setPersistedStatus(ChunkStatus.BIOMES);
            noise.fillFromNoise(Blender.empty(), context.random(), manager, chunk).join();
            chunk.setPersistedStatus(ChunkStatus.NOISE);
        } else {
            generator.createBiomes(context.random(), Blender.empty(), manager, chunk).join();
            chunk.setPersistedStatus(ChunkStatus.BIOMES);
            generator.fillFromNoise(Blender.empty(), context.random(), manager, chunk).join();
            chunk.setPersistedStatus(ChunkStatus.NOISE);
        }
        return chunk;
    }

    private static void surface(RegistryAccess access, StructureGeneration context, ProtoChunk chunk,
                                LevelHeightAccessor height, BiomeManager biomes, StructureManager manager,
                                ServerLevel workspace, ServerLevel source) {
        if (context.generator() instanceof NoiseBasedChunkGenerator noise) {
            noise.buildSurface(chunk, new WorldGenerationContext(noise, height), context.random(), manager,
                    biomes, Blender.empty(), noise.getBiomeSource().possibleBiomes());
        } else {
            context.generator().buildSurface(StructureRegion.surface(workspace, source, biomes, chunk),
                    manager, context.random(), chunk);
        }
        chunk.setPersistedStatus(ChunkStatus.SURFACE);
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
        retainStructure(data, TerrainAdjustment.NONE);
    }

    void retainStructure(StructureData data, TerrainAdjustment adjustment) {
        retainStructure(data, adjustment, null);
    }

    void retainStructure(StructureData data, TerrainAdjustment adjustment, StructureComparison comparison) {
        int plane = width * depth;
        var keep = (BitSet) changed.clone();
        for (int i = 0; i < ground.length; i++) {
            int state = data.cell(i);
            if (state >= 0) {
                if (data.states.get(state) != ground[i] || data.blockEntities.containsKey(i)) placed.set(i);
            } else if (changed.get(i) || (ground[i] != null && !surfaceFill.get(i))) {
                if (i % width > 0) keep.set(i - 1);
                if (i % width + 1 < width) keep.set(i + 1);
                if (i / width % depth > 0) keep.set(i - width);
                if (i / width % depth + 1 < depth) keep.set(i + width);
                if (i >= plane) keep.set(i - plane);
                if (i + plane < ground.length) keep.set(i + plane);
            }
        }
        keep.or(placed);
        for (int i = keep.nextSetBit(0); i >= 0; i = keep.nextSetBit(i + 1)) {
            if (data.cell(i) < 0 || (surfaceFill.get(i) && !changed.get(i) && !placed.get(i))) keep.clear(i);
        }
        if (adjustment == TerrainAdjustment.BEARD_THIN || adjustment == TerrainAdjustment.BEARD_BOX) {
            retainLevelSurface(keep, data);
            if (placed.intersects(keep)) filterComponents(keep, keep, placed);
        }
        // 最后再保护重合格，不能让一格同材质地板把整片相邻环境层也带回来。
        if (comparison != null) comparison.protect(keep);
        for (int i = 0; i < ground.length; i++) {
            if (data.cell(i) >= 0 && !keep.get(i)) {
                data.setCell(i, -1);
                data.nonAirCount--;
                if (!data.blockEntities.isEmpty()) data.blockEntities.remove(i);
            }
        }
    }

    /** 保留平整场地内本来就等高的地面。只取快照中实际存在、露天且横纵都被同层地面夹住的格子。 */
    private void retainLevelSurface(BitSet keep, StructureData data) {
        int plane = width * depth;
        var rows = new BitSet();
        for (int bottom = 0; bottom + plane < ground.length; bottom += plane) {
            int first = keep.nextSetBit(bottom);
            if (first < 0) break;
            if (first >= bottom + plane) continue;
            for (int z = 0; z < depth; z++) {
                int start = bottom + z * width;
                span(keep, data, start, width, 1, rows, null);
            }
            for (int x = 0; x < width; x++) {
                span(keep, data, bottom + x, depth, width, keep, rows);
            }
        }
    }

    private void span(BitSet keep, StructureData data, int start, int length, int step, BitSet out, BitSet rows) {
        int last = -1;
        for (int n = 0, i = start; n < length; n++, i += step) {
            if (ground[i] == null || data.cell(i) < 0 || data.cell(i + width * depth) >= 0
                    || (surfaceFill.get(i) && !changed.get(i))) {
                last = -1;
                continue;
            }
            if (!keep.get(i)) continue;
            if (last >= 0) {
                for (int j = last + step; j < i; j += step) {
                    if (rows == null || rows.get(j)) out.set(j);
                }
            }
            last = i;
        }
    }
}
