package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.IdentityHashMap;

/** 服务端分批采集。一个任务只有一个在途批次，失败时不发布部分区域。 */
final class TerrainSurvey {
    private final StructureData fallback;
    private final ServerLevel level;
    // 只读邻居视图：采样时按邻居重新结算连接/形状属性，又不改动存档。
    private final LevelAccessor neighborView;
    private final IdentityHashMap<BlockState, Integer> palette = new IdentityHashMap<>();
    private final int side;
    private final ResourceKey<Biome> target;
    private final int focus;
    private final int sampleY, surface;
    private final boolean cave;
    private TerrainBiomes biomes;
    private final int originX, originZ;
    private int lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;
    private volatile int measured;
    private int matches, samples, centerMatches, centerSamples;
    private volatile int cursor;
    private StructureData region;

    static TerrainSurvey begin(MinecraftServer server, StructureData small, boolean dimension) {
        if (small.meta == null || !small.meta.has("terrainSource")) return null;
        var src = small.meta.getAsJsonObject("terrainSource");
        if (!src.has("x") || !src.has("z") || !src.has("dimension")) return null;
        String mode = src.get("mode").getAsString();
        if (!mode.equals("world") && !mode.equals("normal") && !mode.equals("mirror")) return null;
        var level = server.getLevel(ResourceKey.create(Registries.DIMENSION,
                ResourceLocation.parse(src.get("dimension").getAsString())));
        if (level == null) return null;
        var runtime = Runtime.getRuntime();
        long available = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory();
        if (available < (256L << 20)) return null;
        return new TerrainSurvey(small, level, src.get("x").getAsInt(), src.get("z").getAsInt(), dimension, available);
    }

    private TerrainSurvey(StructureData small, ServerLevel level, int x, int z, boolean dimension, long available) {
        fallback = small;
        this.level = level;
        neighborView = NeighborStates.readOnly(level);
        side = dimension && available > (768L << 20) ? 32 : 16;
        target = dimension ? null : ResourceKey.create(Registries.BIOME, small.id);
        var sourceMeta = small.meta.getAsJsonObject("terrainSource");
        int sampleY = sourceMeta.has("sampleY") ? sourceMeta.get("sampleY").getAsInt() : level.getSeaLevel();
        this.sampleY = sampleY;
        var pos = new BlockPos.MutableBlockPos();
        int surface = level.getMinBuildHeight(), surfaceHits = 0;
        // 远离玩家时 Level.getHeight 可能因 hasChunk 为假直接返回世界底部。
        // 直接读取已取得的 FULL 区块，同时统计中心多列，避免树冠或单个洞口决定整个群系。
        for (int dx=1; dx<32; dx+=3) for (int dz=1; dz<32; dz+=3) {
            var chunk=level.getChunk((x+dx)>>4,(z+dz)>>4);
            int top=surfaceHeight(chunk,x+dx,z+dz,level.getMinBuildHeight());
            if (top<=level.getMinBuildHeight()) continue;
            surface=Math.max(surface,top);
            if (dimension || chunk.getNoiseBiome((x+dx)>>2,(top-1)>>2,(z+dz)>>2).is(target)) surfaceHits++;
        }
        int best=0, middleY=sampleY;
        boolean surfaceCandidate=sourceMeta.has("surfaceCandidate") && sourceMeta.get("surfaceCandidate").getAsBoolean();
        if (searchCave(level.dimensionType().hasCeiling(),dimension,surfaceCandidate,surfaceHits,sampleY,surface)) {
            for (int dx=2; dx<32; dx+=4) for (int dz=2; dz<32; dz+=4) {
                var chunk=level.getChunk((x+dx)>>4,(z+dz)>>4);
                int run=0;
                for (int y=level.getMinBuildHeight(); y<level.getMaxBuildHeight(); y++) {
                    pos.set(x+dx,y,z+dz);
                    if (chunk.getBlockState(pos).isAir()) { run++; continue; }
                    int middle=y-run/2;
                    if (run>=4 && run>best && y-run>level.getMinBuildHeight()
                            && (dimension || chunk.getNoiseBiome((x+dx)>>2,middle>>2,(z+dz)>>2).is(target))) {
                        best=run;
                        middleY=middle;
                    }
                    run=0;
                }
            }
        }
        // 零星地表命中可能来自洞口。还需在目标层找到有顶盖且属于目标群系的空气列。
        cave=best>0;
        if (!cave && surface<=level.getMinBuildHeight()) throw new IllegalStateException("中心区没有地表");
        this.surface=surface;
        focus=cave ? middleY : surface;
        originX=x+16-side*8;
        originZ=z+16-side*8;
        if (cave) {
            int height=Math.min(96,level.getHeight());
            int bottom=Math.max(level.getMinBuildHeight(),Math.min(level.getMaxBuildHeight()-height,focus-height/2));
            allocate(new Window(bottom,height));
        }
    }

