package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import io.github.zgxhzhr.meowarchive.exporter.render.FluidIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.Quad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.CUBE_DIRECTIONS;
import static io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.CUBE_FACES;
import static io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.CUBE_SHADES;

/** 根据相邻格子的流体高度、朝向及遮挡情况生成流体表面。 */
final class StructureFluidMesh {
    private StructureFluidMesh() {
    }

    private record FluidSprites(int top, int side) {
    }

    /** 每种流体只查一次平台纹理与着色。不同液位共享贴图，几何仍逐格计算。 */
    private static FluidSprites loadFluidSprites(Fluid fluid, StructureAtlas atlas, Map<String, Integer> cache, boolean localWater) {
        boolean water = fluid.isSame(Fluids.WATER);
        int tint = water && localWater ? -1 : StructureFluids.tint(fluid, Services.PLATFORM.fluidTint(fluid));
        ResourceLocation still = Services.PLATFORM.fluidStillTexture(fluid);
        if (still == null) {
            still = StructureFluids.stillTexture(fluid);
        }
        int top = fluidSprite(atlas, cache, still, tint);
        ResourceLocation flowing = Services.PLATFORM.fluidFlowingTexture(fluid);
        if (flowing == null && (water || fluid.isSame(Fluids.LAVA))) {
            flowing = new ResourceLocation(water ? "block/water_flow" : "block/lava_flow");
        }
        int side = flowing == null || flowing.equals(still) ? top : fluidSprite(atlas, cache, flowing, tint);
        return new FluidSprites(top < 0 ? side : top, side < 0 ? top : side);
    }

    static int terrainSprite(Fluid fluid, StructureAtlas atlas, Map<String, Integer> cache) {
        var texture = Services.PLATFORM.fluidStillTexture(fluid);
        return fluidSprite(atlas, cache, texture != null ? texture : StructureFluids.stillTexture(fluid),
                StructureFluids.tint(fluid, Services.PLATFORM.fluidTint(fluid)));
    }

