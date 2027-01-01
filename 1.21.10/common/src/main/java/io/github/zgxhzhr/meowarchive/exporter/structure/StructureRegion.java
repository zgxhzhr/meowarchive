package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.common.collect.ImmutableList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.status.ChunkDependencies;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;

import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.concurrent.CompletableFuture;

/** 包装生成器可能从区域查询自己的生成器。方块读写仍只落在内存区块或临时维度。 */
final class StructureRegion extends WorldGenRegion {
    // 1.21.8 的 WorldGenRegion 必须持有缓存和生成步骤。这里只借用其世界读写逻辑，
    // 区块访问与写入边界全部由下面的覆写接管，步骤本身不会执行。
    private static final ChunkStep STEP = new ChunkStep(ChunkStatus.FEATURES,
            new ChunkDependencies(ImmutableList.of(ChunkStatus.EMPTY)),
            new ChunkDependencies(ImmutableList.of(ChunkStatus.EMPTY)), 0,
            (context, step, cache, chunk) -> CompletableFuture.completedFuture(chunk));
    private final ServerLevel workspace;
    private final ServerLevel source;
    private final BiomeManager biomes;
    private final BoundingBox bounds;
    private final StructureTerrain terrain;
    private final ChunkAccess center;
    private final StructureBackdrop backdrop;

    private StructureRegion(ServerLevel workspace, ServerLevel source, BiomeManager biomes,
                            ChunkAccess chunk, BoundingBox bounds, StructureTerrain terrain, StructureBackdrop backdrop) {
        super(workspace, cache(chunk), STEP, chunk);
        StructureCapture.requireWorkspace(workspace);
        this.workspace = workspace;
        this.source = source;
        this.biomes = biomes;
        this.bounds = bounds;
        this.terrain = terrain;
        this.backdrop = backdrop;
        this.center = chunk;
    }

    private static StaticCache2D<GenerationChunkHolder> cache(ChunkAccess chunk) {
        var pos = chunk.getPos();
        return StaticCache2D.create(pos.x, pos.z, 0, (x, z) -> new EmptyHolder(new ChunkPos(x, z)));
    }

    static StructureRegion surface(ServerLevel workspace, ServerLevel source, BiomeManager biomes, ChunkAccess chunk) {
        return new StructureRegion(workspace, source, biomes, chunk, null, null, null);
    }

    static StructureRegion features(ServerLevel workspace, ServerLevel source, BiomeManager biomes,
                                    ChunkPos center, BoundingBox bounds, StructureTerrain terrain,
                                    StructureBackdrop backdrop) {
        return new StructureRegion(workspace, source, biomes, workspace.getChunk(center.x, center.z), bounds, terrain, backdrop);
    }

    @Override public boolean isOldChunkAround(ChunkPos pos, int radius) { return false; }
    @Override public BiomeManager getBiomeManager() { return biomes; }
    // WorldGenRegion 默认从临时世界的区块和 resolver 取群系，可能让生成器跳过整间房。
    @Override public Holder<Biome> getNoiseBiome(int x, int y, int z) {
        return biomes.getNoiseBiomeAtQuart(x, y, z);
    }
    @Override public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
        return biomes.getNoiseBiomeAtQuart(x, y, z);
    }
    @Override public ChunkSource getChunkSource() { return source.getChunkSource(); }
    @Override public long getSeed() { return source.getSeed(); }
    @Override public int getSeaLevel() { return source.getSeaLevel(); }
    @Override public int getMinY() { return source.getMinY(); }
    @Override public int getHeight() { return source.getHeight(); }

    // 临时维度的 LevelChunk 只持续更新正式高度图，生成阶段的 _WG 图可能还指向上次放置。
    static Heightmap.Types liveHeightmap(Heightmap.Types type) {
        return switch (type) {
            case WORLD_SURFACE_WG -> Heightmap.Types.WORLD_SURFACE;
            case OCEAN_FLOOR_WG -> Heightmap.Types.OCEAN_FLOOR;
            default -> type;
        };
    }

    @Override public int getHeight(Heightmap.Types type, int x, int z) {
        int written = super.getHeight(bounds == null ? type : liveHeightmap(type), x, z);
        return backdrop == null ? written : backdrop.height(type, x, z, written);
    }

    @Override public BlockState getBlockState(BlockPos pos) {
        var written = super.getBlockState(pos);
        return backdrop == null ? written : backdrop.resolve(pos, written);
    }

    @Override public FluidState getFluidState(BlockPos pos) {
        return backdrop == null ? super.getFluidState(pos) : getBlockState(pos).getFluidState();
    }

    @Override public boolean hasChunk(int x, int z) {
        return bounds == null ? center.getPos().x == x && center.getPos().z == z
                : bounds.intersects(x << 4, z << 4, (x << 4) + 15, (z << 4) + 15);
    }

    @Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean required) {
        if (bounds != null && hasChunk(x, z)) return workspace.getChunk(x, z);
        if (bounds == null && hasChunk(x, z)) return center;
        if (required) throw new IllegalStateException("Requested chunk unavailable during world generation @ " + x + ", " + z);
        return null;
    }

    @Override public boolean ensureCanWrite(BlockPos pos) {
        if (bounds != null) return bounds.isInside(pos);
        return pos.getX() >> 4 == center.getPos().x && pos.getZ() >> 4 == center.getPos().z;
    }

    @Override public boolean setBlock(BlockPos pos, BlockState state, int flags, int depth) {
        if (!ensureCanWrite(pos)) return false;
        if (bounds != null) {
            boolean changed = workspace.setBlock(pos, state, flags, depth);
            if (backdrop != null && (changed || workspace.getBlockState(pos) == state)) {
                backdrop.record(pos, state);
            }
            // 原地写入同一状态时 setBlock 可返回 false，模板仍明确包含这一格。
            if (terrain != null && (changed || workspace.getBlockState(pos) == state)) {
                terrain.recordPlacement(pos, state);
            }
            return changed;
        }
        getChunk(pos).setBlockState(pos, state, 0);
        return true;
    }

    @Override public boolean addFreshEntity(Entity entity) {
        return bounds != null && bounds.isInside(entity.blockPosition()) && workspace.addFreshEntity(entity);
    }

    private static final class EmptyHolder extends GenerationChunkHolder {
        EmptyHolder(ChunkPos pos) { super(pos); }
        @Override public int getTicketLevel() { return 0; }
        @Override public int getQueueLevel() { return 0; }
        @Override protected void addSaveDependency(CompletableFuture<?> dependency) {}
    }
}
