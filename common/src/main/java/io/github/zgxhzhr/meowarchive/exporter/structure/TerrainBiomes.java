package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.LevelChunk;

/** 在服务端记录区块实际保存的 4×4×4 群系，建模时无需再访问世界。 */
final class TerrainBiomes implements BiomeManager.NoiseBiomeSource {
    private final int x0, y0, z0, width, height;
    private final Holder<Biome>[] cells;
    private final BiomeManager.NoiseBiomeSource fallback;

    @SuppressWarnings("unchecked")
    TerrainBiomes(StructureData data, ServerLevel level) {
        var base=data.tintOrigin;
        x0=base.getX()>>2;
        y0=base.getY()>>2;
        z0=base.getZ()>>2;
        width=data.sizeX>>2;
        height=((base.getY()+data.sizeY-1)>>2)-y0+1;
        cells=(Holder<Biome>[])new Holder<?>[width*width*height];
        var source=level.getChunkSource().getGenerator().getBiomeSource();
        var generator=level.getChunkSource().getGenerator();
        var sampler = generator instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator noise
                ? noise.climateSampler() : null;
        fallback = sampler == null ? (x,y,z)->source.possibleBiomes().stream().findFirst().orElse(null)
                : (x,y,z)->source.getNoiseBiome(x,y,z,sampler);
    }

    void capture(LevelChunk chunk, int cx, int cz) {
        for(int y=0;y<height;y++) for(int z=cz*4;z<cz*4+4;z++) for(int x=cx*4;x<cx*4+4;x++)
            cells[(y*width+z)*width+x]=chunk.getNoiseBiome(x0+x,y0+y,z0+z);
    }

    com.google.gson.JsonArray waterColors() {
        var runs = new com.google.gson.JsonArray();
        int color = -1;
        for (int i=0;i<cells.length;i++) {
            int next = cells[i].value().getWaterColor();
            if (next!=color) {
                runs.add(i);
                runs.add(next);
                color=next;
            }
        }
        return runs;
    }

    @Override public Holder<Biome> getNoiseBiome(int x,int y,int z) {
        int dx=x-x0,dy=y-y0,dz=z-z0;
        if(dx>=0 && dx<width && dz>=0 && dz<width && dy>=0 && dy<height) {
            var biome=cells[(dy*width+dz)*width+dx];
            if(biome!=null) return biome;
        }
        return fallback.getNoiseBiome(x,y,z);
    }
}
