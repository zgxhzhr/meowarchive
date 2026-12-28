package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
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
    private final int width;
    private final int depth;
    private final BlockPos origin;

    StructureTerrain(BoundingBox box) {
        width = box.getXSpan();
        depth = box.getZSpan();
        origin = new BlockPos(box.x0, box.y0, box.z0);
        ground = new BlockState[width * depth * box.getYSpan()];
    }

    /** 只按包围盒建空表，供单元测试直接注入 base/shaped 对比结果。 */
    static StructureTerrain generate(StructureGeneration context, BoundingBox box) {
        if (!(context.generator() instanceof NoiseBasedChunkGenerator)) {
            return null;
        }
        LevelAccessor delegate = context.level();
        // 1.15.2 地表阶段只能通过真实 ServerLevel 构造 WorldGenRegion；没有世界时不做替代。
        if (!(delegate instanceof ServerLevel)) {
            return null;
        }
        ServerLevel serverLevel = (ServerLevel) delegate;
        @SuppressWarnings("unchecked")
        final NoiseBasedChunkGenerator<net.minecraft.world.level.levelgen.ChunkGeneratorSettings> noise =
                (NoiseBasedChunkGenerator<net.minecraft.world.level.levelgen.ChunkGeneratorSettings>) context.generator();
        StructureTerrain result = new StructureTerrain(box);
        int minCX = box.x0 >> 4;
        int maxCX = box.x1 >> 4;
        int minCZ = box.z0 >> 4;
        int maxCZ = box.z1 >> 4;
        List<ProtoChunk> base = createChunks(noise, minCX, maxCX, minCZ, maxCZ);
        LevelAccessor baseView = view(delegate, base, null, null);
        for (ProtoChunk chunk : base) {
            noise.fillFromNoise(baseView, chunk);
            chunk.setStatus(ChunkStatus.NOISE);
        }
        for (ProtoChunk chunk : base) {
            noise.buildSurfaceAndBedrock(region(serverLevel, noise, chunk), chunk);
            chunk.setStatus(ChunkStatus.SURFACE);
        }

        List<ProtoChunk> shaped = createChunks(noise, minCX, maxCX, minCZ, maxCZ);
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
            noise.fillFromNoise(shapedView, chunk);
            chunk.setStatus(ChunkStatus.NOISE);
        }
        for (ProtoChunk chunk : shaped) {
            noise.buildSurfaceAndBedrock(region(serverLevel, noise, chunk), chunk);
            chunk.setStatus(ChunkStatus.SURFACE);
        }

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int yMin = Math.max(box.y0, 0);
        int yMax = Math.min(box.y1, 255);
        for (int i = 0; i < base.size(); i++) {
            ProtoChunk baseChunk = base.get(i);
            ProtoChunk shapedChunk = shaped.get(i);
            ChunkPos pos = shapedChunk.getPos();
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
                    }
                }
            }
        }
        return result;
    }

    /**
     * 1.15.2 的地表规则只通过 {@code WorldGenRegion#getBiome} 取群系；把群系查询重定向到本次
     * 生成器的群系源，不读取玩家所在真实维度的群系或区块。
     */
    private static WorldGenRegion region(ServerLevel level, final NoiseBasedChunkGenerator<?> noise,
                                         ProtoChunk chunk) {
        return new WorldGenRegion(level, Collections.<ChunkAccess>singletonList(chunk)) {
            @Override
            public Biome getUncachedNoiseBiome(int x, int y, int z) {
                return noise.getBiomeSource().getNoiseBiome(x, y, z);
            }
        };
    }

    private static List<ProtoChunk> createChunks(NoiseBasedChunkGenerator<?> noise,
                                                 int minCX, int maxCX, int minCZ, int maxCZ) {
        List<ProtoChunk> out = new ArrayList<ProtoChunk>();
        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                ProtoChunk chunk = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY);
                noise.createBiomes(chunk);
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

    void record(int cell, BlockState base, BlockState shaped) {
        if (!shaped.isAir()) {
            ground[cell] = shaped;
        }
        if (base != shaped && !(base.isAir() && shaped.isAir())) {
            changed.set(cell);
        }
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
        int plane = width * depth;
        BitSet keep = (BitSet) changed.clone();
        for (int i = 0; i < ground.length; i++) {
            int state = data.cells[i];
            if (state >= 0) {
                if (data.states.get(state) != ground[i]) {
                    keep.set(i);
                }
            } else if (ground[i] != null || changed.get(i)) {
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
        for (int i = 0; i < ground.length; i++) {
            if (data.cells[i] >= 0 && !keep.get(i)) {
                data.cells[i] = -1;
                data.nonAirCount--;
                if (!data.blockEntities.isEmpty()) {
                    data.blockEntities.remove(i);
                }
            }
        }
    }
}
