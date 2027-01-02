package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.Quad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.AbstractBannerBlock;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.awt.image.BufferedImage;
import java.util.List;

import static io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.CUBE_DIRECTIONS;
import static io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.CUBE_FACES;
import static io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.CUBE_SHADES;

/** 缺少模型几何时，尝试用交叉贴片、六面投影或粒子贴图补全。 */
final class StructureFallbackMesh {
    /** 立方体单面的像素尺寸：告示牌文字要看得清，又不能把图集撑爆。 */
    private static final int FACE_SIZE = 64;

    private StructureFallbackMesh() {
    }

    static void append(List<Quad> out, BlockState state, CompoundTag tag,
                       TextureAtlasSprite particle, StructureAtlas atlas, boolean blankModel) {
        // 方块明确不为该状态创建实体时，既不补六面投影，也不补粒子立方体。
        if (!BlockEntityModelCapture.capturePart(state, tag).isPresent()) {
            return;
        }
        if (prefersBillboard(state) && appendBillboard(out, state, tag, atlas)) return;
        // blankModel：烘焙模型本身没有任何面片（游戏用空模型表示这格不画方块，如隐形光源、
        // 结构空位）。仍然尝试一次方块实体投影，但没有渲染器时不能再拿粒子贴图造外壳。
        if (!appendBlockEntityCube(out, state, tag, atlas) && !blankModel) appendFallbackCube(out, particle, atlas);
    }

    /**
     * 方块实体主导的状态（模型本身没有四边形）：六个正投影方向各渲染一张。
     *
     * <p>不能直接把整张图贴到一整个方块上——头颅只有半格、旗帜只有两像素厚，
     * 那样会被拉成一整个方块。这里先用每面实际不透明像素的范围（U/V）反推出
     * 物体在方块内的包围盒，再把六张图各自裁到自己的范围、贴到包围盒对应的那面上。
     * 一面都没画出来时返回 false，由调用方退回粒子图标。
     */
    private static boolean appendBlockEntityCube(List<Quad> out, BlockState state, CompoundTag tag,
                                                 StructureAtlas atlas) {
        int faces = CUBE_DIRECTIONS.length;
        BufferedImage[] images = new BufferedImage[faces];
        float[][] regions = new float[faces][];
        boolean any = false;
        for (int f = 0; f < faces; f++) {
            try {
                images[f] = BlockIconRenderer.renderCubeFace(state, BlockPos.ZERO, tag, FACE_SIZE,
                        CUBE_DIRECTIONS[f]);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("结构方块实体渲染失败 {}: {}", state, t.toString());
                continue;
            }
            if (images[f] == null) {
                continue;
            }
            int[] pixels = opaqueBounds(images[f]);
            if (pixels == null) {
                images[f] = null;
                continue;
            }
            regions[f] = new float[]{pixels[0] / (float) FACE_SIZE, pixels[1] / (float) FACE_SIZE,
                    (pixels[2] + 1) / (float) FACE_SIZE, (pixels[3] + 1) / (float) FACE_SIZE};
            any = true;
        }
        if (!any) {
            return false;
        }
        float[] box = boxOfFaces(regions);
        for (int f = 0; f < faces; f++) {
            if (images[f] == null) {
                continue;
            }
            appendBoxFace(out, f, atlas.add(images[f]), regions[f], box);
        }
        return true;
    }

