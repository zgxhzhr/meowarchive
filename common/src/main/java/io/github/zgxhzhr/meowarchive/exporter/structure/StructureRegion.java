package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/** 包装生成器可能从区域查询自己的生成器。方块读写仍只落在内存区块或临时维度。 */
final class StructureRegion extends WorldGenRegion {
    private final ServerLevel workspace;
    private final ServerLevel source;
    private final BiomeManager biomes;
    private final BoundingBox bounds;
    private final StructureTerrain terrain;
    private final ChunkAccess centerChunk;
    private final StructureBackdrop backdrop;

    private StructureRegion(ServerLevel workspace, ServerLevel source, BiomeManager biomes,
                            ChunkAccess chunk, BoundingBox bounds, StructureTerrain terrain, StructureBackdrop backdrop) {
        // 父类生成缓存只在未覆写的区块查询里使用；本类所有读写都走下方覆写。
        super(workspace, StaticCache2D.create(chunk.getPos().x, chunk.getPos().z, 0, (x, z) -> null),
                null, chunk);
        StructureCapture.requireWorkspace(workspace);
        this.workspace = workspace;
        this.source = source;
        this.biomes = biomes;
        this.bounds = bounds;
        this.terrain = terrain;
        this.backdrop = backdrop;
        this.centerChunk = chunk;
    }

    static StructureRegion surface(ServerLevel workspace, ServerLevel source, BiomeManager biomes, ProtoChunk chunk) {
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
    @Override public int getMinBuildHeight() { return source.getMinBuildHeight(); }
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
        if (bounds == null) return x == centerChunk.getPos().x && z == centerChunk.getPos().z;
        return bounds.intersects(x << 4, z << 4, (x << 4) + 15, (z << 4) + 15);
    }

    @Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean required) {
        if (bounds != null && hasChunk(x, z)) return workspace.getChunk(x, z);
        if (bounds == null && hasChunk(x, z)) return centerChunk;
        throw new IllegalStateException("Requested chunk unavailable during world generation");
    }

    @Override public boolean ensureCanWrite(BlockPos pos) {
        if (bounds != null) return bounds.isInside(pos);
        return Math.floorDiv(pos.getX(), 16) == centerChunk.getPos().x
                && Math.floorDiv(pos.getZ(), 16) == centerChunk.getPos().z;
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
        centerChunk.setBlockState(pos, state, false);
        return true;
    }

    @Override public boolean addFreshEntity(Entity entity) {
        return bounds != null && bounds.isInside(entity.blockPosition()) && workspace.addFreshEntity(entity);
    }
}
