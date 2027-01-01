package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 在同一随机状态与位置分别运行有、无本次结构的内存噪声与地表阶段，找出模组塑造的山体、
 * 填平的地基和挖出的空腔。
 *
 * <p>1.15.2 的 {@link NoiseBasedChunkGenerator#fillFromNoise} 会按区块的
 * {@code getReferencesForFeature} 查询结构起点，并按拼图件的 RIGID 投影与连接点做地形贴合；
 * 因此替身 {@link LevelAccessor} 只在内存区块缓存里返回带本次起点的区块，绝不触碰真实维度。
 * 1.15.2 的 {@code buildSurfaceAndBedrock(WorldGenRegion, ChunkAccess)} 需要一个真实
 * {@link ServerLevel} 作为 {@link WorldGenRegion} 载体（构造函数会读取种子、海平面与维度设置），
 * 因此离线没有世界时不伪造地形，直接返回 null 由调用方回退到平台布局。
 */
final class StructureTerrain {
    private final BlockState[] ground;
    private final BitSet changed = new BitSet();
    private final BitSet surfaceFill = new BitSet();
    private final BitSet placed = new BitSet();
    /** 是否真的经过记录放置阶段；合成测试未记录放置时不能凭空做地基连通筛选。 */
    private boolean recorded;
    private final int width;
    private final int depth;
    private final BlockPos origin;

    StructureTerrain(BoundingBox box) {
        width = box.getXSpan();
        depth = box.getZSpan();
        origin = new BlockPos(box.x0, box.y0, box.z0);
        ground = new BlockState[width * depth * box.getYSpan()];
    }

    /** 非噪声生成器在地表阶段按坐标塑形；平坦与调试生成器不参与对比。 */
    static boolean usesRegion(ChunkGenerator<?> generator) {
        return !(generator instanceof NoiseBasedChunkGenerator)
                && generator.getClass() != FlatLevelSource.class
                && generator.getClass() != DebugLevelSource.class;
    }

    /** 只按包围盒建空表，供单元测试直接注入 base/shaped 对比结果。 */
    static StructureTerrain generate(StructureGeneration context, BoundingBox box) {
        ChunkGenerator<?> generator = context.generator();
        LevelAccessor delegate = context.level();
        // 1.15.2 地表阶段只能通过真实 ServerLevel 构造 WorldGenRegion；没有世界时不做替代。
        if (generator == null || !(delegate instanceof ServerLevel)) {
            return null;
        }
        boolean region = usesRegion(generator);
        if (!(generator instanceof NoiseBasedChunkGenerator) && !region) {
            return null;
        }
        ServerLevel serverLevel = (ServerLevel) delegate;
        StructureTerrain result = new StructureTerrain(box);
        int minCX = box.x0 >> 4;
        int maxCX = box.x1 >> 4;
        int minCZ = box.z0 >> 4;
        int maxCZ = box.z1 >> 4;
        List<ProtoChunk> base = createChunks(generator, minCX, maxCX, minCZ, maxCZ);
        LevelAccessor baseView = view(delegate, base, null, null);
        for (ProtoChunk chunk : base) {
            generator.fillFromNoise(baseView, chunk);
            chunk.setStatus(ChunkStatus.NOISE);
        }
        // 部分生成器在地表阶段按坐标塑形，即使没有结构起点也会生成同一洞穴。
        // 另记地表前的实心位置，后续只比较空实变化，避免将普通草皮换色误认成建筑。
        Map<Long, BitSet> solidByChunk = null;
        if (region) {
            solidByChunk = new LinkedHashMap<Long, BitSet>();
            for (ProtoChunk chunk : base) {
                ChunkPos pos = chunk.getPos();
                solidByChunk.put(ChunkPos.asLong(pos.x, pos.z), occupancy(chunk, box));
            }
        }
        for (ProtoChunk chunk : base) {
            generator.buildSurfaceAndBedrock(region(serverLevel, generator, chunk), chunk);
            chunk.setStatus(ChunkStatus.SURFACE);
        }

        List<ProtoChunk> shaped = createChunks(generator, minCX, maxCX, minCZ, maxCZ);
        Map<Long, ProtoChunk> shapedByKey = index(shaped);
        StructureStart start = context.start();
        String featureName = null;
        if (start != null && start.getFeature() != null && start.isValid() && !start.getPieces().isEmpty()) {
            featureName = start.getFeature().getFeatureName();
            long startKey = ChunkPos.asLong(start.getChunkX(), start.getChunkZ());
            ProtoChunk startChunk = shapedByKey.get(startKey);
            if (startChunk != null) {
                startChunk.setStartForFeature(featureName, start);
            }
            // 起点区块不在放置范围内时由替身 view 在按引用查询时提供只带起点的占位区块。
            for (ProtoChunk chunk : shaped) {
                ChunkPos pos = chunk.getPos();
                if (start.getBoundingBox().intersects(pos.getMinBlockX(), pos.getMinBlockZ(),
                        pos.getMinBlockX() + 15, pos.getMinBlockZ() + 15)) {
                    chunk.addReferenceForFeature(featureName, startKey);
                }
            }
        }
        LevelAccessor shapedView = view(delegate, shaped, featureName, start);
        for (ProtoChunk chunk : shaped) {
            generator.fillFromNoise(shapedView, chunk);
            chunk.setStatus(ChunkStatus.NOISE);
        }
        for (ProtoChunk chunk : shaped) {
            generator.buildSurfaceAndBedrock(region(serverLevel, generator, chunk), chunk);
            chunk.setStatus(ChunkStatus.SURFACE);
        }

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int yMin = Math.max(box.y0, 0);
        int yMax = Math.min(box.y1, 255);
        for (int i = 0; i < base.size(); i++) {
            ProtoChunk baseChunk = base.get(i);
            ProtoChunk shapedChunk = shaped.get(i);
            ChunkPos pos = shapedChunk.getPos();
            BitSet solid = solidByChunk == null ? null
                    : solidByChunk.get(ChunkPos.asLong(pos.x, pos.z));
            int xMin = Math.max(box.x0, pos.getMinBlockX());
            int xMax = Math.min(box.x1, pos.getMinBlockX() + 15);
            int zMin = Math.max(box.z0, pos.getMinBlockZ());
            int zMax = Math.min(box.z1, pos.getMinBlockZ() + 15);
            if (xMin > xMax || zMin > zMax) {
                continue;
            }
            for (int y = yMin; y <= yMax; y++) {
                for (int z = zMin; z <= zMax; z++) {
                    for (int x = xMin; x <= xMax; x++) {
                        cursor.set(x, y, z);
                        int cell = ((y - box.y0) * result.depth + z - box.z0) * result.width + x - box.x0;
                        result.record(cell, baseChunk.getBlockState(cursor), shapedChunk.getBlockState(cursor));
                        if (solid != null) {
                            result.recordSurface(cell, solid.get(localIndex(x, y, z)));
                        }
                    }
                }
            }
        }
        if (start != null && start.getBoundingBox() != null) {
            BoundingBox bounds = start.getBoundingBox();
            if (box.x0 < bounds.x0 && box.x1 > bounds.x1 && box.z0 < bounds.z0 && box.z1 > bounds.z1) {
                result.excludeBackground();
            }
        }
        return result;
    }

    /**
     * 1.15.2 的地表规则只通过 {@code WorldGenRegion#getBiome} 取群系；把群系查询重定向到本次
     * 生成器的群系源，不读取玩家所在真实维度的群系或区块。
     */
    private static WorldGenRegion region(ServerLevel level, final ChunkGenerator<?> generator,
                                         ProtoChunk chunk) {
        return new WorldGenRegion(level, Collections.<ChunkAccess>singletonList(chunk)) {
            @Override
            public Biome getUncachedNoiseBiome(int x, int y, int z) {
                return generator.getBiomeSource().getNoiseBiome(x, y, z);
            }
        };
    }

    private static List<ProtoChunk> createChunks(ChunkGenerator<?> generator,
                                                 int minCX, int maxCX, int minCZ, int maxCZ) {
        List<ProtoChunk> out = new ArrayList<ProtoChunk>();
        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                ProtoChunk chunk = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY);
                generator.createBiomes(chunk);
                chunk.setStatus(ChunkStatus.BIOMES);
                out.add(chunk);
            }
        }
        return out;
    }

    private static Map<Long, ProtoChunk> index(List<ProtoChunk> chunks) {
        Map<Long, ProtoChunk> out = new LinkedHashMap<Long, ProtoChunk>();
        for (ProtoChunk chunk : chunks) {
            out.put(ChunkPos.asLong(chunk.getPos().x, chunk.getPos().z), chunk);
        }
        return out;
    }

    /**
     * 只读替身：除区块查询走内存缓存外全部转给真实维度。绝不创建/加载真实区块，也不写入。
     */
    private static LevelAccessor view(final LevelAccessor delegate, final List<ProtoChunk> chunks,
                                      final String featureName, final StructureStart start) {
        final Map<Long, ProtoChunk> cache = index(chunks);
        return (LevelAccessor) Proxy.newProxyInstance(LevelAccessor.class.getClassLoader(),
                new Class<?>[]{LevelAccessor.class}, new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        if ("getChunk".equals(method.getName()) && args != null
                                && (args.length == 2 || args.length == 4)) {
                            int x = (Integer) args[0];
                            int z = (Integer) args[1];
                            long key = ChunkPos.asLong(x, z);
                            ProtoChunk chunk = cache.get(key);
                            if (chunk != null) {
                                return chunk;
                            }
                            if (start != null && x == start.getChunkX() && z == start.getChunkZ()) {
                                ProtoChunk holder = new ProtoChunk(new ChunkPos(x, z), UpgradeData.EMPTY);
                                if (featureName != null) {
                                    holder.setStartForFeature(featureName, start);
                                }
                                cache.put(key, holder);
                                return holder;
                            }
                            // 地形阶段只应为带引用的区块取起点；这里给空占位，避免触碰真实世界。
                            ProtoChunk empty = new ProtoChunk(new ChunkPos(x, z), UpgradeData.EMPTY);
                            cache.put(key, empty);
                            return empty;
                        }
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    }
                });
    }

    /** 记录结构放置期间主动写入的格子；只调整记录，不触发任何世界更新。 */
    LevelAccessor recordingView(final LevelAccessor delegate) {
        return (LevelAccessor) Proxy.newProxyInstance(LevelAccessor.class.getClassLoader(),
                new Class<?>[]{LevelAccessor.class}, new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        Object result;
                        try {
                            result = method.invoke(delegate, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                        if ("setBlock".equals(method.getName()) && args != null && args.length >= 2
                                && args[0] instanceof BlockPos && args[1] instanceof BlockState) {
                            recordPlacement((BlockPos) args[0], (BlockState) args[1]);
                        }
                        return result;
                    }
                });
    }

    private static int localIndex(int x, int y, int z) {
        return (y << 8) | ((z & 15) << 4) | (x & 15);
    }

    private static BitSet occupancy(ProtoChunk chunk, BoundingBox box) {
        BitSet solid = new BitSet();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        ChunkPos pos = chunk.getPos();
        for (int y = Math.max(box.y0, 0); y <= Math.min(box.y1, 255); y++) {
            for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
                for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) {
                    if (!chunk.getBlockState(cursor.set(x, y, z)).isAir()) {
                        solid.set(localIndex(x, y, z));
                    }
                }
            }
        }
        return solid;
    }

    static boolean hasTerrainHeight(ChunkGenerator generator, StructureGeneration context) {
        return generator instanceof NoiseBasedChunkGenerator
                || (usesRegion(generator) && context != null && context.level() != null);
    }

    static ProtoChunk terrainChunk(StructureGeneration context, ChunkPos pos,
                                   ServerLevel workspace, ServerLevel sourceLevel) {
        ChunkGenerator<?> generator = context.generator();
        ServerLevel level = sourceLevel != null ? sourceLevel : workspace;
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY);
        generator.createBiomes(chunk);
        chunk.setStatus(ChunkStatus.BIOMES);
        LevelAccessor noiseView = view(level, Collections.<ProtoChunk>singletonList(chunk), null, null);
        generator.fillFromNoise(noiseView, chunk);
        chunk.setStatus(ChunkStatus.NOISE);
        if (level != null) {
            generator.buildSurfaceAndBedrock(region(level, generator, chunk), chunk);
            chunk.setStatus(ChunkStatus.SURFACE);
        }
        return chunk;
    }

    void record(int cell, BlockState base, BlockState shaped) {
        if (!shaped.isAir()) {
            ground[cell] = shaped;
        }
        if (base != shaped && !(base.isAir() && shaped.isAir())) {
            changed.set(cell);
        }
    }

    void recordSurface(int cell, boolean wasSolid) {
        if (changed.get(cell)) {
            return; // 有无起点确实改变了这一格，不能作为环境层剔除。
        }
        if (ground[cell] == null) {
            if (wasSolid) {
                changed.set(cell);
            }
        } else if (!wasSolid) {
            surfaceFill.set(cell);
            changed.set(cell);
        }
    }

    void recordPlacement(BlockPos pos, BlockState state) {
        int x = pos.getX() - origin.getX();
        int y = pos.getY() - origin.getY();
        int z = pos.getZ() - origin.getZ();
        int height = width > 0 && depth > 0 ? ground.length / (width * depth) : 0;
        if (x < 0 || y < 0 || z < 0 || x >= width || y >= height || z >= depth) {
            return;
        }
        // 保留模板主动写入但和原地形相同的地板。
        recorded = true;
        placed.set(((y * depth + z) * width + x), !state.isAir());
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
            int x0 = first % width;
            int z0 = first / width % depth;
            if (anchors == null && x0 != 0 && z0 != 0) {
                continue;
            }
            int end = 1;
            int edges = 0;
            boolean attached = false;
            queue[0] = first;
            pending.clear(first);
            for (int head = 0; head < end; head++) {
                int i = queue[head];
                int x = i % width;
                int z = i / width % depth;
                if (anchors != null && anchors.get(i)) {
                    attached = true;
                }
                if (x == 0) edges |= 1;
                if (x == width - 1) edges |= 2;
                if (z == 0) edges |= 4;
                if (z == depth - 1) edges |= 8;
                if (end + 6 > queue.length) {
                    queue = java.util.Arrays.copyOf(queue, Math.max(16, queue.length * 2));
                }
                if (x > 0) end = enqueue(pending, queue, end, i - 1);
                if (x + 1 < width) end = enqueue(pending, queue, end, i + 1);
                if (z > 0) end = enqueue(pending, queue, end, i - width);
                if (z + 1 < depth) end = enqueue(pending, queue, end, i + width);
                if (i >= plane) end = enqueue(pending, queue, end, i - plane);
                if (i + plane < ground.length) end = enqueue(pending, queue, end, i + plane);
            }
            boolean spans = (edges & 3) == 3 || (edges & 12) == 12;
            if (anchors == null ? spans : !attached) {
                for (int k = 0; k < end; k++) {
                    keep.clear(queue[k]);
                }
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

    /** 重建后的原地表（仅 shaped 阶段非空气格），供回归测试核对实际重建结果。 */
    BlockState groundAt(int x, int y, int z) {
        int i = ((y - origin.getY()) * depth + z - origin.getZ()) * width + x - origin.getX();
        return i < 0 || i >= ground.length ? null : ground[i];
    }

    int groundCount() {
        int count = 0;
        for (BlockState state : ground) {
            if (state != null) {
                count++;
            }
        }
        return count;
    }

    boolean changedAt(int x, int y, int z) {
        int i = ((y - origin.getY()) * depth + z - origin.getZ()) * width + x - origin.getX();
        return i >= 0 && i < changed.length() && changed.get(i);
    }

    void install(ServerLevel level) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int i = 0; i < ground.length; i++) {
            if (ground[i] == null) {
                continue;
            }
            cursor.set(origin.getX() + i % width, origin.getY() + i / (width * depth),
                    origin.getZ() + i / width % depth);
            level.setBlock(cursor, ground[i], 2);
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
                if (data.states.get(state) != ground[i] || data.blockEntities.containsKey(i)) {
                    placed.set(i);
                }
            } else if (changed.get(i) || (ground[i] != null && !surfaceFill.get(i))) {
                if (i % width > 0) {
                    keep.set(i - 1);
                }
                if (i % width + 1 < width) {
                    keep.set(i + 1);
                }
                if (i / width % depth > 0) {
                    keep.set(i - width);
                }
                if (i / width % depth + 1 < depth) {
                    keep.set(i + width);
                }
                if (i >= plane) {
                    keep.set(i - plane);
                }
                if (i + plane < ground.length) {
                    keep.set(i + plane);
                }
            }
        }
        keep.or(placed);
        for (int i = keep.nextSetBit(0); i >= 0; i = keep.nextSetBit(i + 1)) {
            if (data.cells[i] < 0 || (surfaceFill.get(i) && !changed.get(i) && !placed.get(i))) {
                keep.clear(i);
            }
        }
        // 1.15.2 没有 TerrainAdjustment，无法按结构标记只对覆土型结构做地基筛选；
        // 本版噪声地形塑形只来自部件投影，因此把与所有实际部件都不连通的地形层统一剔除。
        if (recorded && placed.intersects(keep)) {
            filterComponents(keep, keep, placed);
        }
        // 最后再保护重合格，不能让一格同材质地板把整片相邻环境层也带回来。
        if (comparison != null) {
            comparison.protect(keep);
        }
        for (int i = 0; i < ground.length; i++) {
            if (data.cell(i) >= 0 && !keep.get(i)) {
                data.setCell(i, -1);
                data.nonAirCount--;
                if (!data.blockEntities.isEmpty()) {
                    data.blockEntities.remove(i);
                }
            }
        }
    }
}
