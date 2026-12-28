package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureFeatureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/**
 * 同一随机状态分别运行有、无本次结构的噪声阶段，找出模组塑造的山体和挖出的空腔。
 *
 * <p>1.16.5 世界高度固定 0..255，没有高度访问器；地表规则（{@code buildSurfaceAndBedrock}）
 * 需要一个真实的 {@link ServerLevel} 作为 {@link WorldGenRegion} 载体。离线没有世界时返回 null，
 * 由调用方回退到平台布局。只会把结果铺进专用结构临时维度，不写入匹配到的真实维度。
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

    private static StructureFeatureManager manager(StructureStart<?> start) {
        return new StructureFeatureManager(null, null) {
            @Override
            public Stream<? extends StructureStart<?>> startsForFeature(SectionPos pos, StructureFeature<?> feature) {
                return start != null && start.getFeature() == feature ? Stream.of(start) : Stream.empty();
            }

            @Override
            public StructureStart<?> getStructureAt(BlockPos pos, boolean flag, StructureFeature<?> feature) {
                return start != null && start.getFeature() == feature ? start : null;
            }
        };
    }

    static StructureTerrain generate(RegistryAccess access, StructureGeneration context, BoundingBox box) {
        // 1.16.5 的地表规则要走 WorldGenRegion，需要一个已加载的 ServerLevel 当载体；
        // 离线测试没有世界时返回 null，由调用方回退到平台布局。
        if (!(context.generator() instanceof NoiseBasedChunkGenerator) || context.level() == null) {
            return null;
        }
        NoiseBasedChunkGenerator noise = (NoiseBasedChunkGenerator) context.generator();
        StructureFeatureManager empty = manager(null);
        StructureFeatureManager placed = manager(context.start());
        StructureTerrain result = new StructureTerrain(box);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int cx = box.x0 >> 4; cx <= box.x1 >> 4; cx++) {
            for (int cz = box.z0 >> 4; cz <= box.z1 >> 4; cz++) {
                ChunkPos pos = new ChunkPos(cx, cz);
                ProtoChunk base = chunk(access, context, noise, pos, empty);
                ProtoChunk shaped = chunk(access, context, noise, pos, placed);
                int x0 = Math.max(box.x0, cx << 4);
                int x1 = Math.min(box.x1, (cx << 4) + 15);
                int z0 = Math.max(box.z0, cz << 4);
                int z1 = Math.min(box.z1, (cz << 4) + 15);
                // 1.16.5 世界高度固定 0..255。
                int y0 = Math.max(box.y0, 0);
                int y1 = Math.min(box.y1, 256 - 1);
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        for (int x = x0; x <= x1; x++) {
                            cursor.set(x, y, z);
                            int cell = ((y - box.y0) * result.depth + z - box.z0) * result.width + x - box.x0;
                            result.record(cell, base.getBlockState(cursor), shaped.getBlockState(cursor));
                        }
                    }
                }
            }
        }
        return result;
    }

    private static ProtoChunk chunk(RegistryAccess access, StructureGeneration context,
                                    NoiseBasedChunkGenerator noise, ChunkPos pos,
                                    StructureFeatureManager manager) {
        Registry<Biome> biomeRegistry = access.registryOrThrow(Registry.BIOME_REGISTRY);
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY);
        noise.createBiomes(biomeRegistry, chunk);
        chunk.setStatus(ChunkStatus.BIOMES);
        // 1.16.5 的 fillFromNoise 只使用结构管理器（供 NOISE_AFFECTING_FEATURES 查询），
        // 不读取 LevelAccessor 参数；这里传 null，避免任何对真实维度的访问。
        noise.fillFromNoise(null, manager, chunk);
        chunk.setStatus(ChunkStatus.NOISE);
        // 只读内存区块：WorldGenRegion 只作为地表规则的群系/种子载体，群系查询重定向到本次生成器。
        ServerLevel level = context.level();
        final NoiseBasedChunkGenerator source = noise;
        WorldGenRegion region = new WorldGenRegion(level,
                Collections.<ChunkAccess>singletonList(chunk)) {
            @Override
            public Biome getNoiseBiome(int x, int y, int z) {
                return source.getBiomeSource().getNoiseBiome(x, y, z);
            }

            @Override
            public Biome getUncachedNoiseBiome(int x, int y, int z) {
                return source.getBiomeSource().getNoiseBiome(x, y, z);
            }
        };
        noise.buildSurfaceAndBedrock(region, chunk);
        chunk.setStatus(ChunkStatus.SURFACE);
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

    void install(ServerLevel level) {
        StructureCapture.requireWorkspace(level);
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