    /** 返回不透明内容的像素范围 {x0, y0, x1, y1}，全透明时返回 null。 */
    private static int[] opaqueBounds(BufferedImage image) {
        int x0 = Integer.MAX_VALUE;
        int y0 = Integer.MAX_VALUE;
        int x1 = -1;
        int y1 = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (((image.getRGB(x, y) >>> 24) & 0xFF) > 8) {
                    if (x < x0) {
                        x0 = x;
                    }
                    if (x > x1) {
                        x1 = x;
                    }
                    if (y < y0) {
                        y0 = y;
                    }
                    if (y > y1) {
                        y1 = y;
                    }
                }
            }
        }
        return x1 < 0 ? null : new int[]{x0, y0, x1, y1};
    }

    /**
     * 六个面的内容范围（U/V，0~1）反推方块内的包围盒 {x0,y0,z0,x1,y1,z1}。
     * 每个轴取「看得到这个轴的那两个面」的最大范围；某个轴完全没数据时退回整格。
     */
    private static float[] boxOfFaces(float[][] regions) {
        float x0 = 1.0F, y0 = 1.0F, z0 = 1.0F;
        float x1 = 0.0F, y1 = 0.0F, z1 = 0.0F;
        for (int f = 0; f < regions.length; f++) {
            float[] r = regions[f];
            if (r == null) {
                continue;
            }
            float u0 = r[0], v0 = r[1], u1 = r[2], v1 = r[3];
            switch (f) {
                case 0: {          // UP：u→x，v→z
                    x0 = Math.min(x0, u0);
                    x1 = Math.max(x1, u1);
                    z0 = Math.min(z0, v0);
                    z1 = Math.max(z1, v1);
                    break;
                }
                case 1: {          // DOWN：u→x，v→-z
                    x0 = Math.min(x0, u0);
                    x1 = Math.max(x1, u1);
                    z0 = Math.min(z0, 1.0F - v1);
                    z1 = Math.max(z1, 1.0F - v0);
                    break;
                }
                case 2: {          // SOUTH：u→x，v→-y
                    x0 = Math.min(x0, u0);
                    x1 = Math.max(x1, u1);
                    y0 = Math.min(y0, 1.0F - v1);
                    y1 = Math.max(y1, 1.0F - v0);
                    break;
                }
                case 3: {          // NORTH：u→-x，v→-y
                    x0 = Math.min(x0, 1.0F - u1);
                    x1 = Math.max(x1, 1.0F - u0);
                    y0 = Math.min(y0, 1.0F - v1);
                    y1 = Math.max(y1, 1.0F - v0);
                    break;
                }
                case 4: {          // EAST：u→-z，v→-y
                    z0 = Math.min(z0, 1.0F - u1);
                    z1 = Math.max(z1, 1.0F - u0);
                    y0 = Math.min(y0, 1.0F - v1);
                    y1 = Math.max(y1, 1.0F - v0);
                    break;
                }
                case 5: {          // WEST：u→z，v→-y
                    z0 = Math.min(z0, u0);
                    z1 = Math.max(z1, u1);
                    y0 = Math.min(y0, 1.0F - v1);
                    y1 = Math.max(y1, 1.0F - v0);
                    break;
                }
                default: {
                }
            }
        }
        if (x1 - x0 < 1.0E-3F) {
            x0 = 0.0F;
            x1 = 1.0F;
        }
        if (y1 - y0 < 1.0E-3F) {
            y0 = 0.0F;
            y1 = 1.0F;
        }
        if (z1 - z0 < 1.0E-3F) {
            z0 = 0.0F;
            z1 = 1.0F;
        }
        return new float[]{x0, y0, z0, x1, y1, z1};
    }

    /** 把一个面的四边形画到包围盒对应那一面上，UV 只取该面图的有效区域。 */
    private static void appendBoxFace(List<Quad> out, int faceIndex, int spriteIndex,
                                      float[] region, float[] box) {
        Quad quad = new Quad();
        float[][] face = CUBE_FACES[faceIndex];
        for (int v = 0; v < 4; v++) {
            quad.xyz[v * 3] = box[0] + face[v][0] * (box[3] - box[0]);
            quad.xyz[v * 3 + 1] = box[1] + face[v][1] * (box[4] - box[1]);
            quad.xyz[v * 3 + 2] = box[2] + face[v][2] * (box[5] - box[2]);
            quad.uv[v * 2] = region[0] + face[v][3] * (region[2] - region[0]);
            quad.uv[v * 2 + 1] = region[1] + face[v][4] * (region[3] - region[1]);
        }
        // 离屏渲染里已经打过光，这里不再压暗
        quad.r = 1.0F;
        quad.g = 1.0F;
        quad.b = 1.0F;
        quad.sprite = spriteIndex;
        out.add(quad);
    }

    /**
     * 头颅、旗帜这类「不是一整个方块」的方块实体：用两片交叉的竖面代替六面包围盒。
     *
     * <p>六面包围盒会把三面投影贴到四面墙上，旗帜因此四面都是旗、头颅变成半透明方盒；
     * 交叉竖面各用自己方向的投影（正面看是旗面、侧面看是布边），并且取景放宽到两格高，
     * 旗帜这种两格高的模型才不会被裁掉。
     */
    private static boolean appendBillboard(List<Quad> out, BlockState state, CompoundTag tag,
                                           StructureAtlas atlas) {
        BufferedImage front = null;
        BufferedImage side = null;
        try {
            front = BlockIconRenderer.renderBillboardFace(state, BlockPos.ZERO, tag, FACE_SIZE,
                    Direction.SOUTH);
            side = BlockIconRenderer.renderBillboardFace(state, BlockPos.ZERO, tag, FACE_SIZE,
                    Direction.EAST);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("结构图标渲染失败 {}: {}", state, t.toString());
        }
        int[] fp = front == null ? null : opaqueBounds(front);
        int[] sp = side == null ? null : opaqueBounds(side);
        if (fp == null && sp == null) {
            return false;
        }
        float size = FACE_SIZE;
        // 取景框：水平方向覆盖 -0.5~1.5，竖直方向覆盖 0~2
        float yTop = -10.0F;
        float yBot = 10.0F;
        if (fp != null) {
            yTop = Math.max(yTop, 2.0F - 2.0F * fp[1] / size);
            yBot = Math.min(yBot, 2.0F - 2.0F * (fp[3] + 1) / size);
        }
        if (sp != null) {
            yTop = Math.max(yTop, 2.0F - 2.0F * sp[1] / size);
            yBot = Math.min(yBot, 2.0F - 2.0F * (sp[3] + 1) / size);
        }
        float x0 = 0.0F;
        float x1 = 1.0F;
        if (fp != null) {
            x0 = 2.0F * fp[0] / size - 0.5F;
            x1 = 2.0F * (fp[2] + 1) / size - 0.5F;
        }
        float z0 = 0.0F;
        float z1 = 1.0F;
        if (sp != null) {
            z0 = 1.5F - 2.0F * (sp[2] + 1) / size;
            z1 = 1.5F - 2.0F * sp[0] / size;
        }
        if (fp != null) {
            Quad quad = new Quad();
            float zMid = (z0 + z1) * 0.5F;
            setBillboardCorner(quad, 0, x0, yBot, zMid, fp[0] / size, (fp[3] + 1) / size);
            setBillboardCorner(quad, 1, x1, yBot, zMid, (fp[2] + 1) / size, (fp[3] + 1) / size);
            setBillboardCorner(quad, 2, x1, yTop, zMid, (fp[2] + 1) / size, fp[1] / size);
            setBillboardCorner(quad, 3, x0, yTop, zMid, fp[0] / size, fp[1] / size);
            quad.sprite = atlas.add(front);
            out.add(quad);
        }
        if (sp != null) {
            Quad quad = new Quad();
            float xMid = (x0 + x1) * 0.5F;
            // EAST 视角下 u 与 z 反向：u 越大 z 越小
            setBillboardCorner(quad, 0, xMid, yBot, z1, sp[0] / size, (sp[3] + 1) / size);
            setBillboardCorner(quad, 1, xMid, yBot, z0, (sp[2] + 1) / size, (sp[3] + 1) / size);
            setBillboardCorner(quad, 2, xMid, yTop, z0, (sp[2] + 1) / size, sp[1] / size);
            setBillboardCorner(quad, 3, xMid, yTop, z1, sp[0] / size, sp[1] / size);
            quad.sprite = atlas.add(side);
            out.add(quad);
        }
        return true;
    }

    private static void setBillboardCorner(Quad quad, int index, float x, float y, float z,
                                           float u, float v) {
        quad.xyz[index * 3] = x;
        quad.xyz[index * 3 + 1] = y;
        quad.xyz[index * 3 + 2] = z;
        quad.uv[index * 2] = u;
        quad.uv[index * 2 + 1] = v;
        // 离屏渲染里已经打过光，不再压暗
        quad.r = 1.0F;
        quad.g = 1.0F;
        quad.b = 1.0F;
    }

    /** 哪些方块实体适合用交叉竖面：旗帜（两格高、薄片）与头颅（半格大小）。 */
    private static boolean prefersBillboard(BlockState state) {
        return state.getBlock() instanceof AbstractBannerBlock
                || state.getBlock() instanceof AbstractSkullBlock;
    }

    /** 模型没有面片时的兜底立方体：用粒子图标把六个面贴上。 */
    // 只拦截用粒子造外壳的最后一步：缺失精灵、游戏缺失纹理和水都不能当方块外壳。
    static boolean usableParticle(ResourceLocation id) {
        return !new ResourceLocation("minecraft", "missingno").equals(id) && !StructureFluids.waterTexture(id);
    }

    private static void appendFallbackCube(List<Quad> out, TextureAtlasSprite sprite, StructureAtlas atlas) {
        // 水和缺失纹理都不能充当方块外壳。
        if (sprite == null || !usableParticle(sprite.getName())) {
            return;
        }
        int spriteIndex = atlas.indexOf(sprite);
        for (int f = 0; f < CUBE_FACES.length; f++) {
            appendCubeFace(out, f, spriteIndex, CUBE_SHADES[f]);
        }
    }

    private static void appendCubeFace(List<Quad> out, int faceIndex, int spriteIndex, float shade) {
        Quad quad = new Quad();
        float[][] face = CUBE_FACES[faceIndex];
        for (int v = 0; v < 4; v++) {
            quad.xyz[v * 3] = face[v][0];
            quad.xyz[v * 3 + 1] = face[v][1];
            quad.xyz[v * 3 + 2] = face[v][2];
            quad.uv[v * 2] = face[v][3];
            quad.uv[v * 2 + 1] = face[v][4];
        }
        quad.r = shade;
        quad.g = shade;
        quad.b = shade;
        quad.sprite = spriteIndex;
        out.add(quad);
    }
}