    static void append(StructureData data, StructureAtlas atlas, FluidState[] fluids, List<Quad> out) {
        Map<Fluid, FluidSprites> byFluid = new IdentityHashMap<>();
        Map<String, Integer> cache = new HashMap<>();
        FluidSprites[] sprites = new FluidSprites[fluids.length];
        for (int i = 0; i < fluids.length; i++) {
            if (fluids[i] != null) {
                sprites[i] = byFluid.computeIfAbsent(fluids[i].getType(), f -> loadFluidSprites(f, atlas, cache, data.terrainBiomes != null));
            }
        }
        if (byFluid.isEmpty()) {
            return;
        }
        // 浏览器从状态表重建水和岩浆，其他流体仍由导出端生成网格。
        FluidView view = new FluidView(data);
        int overlay = -1;
        if (byFluid.keySet().stream().anyMatch(f -> f.isSame(Fluids.WATER))
                && data.states.stream().anyMatch(StructureFluids::waterOverlay)) {
            overlay = fluidSprite(atlas, cache, new ResourceLocation("block/water_overlay"),
                    data.terrainBiomes != null ? -1 : StructureFluids.tint(Fluids.WATER, Services.PLATFORM.fluidTint(Fluids.WATER)));
        }
        atlas.motion.shapes(view);
        atlas.motion.overlay = overlay;
        for (int i = 0; i < fluids.length; i++) {
            if (sprites[i] == null || sprites[i].top() < 0) continue;
            Fluid fluid = fluids[i].getType();
            if (!fluid.isSame(Fluids.WATER) && !fluid.isSame(Fluids.LAVA)) continue;
            if (data.states.get(i).is(Blocks.BUBBLE_COLUMN)) {
                atlas.motion.bubble = atlas.indexOfTexture(new ResourceLocation("textures/particle/bubble.png"));
            }
            // -1 保留含水方块本身，0 水源，1..7 水平流，8 下落。
            int level = !StructureFluids.fluidOnly(data.states.get(i)) ? -1
                    : fluids[i].isSource() ? 0 : fluids[i].getAmount() == 8 ? 8 : 8 - fluids[i].getAmount();
            atlas.motion.fluid(fluid.isSame(Fluids.WATER) ? "water" : "lava", i, level,
                    sprites[i].top(), sprites[i].side());
            sprites[i] = null;
        }
        if (data.terrainRegion) {
            if (data.terrainBiomes != null) atlas.motion.waterColors(data.terrainBiomes);
            return;
        }
        for (int cell = 0; cell < data.cells.length; cell++) {
            int si = data.cells[cell];
            if (si < 0 || sprites[si] == null || sprites[si].top() < 0) {
                continue;
            }
            int x = cell % data.sizeX;
            int z = (cell / data.sizeX) % data.sizeZ;
            int y = cell / (data.sizeX * data.sizeZ);
            FluidState fluidState = fluids[si];
            Fluid fluid = fluidState.getType();
            int topSprite = sprites[si].top();
            int sideSprite = sprites[si].side();
            boolean above = sameFluidCell(data, x, y + 1, z, fluid);
            float own = Math.max(1.0F / 16.0F, Math.min(1.0F, fluidState.getOwnHeight()));
            float height = above ? 1.0F : own;
            float[] corners = fluidCorners(data, x, y, z, fluid, height);
            BlockPos pos = new BlockPos(x, y, z);
            boolean bottom = !sameFluidCell(data, x, y - 1, z, fluid)
                    && view.visible(pos, Direction.DOWN, 8 / 9F);
            float inset = bottom ? 0.001F : 0;
            float min = Math.min(Math.min(corners[0], corners[1]), Math.min(corners[2], corners[3]));
            if (!above && !view.occluded(pos.above(), Direction.UP, min)) {
                for (int i = 0; i < corners.length; i++) corners[i] -= 0.001F;
                var flow = fluidState.getFlow(view, pos);
                Quad top = appendFluidFace(out, 0, x, y, z, topSprite, corners, inset);
                if (flow.x != 0 || flow.z != 0) {
                    top.sprite = sideSprite;
                    double angle = Math.atan2(flow.z, flow.x) - Math.PI / 2;
                    float sin = (float) Math.sin(angle) / 4, cos = (float) Math.cos(angle) / 4;
                    for (int v = 0; v < 4; v++) {
                        float u = top.uv[v * 2] * 2 - 1, t = top.uv[v * 2 + 1] * 2 - 1;
                        top.uv[v * 2] = 0.5F + u * cos + t * sin;
                        top.uv[v * 2 + 1] = 0.5F + t * cos - u * sin;
                    }
                }
            }
            if (bottom) appendFluidFace(out, 1, x, y, z, topSprite, corners, inset);
            for (int face = 2; face < 6; face++) {
                Direction dir = CUBE_DIRECTIONS[face];
                if (sameFluidCell(data, x + dir.getStepX(), y, z + dir.getStepZ(), fluid)) continue;
                float edge = Math.max(corners[corner(face, 0)], corners[corner(face, 1)]);
                if (view.visible(pos, dir, edge)) {
                    boolean glass = overlay >= 0 && fluid.isSame(Fluids.WATER)
                            && StructureFluids.waterOverlay(view.getBlockState(pos.relative(dir)));
                    appendFluidFace(out, face, x, y, z, glass ? overlay : sideSprite, corners, inset);
                }
            }
        }
    }

    private static int corner(int face, int vertex) {
        float[] v = CUBE_FACES[face][vertex];
        return (int) v[0] * 2 + (int) v[2];
    }

    /** 水面四角高度，按原版 FluidRenderer 的加权平均规则计算，非固体邻格按 0 参与。 */
    private static float[] fluidCorners(StructureData data, int x, int y, int z, Fluid fluid, float height) {
        float[] corners = new float[4];
        if (height >= 1.0F) {
            java.util.Arrays.fill(corners, 1.0F);
            return corners;
        }
        for (int cx = 0; cx <= 1; cx++) {
            for (int cz = 0; cz <= 1; cz++) {
                int sx = cx == 0 ? -1 : 1;
                int sz = cz == 0 ? -1 : 1;
                float sideX = fluidHeightAt(data, x + sx, y, z, fluid);
                float sideZ = fluidHeightAt(data, x, y, z + sz, fluid);
                corners[cx * 2 + cz] = averageCornerHeight(data, height, sideX, sideZ,
                        x + sx, y, z + sz, fluid);
            }
        }
        return corners;
    }

