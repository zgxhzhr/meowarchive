package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;

import java.util.List;

/** 共享面片和立方体面序。流体角高、头颅贴图和兜底模型使用同一顶点顺序。 */
final class StructureMesh {
    private StructureMesh() {
    }

    /** 一个待输出的四边形：4 个顶点的局部坐标与 sprite 局部 UV。 */
    static final class Quad {
        final float[] xyz = new float[12];
        final float[] uv = new float[8];
        float r;
        float g;
        float b;
        int sprite;
        int tintIndex = -1;
        int whiteFallback = 0xffffff;
        float shade;

        /** 原版 1.14 每个顶点占 7 个整数，模组可能在 UV 后追加属性。 */
        boolean readVertices(int[] vertices) {
            if (vertices == null || vertices.length < 24 || vertices.length % 4 != 0) return false;
            int stride = vertices.length / 4;
            for (int i = 0; i < 4; i++) {
                int base = i * stride;
                xyz[i * 3] = Float.intBitsToFloat(vertices[base]);
                xyz[i * 3 + 1] = Float.intBitsToFloat(vertices[base + 1]);
                xyz[i * 3 + 2] = Float.intBitsToFloat(vertices[base + 2]);
                uv[i * 2] = Float.intBitsToFloat(vertices[base + 4]);
                uv[i * 2 + 1] = Float.intBitsToFloat(vertices[base + 5]);
            }
            return true;
        }
    }

    /** 立方体六个面：顶点按「本面平面内的 U/V」排好，顺序与 {@link #CUBE_FACES} 一致。 */
    static final Direction[] CUBE_DIRECTIONS = {
            Direction.UP, Direction.DOWN, Direction.SOUTH, Direction.NORTH, Direction.EAST,
            Direction.WEST
    };

    static final float[][][] CUBE_FACES = {
            {{0, 1, 0, 0, 0}, {0, 1, 1, 0, 1}, {1, 1, 1, 1, 1}, {1, 1, 0, 1, 0}},
            {{0, 0, 1, 0, 0}, {0, 0, 0, 0, 1}, {1, 0, 0, 1, 1}, {1, 0, 1, 1, 0}},
            {{0, 0, 1, 0, 1}, {1, 0, 1, 1, 1}, {1, 1, 1, 1, 0}, {0, 1, 1, 0, 0}},
            {{1, 0, 0, 0, 1}, {0, 0, 0, 1, 1}, {0, 1, 0, 1, 0}, {1, 1, 0, 0, 0}},
            {{1, 0, 1, 0, 1}, {1, 0, 0, 1, 1}, {1, 1, 0, 1, 0}, {1, 1, 1, 0, 0}},
            {{0, 0, 0, 0, 1}, {0, 0, 1, 1, 1}, {0, 1, 1, 1, 0}, {0, 1, 0, 0, 0}},
    };

    /** 每个面的明暗系数，按 UP/DOWN/SOUTH/NORTH/EAST/WEST 排列。 */
    static final float[] CUBE_SHADES = {1.0F, 0.5F, 0.8F, 0.8F, 0.6F, 0.6F};

    /** 将渲染器输出的局部坐标移到结构内，解析贴图时只改写副本的 UV。 */
    static boolean appendCaptured(List<Quad> out, List<BlockEntityModelCapture.Quad> quads,
                                  StructureAtlas atlas, float ox, float oy, float oz,
                                  List<TextureAtlasSprite> preferred) {
        int previousSize = out.size();
        for (BlockEntityModelCapture.Quad source : quads) {
            Quad quad = new Quad();
            for (int v = 0; v < 4; v++) {
                quad.xyz[v * 3] = source.xyz[v * 3] + ox;
                quad.xyz[v * 3 + 1] = source.xyz[v * 3 + 1] + oy;
                quad.xyz[v * 3 + 2] = source.xyz[v * 3 + 2] + oz;
            }
            System.arraycopy(source.uv, 0, quad.uv, 0, quad.uv.length);
            int sprite = atlas.resolve(source.texture, quad.uv, preferred);
            if (sprite < 0) {
                continue;
            }
            quad.r = source.r;
            quad.g = source.g;
            quad.b = source.b;
            quad.sprite = sprite;
            out.add(quad);
        }
        return out.size() > previousSize;
    }
}
