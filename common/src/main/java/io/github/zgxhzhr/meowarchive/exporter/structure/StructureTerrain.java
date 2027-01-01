package io.github.zgxhzhr.meowarchive.exporter.structure;

import it.unimi.dsi.fastutil.longs.LongArraySet;
import it.unimi.dsi.fastutil.longs.LongSet;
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
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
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

    static StructureFeatureManager manager(RegistryAccess access, StructureStart start) {
        // 1.18.2 的管理器有 registryAccess() 入口，父类会转发到世界；内存区块没有世界，
        // 这里返回本次生成使用的注册表，空/有起点管理器都不会解引用空世界。
        return new StructureFeatureManager(null, null, null) {
            @Override public RegistryAccess registryAccess() { return access; }

            @Override
            public List<StructureStart> startsForFeature(SectionPos pos,
                                                         Predicate<ConfiguredStructureFeature<?, ?>> filter) {
                return start != null && filter.test(start.getFeature()) ? List.of(start) : List.of();
            }

            @Override
            public List<StructureStart> startsForFeature(SectionPos pos, ConfiguredStructureFeature<?, ?> feature) {
                return start != null && feature == start.getFeature() ? List.of(start) : List.of();
            }

            @Override public boolean shouldGenerateFeatures() { return true; }

            @Override public boolean hasAnyStructureAt(BlockPos pos) { return start != null; }

            @Override
            public Map<ConfiguredStructureFeature<?, ?>, LongSet> getAllStructuresAt(BlockPos pos) {
                if (start == null) return Map.of();
                LongSet set = new LongArraySet(new long[]{start.getChunkPos().toLong()});
                return Map.of(start.getFeature(), set);
            }

            @Override
            public StructureCheckResult checkStructurePresence(ChunkPos pos, ConfiguredStructureFeature<?, ?> feature,
                                                               boolean load) {
                return start != null && start.getFeature() == feature && start.getChunkPos().equals(pos)
                        ? StructureCheckResult.START_PRESENT : StructureCheckResult.START_NOT_PRESENT;
            }

            @Override public void addReference(StructureStart value) { value.addReference(); }
        };
    }

    static boolean usesRegion(ChunkGenerator generator) {
        return !(generator instanceof NoiseBasedChunkGenerator) && generator.getClass() != FlatLevelSource.class
                && generator.getClass() != DebugLevelSource.class;
    }

    static StructureTerrain generate(RegistryAccess access, StructureGeneration context, BoundingBox box) {
        return generate(access, context, box, null, null);
    }

    static StructureTerrain generate(RegistryAccess access, StructureGeneration context, BoundingBox box,
                                     ServerLevel workspace, ServerLevel source) {
        ChunkGenerator generator = context.generator();
        // 1.18.2 的地表阶段必须经由 WorldGenRegion 读取群系/维度载体；
        // 离线测试没有已加载的 ServerLevel 时返回 null，由调用方回退到平台布局。
        if (generator instanceof NoiseBasedChunkGenerator) {
            if (context.level() == null) return null;
        } else if (!usesRegion(generator) || source == null || workspace == null) {
            return null;
        }
        LevelHeightAccessor height = context.height();
        StructureFeatureManager empty = manager(access, null);
        StructureFeatureManager placed = manager(access, context.start());
        boolean region = usesRegion(generator);
        StructureTerrain result = new StructureTerrain(box);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BiomeManager biomes = context.biomes();
        for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
            for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
                ChunkPos pos = new ChunkPos(cx, cz);
                ProtoChunk base = chunk(access, context, height, pos, empty, workspace, source);
                ProtoChunk shaped = chunk(access, context, height, pos, placed, workspace, source);
                // 自定义生成器可能在地表阶段按坐标塑形；另记地表前的实心位置，
                // 后续只比较空实变化，避免将普通草皮换色误认成建筑。
                BitSet solid = region ? occupancy(base, height, pos, box) : null;
                for (int y = Math.max(box.minY(), height.getMinBuildHeight());
                     y <= Math.min(box.maxY(), height.getMaxBuildHeight() - 1); y++) {
                    for (int z = Math.max(box.minZ(), cz << 4); z <= Math.min(box.maxZ(), pos.getMaxBlockZ()); z++) {
                        for (int x = Math.max(box.minX(), cx << 4); x <= Math.min(box.maxX(), pos.getMaxBlockX()); x++) {
                            cursor.set(x, y, z);
                            int cell = ((y - box.minY()) * result.depth + z - box.minZ()) * result.width + x - box.minX();
                            result.record(cell, base.getBlockState(cursor), shaped.getBlockState(cursor));
                            if (solid != null) result.recordSurface(cell, solid.get(localIndex(x, y, z, height)));
                        }
                    }
                }
            }
        }
        BoundingBox bounds = context.start().getBoundingBox();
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
        if (i < 0 || i >= ground.length) return;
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
        BitSet pending = (BitSet) candidates.clone();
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
        return ((y - height.getMinBuildHeight()) << 8) | ((z & 15) << 4) | (x & 15);
    }

    private static BitSet occupancy(ProtoChunk chunk, LevelHeightAccessor height, ChunkPos pos, BoundingBox box) {
        BitSet solid = new BitSet();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int y = Math.max(box.minY(), height.getMinBuildHeight());
             y <= Math.min(box.maxY(), height.getMaxBuildHeight() - 1); y++) {
            for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
                for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) {
                    if (!chunk.getBlockState(cursor.set(x, y, z)).isAir()) solid.set(localIndex(x, y, z, height));
                }
            }
        }
        return solid;
    }

    private static ProtoChunk chunk(RegistryAccess access, StructureGeneration context, LevelHeightAccessor height,
                                    ChunkPos pos, StructureFeatureManager manager,
                                    ServerLevel workspace, ServerLevel source) {
        Registry<Biome> biomeRegistry = access.registryOrThrow(Registry.BIOME_REGISTRY);
        ChunkGenerator generator = context.generator();
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, biomeRegistry, null);
        if (generator instanceof NoiseBasedChunkGenerator noise) {
            BiomeSource biomeSource = noise.getBiomeSource();
            Climate.Sampler sampler = noise.climateSampler();
            BiomeManager biomes = context.biomes();
            chunk.fillBiomesFromNoise(biomeSource, sampler);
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
                    return biomeSource.getNoiseBiome(x, y, z, sampler);
                }

                @Override
                public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
                    return biomeSource.getNoiseBiome(x, y, z, sampler);
                }
            };
            noise.buildSurface(region, manager, chunk);
        } else {
            generator.createBiomes(biomeRegistry, Runnable::run, Blender.empty(), manager, chunk).join();
            chunk.setStatus(ChunkStatus.BIOMES);
            generator.fillFromNoise(Runnable::run, Blender.empty(), manager, chunk).join();
            chunk.setStatus(ChunkStatus.NOISE);
            generator.buildSurface(StructureRegion.surface(workspace, source, context.biomes(), chunk), manager, chunk);
        }
        chunk.setStatus(ChunkStatus.SURFACE);
        return chunk;
    }

    static LevelHeightAccessor terrainHeight(ChunkGenerator generator, LevelHeightAccessor source) {
        if (generator instanceof NoiseBasedChunkGenerator noise) {
            var settings = StructureGeneration.settingsOf(noise, null);
            if (settings != null) {
                var value = settings.value();
                var noiseSettings = value.noiseSettings();
                return LevelHeightAccessor.create(noiseSettings.minY(), noiseSettings.height());
            }
        }
        if (!usesRegion(generator) || source == null) return null;
        return LevelHeightAccessor.create(source.getMinBuildHeight(), source.getHeight());
    }

    static ProtoChunk terrainChunk(RegistryAccess access, StructureGeneration context, LevelHeightAccessor height,
                                   ChunkPos pos, StructureFeatureManager manager,
                                   ServerLevel workspace, ServerLevel sourceLevel) {
        return chunk(access, context, height, pos, manager, workspace, sourceLevel);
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
        retainStructure(data, null);
    }

    void retainStructure(StructureData data, StructureComparison comparison) {
        int plane = width * depth;
        BitSet keep = (BitSet) changed.clone();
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
}