    private static float averageCornerHeight(StructureData data, float own, float sideA, float sideB,
                                             int diagX, int y, int diagZ, Fluid fluid) {
        if (sideA >= 1.0F || sideB >= 1.0F) {
            return 1.0F;
        }
        float[] acc = new float[2];
        if (sideA > 0.0F || sideB > 0.0F) {
            float diag = fluidHeightAt(data, diagX, y, diagZ, fluid);
            if (diag >= 1.0F) {
                return 1.0F;
            }
            addWeightedHeight(acc, diag);
        }
        addWeightedHeight(acc, own);
        addWeightedHeight(acc, sideA);
        addWeightedHeight(acc, sideB);
        return acc[1] <= 0.0F ? own : acc[0] / acc[1];
    }

    private static void addWeightedHeight(float[] acc, float h) {
        if (h >= 0.8F) {
            acc[0] += h * 10.0F;
            acc[1] += 10.0F;
        } else if (h >= 0.0F) {
            acc[0] += h;
            acc[1] += 1.0F;
        }
    }

    private static float fluidHeightAt(StructureData data, int x, int y, int z, Fluid fluid) {
        if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) {
            return 0.0F;
        }
        int si = data.cells[data.index(x, y, z)];
        if (si < 0 || si >= data.states.size()) {
            return 0.0F;
        }
        BlockState state = data.states.get(si);
        FluidState other = state.getFluidState();
        if (!other.isEmpty() && other.getType().isSame(fluid)) {
            if (sameFluidCell(data, x, y + 1, z, fluid)) {
                return 1.0F;
            }
            return Math.max(1.0F / 16.0F, Math.min(1.0F, other.getOwnHeight()));
        }
        return state.getMaterial().isSolid() ? -1.0F : 0.0F;
    }

    private static int fluidSprite(StructureAtlas atlas, Map<String, Integer> fluidSpriteCache,
                                   ResourceLocation texture, int tint) {
        String key = texture + "|" + tint;
        Integer cached = fluidSpriteCache.get(key);
        if (cached != null) {
            return cached;
        }
        BufferedImage image;
        try {
            image = FluidIconRenderer.loadStillIcon(texture, tint, 0);
        } catch (Throwable t) {
            image = null;
        }
        if (image == null) {
            fluidSpriteCache.put(key, -1);
            return -1;
        }
        int index = atlas.add(image);
        String path = texture.getPath();
        ResourceLocation file = new ResourceLocation(texture.getNamespace(),
                (path.startsWith("textures/") ? "" : "textures/")
                        + path + (path.endsWith(".png") ? "" : ".png"));
        atlas.motion.capture(index, file, image.getWidth(), image.getHeight(), tint, 255);
        fluidSpriteCache.put(key, index);
        return index;
    }

    private static boolean sameFluidCell(StructureData data, int x, int y, int z, Fluid fluid) {
        if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) {
            return false;
        }
        int si = data.cells[data.index(x, y, z)];
        if (si < 0 || si >= data.states.size()) {
            return false;
        }
        FluidState other = data.states.get(si).getFluidState();
        return !other.isEmpty() && other.getType().isSame(fluid);
    }

    private static Quad appendFluidFace(List<Quad> out, int faceIndex, int bx, int by, int bz,
                                        int spriteIndex, float[] corners, float bottom) {
        Quad quad = new Quad();
        float[][] face = CUBE_FACES[faceIndex];
        Direction dir = CUBE_DIRECTIONS[faceIndex];
        boolean side = faceIndex >= 2;
        for (int v = 0; v < 4; v++) {
            float height = face[v][1] > 0 ? corners[corner(faceIndex, v)] : bottom;
            quad.xyz[v * 3] = bx + face[v][0] - dir.getStepX() * 0.001F;
            quad.xyz[v * 3 + 1] = by + height;
            quad.xyz[v * 3 + 2] = bz + face[v][2] - dir.getStepZ() * 0.001F;
            quad.uv[v * 2] = side ? (1 - face[v][3]) * 0.5F : face[v][3];
            quad.uv[v * 2 + 1] = side ? (1 - (face[v][1] > 0 ? height : 0)) * 0.5F : face[v][4];
        }
        quad.r = quad.g = quad.b = CUBE_SHADES[faceIndex];
        quad.sprite = spriteIndex;
        out.add(quad);
        return quad;
    }
}
