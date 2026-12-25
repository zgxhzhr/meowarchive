package io.github.zgxhzhr.meowarchive.exporter.world;

import net.minecraft.entity.EnumCreatureType;
import net.minecraft.util.IProgressUpdate;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;

import java.util.Collections;
import java.util.List;

/** 只产出空区块的区块生成器：没有地形、结构、矿物和生物。 */
public final class VoidChunkProvider implements IChunkProvider {

    private final World world;

    public VoidChunkProvider(World world) {
        this.world = world;
    }

    @Override
    public boolean chunkExists(int x, int z) {
        // 空区块生成器对任意坐标都能立即产出一个空区块
        return true;
    }

    @Override
    public Chunk provideChunk(int x, int z) {
        return new Chunk(world, x, z);
    }

    @Override
    public Chunk loadChunk(int x, int z) {
        return provideChunk(x, z);
    }

    @Override
    public void populate(IChunkProvider provider, int x, int z) {
    }

    @Override
    public boolean saveChunks(boolean all, IProgressUpdate progress) {
        return true;
    }

    @Override
    public boolean unloadQueuedChunks() {
        return false;
    }

    @Override
    public boolean canSave() {
        return false;
    }

    @Override
    public String makeString() {
        return "MeowVoid";
    }

    @Override
    public List getPossibleCreatures(EnumCreatureType type, int x, int y, int z) {
        return Collections.emptyList();
    }

    @Override
    public ChunkPosition func_147416_a(World world, String name, int x, int y, int z) {
        return null;
    }

    @Override
    public int getLoadedChunkCount() {
        return 0;
    }

    @Override
    public void recreateStructures(int x, int z) {
    }

    @Override
    public void saveExtraData() {
    }
}