    record Window(int bottom, int height) {}

    // 最高点为首个空气格。普通地形优先平移原窗口，起伏过大时才增加高度。
    static Window surfaceWindow(int minY, int maxY, int lowest, int highest, int span) {
        int limit = span > 256 ? 128 : 256;
        int height = Math.min(maxY-minY, Math.min(limit,Math.max(96,(highest-lowest+8+15)&~15)));
        // 保留动物站立和树根下的空间，平坦地形无需把地面推到采集区顶端。
        int overhead = Math.min(24,Math.max(4,height-(highest-lowest)-4));
        int bottom = Math.max(minY,Math.min(maxY-height,highest+overhead-height));
        return new Window(bottom,height);
    }

    private void measureHeight(int cx, int cz) {
        var chunk=level.getChunk((originX>>4)+cx,(originZ>>4)+cz);
        for (int z=0; z<16; z++) for (int x=0; x<16; x++) {
            int top=chunk.getHeight(Heightmap.Types.WORLD_SURFACE,x,z);
            if (top<level.getMinBuildHeight()) continue;
            highest=Math.max(highest,top+1);
            int floor=chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z);
            if (floor>=level.getMinBuildHeight()) lowest=Math.min(lowest,floor);
        }
    }

    private void allocate(Window window) {
        int span=side*16, y0=window.bottom();
        region=new StructureData(fallback.id,span,window.height(),span);
        region.tintOrigin=new BlockPos(originX,y0,originZ);
        biomes=new TerrainBiomes(region,level);
        region.terrainBiomes=biomes;
        region.tintBiomes=new BiomeManager(biomes, BiomeManager.obfuscateSeed(level.getSeed()));
        region.colors = fallback.colors;
        region.skyProfile = fallback.skyProfile;
        region.meta = fallback.meta.deepCopy();
        var source = region.meta.getAsJsonObject("terrainSource");
        source.addProperty("x", region.tintOrigin.getX());
        source.addProperty("y", y0);
        source.addProperty("z", region.tintOrigin.getZ());
        source.addProperty("view", cave ? "cave" : "surface");
        source.addProperty("focusY", focus - y0);
        source.addProperty("chunks", side * side);
        if (!cave && lowest < y0) source.addProperty("lowerSurfaceClipped", true);
        source.addProperty("label", source.get("label").getAsString() + (cave ? " · 地下漫游" : " · 地形沙盘"));
    }

    static boolean searchCave(boolean ceiling, boolean dimension, boolean surfaceCandidate,
                              int surfaceHits, int sampleY, int surface) {
        return ceiling || (!dimension && !surfaceCandidate && surfaceHits<=12 && sampleY<surface-16);
    }

    /**
     * 目标群系抽样高度。地下群系（如洞穴群系）在 WORLD_SURFACE 高度上根本不出现，
     * 固定按地表列高采样会让覆盖率恒为 0，即使采集窗口里满是该群系的地形。
     * 选址点明显低于实际地表时改在选址高度抽样，并夹到实际采集窗口内。
     */
    static int probeY(boolean cave, int focus, int sampleY, int surface, int columnTop, int lowY, int highY) {
        int y = cave ? focus : (sampleY < surface - 16 ? sampleY : columnTop);
        return Math.max(lowY, Math.min(highY, y));
    }

    private static int surfaceHeight(LevelChunk chunk, int x, int z, int min) {
        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE,x&15,z&15)+1;
        if (top>min) return top;
        // 自定义生成器可能没填高度图，此处只读当前列。
        var pos = new BlockPos.MutableBlockPos();
        for (int y=chunk.getMaxBuildHeight()-1;y>=min;y--) {
            if (!chunk.getBlockState(pos.set(x,y,z)).isAir()) return y+1;
        }
        return min;
    }

    private void measure(LevelChunk chunk, int cx, int cz) {
        if (target==null) return;
        var pos=new BlockPos.MutableBlockPos();
        boolean central = Math.abs(2*cx+1-side)<4 && Math.abs(2*cz+1-side)<4;
        for(int x=2;x<16;x+=4) for(int z=2;z<16;z+=4) {
            int y=probeY(cave,focus,sampleY,surface,chunk.getHeight(Heightmap.Types.WORLD_SURFACE,x,z),
                    region.tintOrigin.getY(),region.tintOrigin.getY()+region.sizeY-1);
            if(y<level.getMinBuildHeight()) continue;
            pos.set(region.tintOrigin.getX()+cx*16+x,y,region.tintOrigin.getZ()+cz*16+z);
            boolean hit=chunk.getNoiseBiome(pos.getX()>>2,y>>2,pos.getZ()>>2).is(target);
            samples++;
            if(hit) matches++;
            if(central) {
                centerSamples++;
                if(hit) centerMatches++;
            }
        }
    }

    double fraction() {
        return (cave ? .9 * cursor : .4 * measured + .5 * cursor) / (side * side);
    }

    String progress() {
        return (measured<side*side && !cave ? "地表测高 " + measured : "地貌采集 " + cursor)
                + " / " + side * side + " 区块";
    }

    StructureData step() {
        long begin = System.nanoTime();
        try {
            if (region==null) {
                for (int n=0;n<32 && measured<side*side;n++) {
                    measureHeight(measured%side,measured/side);
                    measured++;
                    if (System.nanoTime()-begin>=25_000_000L) break;
                }
                if (measured<side*side) return null;
                lowest=Math.min(lowest,focus-1);
                highest=Math.max(highest,focus);
                allocate(surfaceWindow(level.getMinBuildHeight(),level.getMaxBuildHeight(),lowest,highest,side*16));
                return null;
            }
            for (int n = 0; n < 8 && cursor < side * side; n++) {
                read(cursor % side, cursor / side);
                cursor++;
                if (System.nanoTime() - begin >= 25_000_000L) break;
            }
            if (cursor < side * side) return null;
            if (region.nonAirCount == 0) return fallback;
            var source=region.meta.getAsJsonObject("terrainSource");
            if(target!=null && samples>0) {
                source.addProperty("coverage",Math.round(100.0*matches/samples));
                source.addProperty("centerCoverage",Math.round(100.0*centerMatches/Math.max(1,centerSamples)));
            }
            StructureCapture.readEntities(level, region.tintOrigin, region.sizeX, region.sizeY, region.sizeZ,
                    region, new java.util.ArrayList<>());
            if (target!=null && !cave) {
                try {
                    TerrainWildlife.preview(level,region,target);
                } catch (RuntimeException | LinkageError failure) {
                    ExporterLog.LOG.warn("群系 {} 的生物展示采样失败",region.id,failure);
                }
            }
            region.terrainRegion = true;
            if (target == null) DimensionSky.attach(region, level.dimension().location(), level.dimensionType(), null);
            return region;
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.warn("{} {} 失败，保留中心切片", fallback.id, progress(), failure);
            return fallback;
        }
    }

    private void read(int cx, int cz) {
        var base = region.tintOrigin;
        var chunk = level.getChunk((base.getX() >> 4) + cx, (base.getZ() >> 4) + cz);
        biomes.capture(chunk,cx,cz);
        measure(chunk,cx,cz);
        var pos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < region.sizeY; y++) {
            if (chunk.getSection(chunk.getSectionIndex(base.getY() + y)).hasOnlyAir()) continue;
            for (int z = cz * 16; z < cz * 16 + 16; z++) for (int x = cx * 16; x < cx * 16 + 16; x++) {
                pos.setWithOffset(base, x, y, z);
                // 存档里的连接/形状属性可能是世界生成时跳过的旧值，按真实邻居重新结算后再入调色板。
                var state = NeighborStates.settle(neighborView, pos, chunk.getBlockState(pos));
                if (state.isAir() || state.is(Blocks.STRUCTURE_VOID) || state.is(Blocks.BARRIER)
                        || state.is(Blocks.LIGHT) || state.is(Blocks.JIGSAW) || state.is(Blocks.STRUCTURE_BLOCK)) continue;
                Integer id = palette.get(state);
                if (id == null) {
                    id = region.states.size();
                    palette.put(state, id);
                    region.states.add(state);
                }
                int cell = region.index(x, y, z);
                region.setCell(cell, id);
                region.nonAirCount++;
                if (state.hasBlockEntity()) {
                    var entity = chunk.getBlockEntity(pos);
                    if (entity != null) region.blockEntities.put(cell, entity.saveWithFullMetadata(level.registryAccess()));
                }
            }
        }
    }
}
