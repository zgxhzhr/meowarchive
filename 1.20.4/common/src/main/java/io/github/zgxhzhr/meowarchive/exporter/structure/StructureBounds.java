package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/** 放置窗口与最终模型边界分离。测高只读生成器，读回只检查已清空的临时工作区。 */
final class StructureBounds {
    private StructureBounds() {}

    static long area(BoundingBox box) {
        return (long) box.getXSpan() * box.getZSpan();
    }

    // 先减少结构外围空白，保留所有涉及的区块和至少一格背景，不能缩进部件内部。
    static BoundingBox terrainWindow(BoundingBox core, BoundingBox padded, long limit) {
        if (fits(padded, limit)) return padded;
        for (int margin : new int[]{8, 4, 1}) {
            var window = new BoundingBox(
                    Math.min(core.minX()-margin, core.minX() & ~15), padded.minY(),
                    Math.min(core.minZ()-margin, core.minZ() & ~15),
                    Math.max(core.maxX()+margin, core.maxX() | 15), padded.maxY(),
                    Math.max(core.maxZ()+margin, core.maxZ() | 15));
            if (fits(window, limit)) return window;
        }
        return null;
    }

    private static boolean fits(BoundingBox box, long limit) {
        return area(box) <= 40_000 && area(box) * box.getYSpan() <= limit;
    }

    // 非地表结构不能用头顶山峰决定放置高度。普通噪声生成器最多查询 5×5 个点，不加载存档区块。
    static BoundingBox measure(StructureGeneration context, BoundingBox core, BoundingBox window,
                               LevelHeightAccessor workspace, long limit) {
        if (!(context.generator() instanceof NoiseBasedChunkGenerator noise)
                || context.start().getStructure().step() != GenerationStep.Decoration.SURFACE_STRUCTURES) return window;
        var settings = noise.generatorSettings().value().noiseSettings();
        var source = LevelHeightAccessor.create(settings.minY(), settings.height());
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        int nx = Math.min(5, core.getXSpan()), nz = Math.min(5, core.getZSpan());
        for (int ix = 0; ix < nx; ix++) for (int iz = 0; iz < nz; iz++) {
            int x = core.minX() + ix * (core.getXSpan()-1) / Math.max(1, nx-1);
            int z = core.minZ() + iz * (core.getZSpan()-1) / Math.max(1, nz-1);
            int y = noise.getBaseHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, source, context.random());
            if (y <= source.getMinBuildHeight() || workspace.isOutsideBuildHeight(y-1)) continue;
            low = Math.min(low, y);
            high = Math.max(high, y);
        }
        return followSurface(core, window, workspace, low, high, limit);
    }

    static BoundingBox followSurface(BoundingBox core, BoundingBox window, LevelHeightAccessor world,
                                     int low, int high, long limit) {
        if (low > high) return window;
        // 保留低处的承重层和高处按地表重新定位后的整座建筑。高度预算不足时不牺牲原窗口。
        int min = Math.max(world.getMinBuildHeight(), Math.min(window.minY(), low-4));
        int max = Math.min(world.getMaxBuildHeight()-1, Math.max(window.maxY(), high+core.getYSpan()+3));
        if (min == window.minY() && max == window.maxY()) return window;
        if (area(window)*(max-min+1) > limit) return window;
        return vertical(window, min, max);
    }

    static BoundingBox vertical(BoundingBox box, int min, int max) {
        return new BoundingBox(box.minX(), min, box.minZ(), box.maxX(), max, box.maxZ());
    }

    static BoundingBox platformWindow(BoundingBox padded, LevelHeightAccessor world, int floor) {
        // 大型结构不能让逐格遍历裁剪框的模组遍历无限放大的区域。
        if (area(padded) * world.getHeight() <= StructureCapture.MAX_VOLUME)
            return vertical(padded, world.getMinBuildHeight(), world.getMaxBuildHeight()-1);
        int low = Math.max(world.getMinBuildHeight(), Math.min(padded.minY(), floor-16));
        int high = Math.min(world.getMaxBuildHeight()-1, Math.max(padded.maxY(), floor+4+padded.getYSpan()));
        return area(padded)*(high-low+1) <= StructureCapture.MAX_VOLUME ? vertical(padded,low,high) : padded;
    }

    static BoundingBox readWindow(BoundingBox written, BoundingBox padded, LevelHeightAccessor world) {
        // 给挂画、脚下方块和站在屋顶的实体留出与 compact 相同的余量。
        var window = new BoundingBox(Math.max(padded.minX(), written.minX()-1),
                Math.max(world.getMinBuildHeight(), written.minY()-1), Math.max(padded.minZ(), written.minZ()-1),
                Math.min(padded.maxX(), written.maxX()+1), Math.min(world.getMaxBuildHeight()-1, written.maxY()+2),
                Math.min(padded.maxZ(), written.maxZ()+1));
        return area(window) * window.getYSpan() <= StructureCapture.MAX_VOLUME ? window : written;
    }

    static boolean ignored(BlockState state) {
        return state.isAir() || state.is(Blocks.BARRIER) || state.is(Blocks.LIGHT)
                || state.is(Blocks.STRUCTURE_VOID) || state.is(Blocks.JIGSAW) || state.is(Blocks.STRUCTURE_BLOCK);
    }

    // 只有无背景的平台路径才能直接按非空格测高。按区段跳过空气，边沿按实际工作区裁剪。
    static final class Written {
        private final BoundingBox area;
        private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        private BoundingBox extent;

        Written(BoundingBox area) { this.area = area; }

        void include(LevelChunkSection section, int x0, int y0, int z0) {
            if (section.hasOnlyAir()) return;
            int x1 = Math.min(x0+15, area.maxX()), z1 = Math.min(z0+15, area.maxZ());
            for (int y = 0; y < 16; y++) {
                for (int z = Math.max(z0, area.minZ()); z <= z1; z++) {
                    for (int x = Math.max(x0, area.minX()); x <= x1; x++) {
                        if (ignored(section.getBlockState(x & 15, y, z & 15))) continue;
                        cursor.set(x, y0+y, z);
                        if (extent == null) extent = new BoundingBox(cursor);
                        else extent.encapsulate(cursor);
                    }
                }
            }
        }

        BoundingBox result() { return extent; }
    }
}
