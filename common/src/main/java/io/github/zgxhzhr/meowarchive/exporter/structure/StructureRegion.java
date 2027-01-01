package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.List;

/** 包装生成器可能从区域查询自己的生成器。方块读写仍只落在内存区块或临时维度。 */
final class StructureRegion extends WorldGenRegion {
    private final ServerLevel workspace;
    private final ServerLevel source;
    private final BiomeManager biomes;
    private final BoundingBox bounds;
    private final StructureTerrain terrain;
    private final StructureBackdrop backdrop;

    private StructureRegion(ServerLevel workspace, ServerLevel source, BiomeManager biomes,
                            ChunkAccess chunk, BoundingBox bounds, StructureTerrain terrain, StructureBackdrop backdrop) {
        super(workspace, java.util.Collections.<ChunkAccess>singletonList(chunk));
        StructureCapture.requireWorkspace(workspace);
        this.workspace = workspace;
        this.source = source;
        this.biomes = biomes;
        this.bounds = bounds;
        this.terrain = terrain;
        this.backdrop = backdrop;
    }

    static StructureRegion surface(ServerLevel workspace, ServerLevel source, BiomeManager biomes, ProtoChunk chunk) {
        return new StructureRegion(workspace, source, biomes, chunk, null, null, null);
    }

    static StructureRegion features(ServerLevel workspace, ServerLevel source, BiomeManager biomes,
                                    ChunkPos center, BoundingBox bounds, StructureTerrain terrain,
                                    StructureBackdrop backdrop) {
        return new StructureRegion(workspace, source, biomes, workspace.getChunk(center.x, center.z), bounds, terrain, backdrop);
    }

    @Override public BiomeManager getBiomeManager() { return biomes; }
    // WorldGenRegion 默认从临时世界的区块和 resolver 取群系，可能让生成器跳过整间房。
    @Override public Biome getNoiseBiome(int x, int y, int z) {
        return biomes.getNoiseBiomeAtQuart(x, y, z);
    }
    @Override public Biome getUncachedNoiseBiome(int x, int y, int z) {
        return biomes.getNoiseBiomeAtQuart(x, y, z);
    }
    @Override public ChunkSource getChunkSource() { return source.getChunkSource(); }
    @Override public RegistryAccess registryAccess() { return source.registryAccess(); }
    @Override public long getSeed() { return source.getSeed(); }
    @Override public int getSeaLevel() { return source.getSeaLevel(); }
    @Override public int getHeight(Heightmap.Types type, int x, int z) { return source.getHeight(type, x, z); }

    @Override public boolean hasChunk(int x, int z) {
        return bounds == null ? super.hasChunk(x, z) : bounds.intersects(x << 4, z << 4, (x << 4) + 15, (z << 4) + 15);
    }

    @Override public ChunkAccess getChunk(int x, int z) {
        if (bounds != null && hasChunk(x, z)) {
            return workspace.getChunk(x, z);
        }
        return super.getChunk(x, z);
    }

    @Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean required) {
        if (bounds != null && hasChunk(x, z)) {
            return workspace.getChunk(x, z);
        }
        return super.getChunk(x, z, status, required);
    }

    private boolean canWrite(BlockPos pos) {
        return bounds == null || bounds.isInside(pos);
    }

    @Override public boolean setBlock(BlockPos pos, BlockState state, int flags, int depth) {
        if (!canWrite(pos)) {
            return false;
        }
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
        getChunk(pos.getX() >> 4, pos.getZ() >> 4).setBlockState(pos, state, false);
        return true;
    }

    @Override public boolean addFreshEntity(Entity entity) {
        return bounds != null && bounds.isInside(entity.blockPosition()) && workspace.addFreshEntity(entity);
    }
}
