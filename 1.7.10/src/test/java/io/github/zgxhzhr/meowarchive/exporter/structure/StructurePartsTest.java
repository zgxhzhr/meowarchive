package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StructurePartsTest {
    /** 构造一个 23 数/面的四边形；顶点坐标决定包围盒。 */
    private static JsonArray quad(float x0, float y0, float z0, float x1, float y1, float z1) {
        JsonArray face = new JsonArray();
        float[][] verts = {{x0, y1, z0}, {x0, y0, z0}, {x1, y0, z1}, {x1, y1, z1}};
        for (float[] p : verts) {
            face.add(new JsonPrimitive(p[0]));
            face.add(new JsonPrimitive(p[1]));
            face.add(new JsonPrimitive(p[2]));
            face.add(new JsonPrimitive(0f));
            face.add(new JsonPrimitive(0f));
        }
        face.add(new JsonPrimitive(1f));
        face.add(new JsonPrimitive(1f));
        face.add(new JsonPrimitive(1f));
        return face;
    }

    /** 复制 JsonArray 并替换其中一个元素（旧版 Gson 2.2.4 的 JsonArray 没有 set）。 */
    private static JsonArray replace(JsonArray source, int index, JsonElement value) {
        JsonArray copy = new JsonArray();
        for (int i = 0; i < source.size(); i++) {
            copy.add(i == index ? value : source.get(i));
        }
        return copy;
    }

    private static JsonObject model(String id, JsonArray... faces) {
        JsonObject model = new JsonObject();
        model.addProperty("id", id);
        model.addProperty("translucent", false);
        JsonArray q = new JsonArray();
        for (JsonArray face : faces) {
            q.addAll(face);
        }
        model.add("q", q);
        return model;
    }

    private static JsonArray states(JsonObject... models) {
        JsonArray states = new JsonArray();
        for (JsonObject model : models) {
            states.add(model);
        }
        return states;
    }

    private static StructureData data(int sizeX, int sizeY, int sizeZ) {
        return new StructureData(new ResourceLocation("demo", "probe"), sizeX, sizeY, sizeZ);
    }

    private static void put(StructureData data, int x, int y, int z, int state) {
        data.cells[data.index(x, y, z)] = state;
    }

    private static Set<Integer> hide(JsonArray states, StructureData data) {
        Set<Integer> hidden = new HashSet<>();
        new StructureParts(states).hideCopies(data, hidden);
        return hidden;
    }

    private static Set<Integer> set(Integer... values) {
        return new HashSet<>(Arrays.asList(values));
    }

    /** 23 数/面的完整双格模型：沿 X 或 Z 单侧伸出 span 格，包围盒从锚点覆盖到相邻格中心。 */
    private static JsonArray lateralFace(boolean alongX, int span) {
        JsonArray face = new JsonArray();
        for (int i = 0; i < 23; i++) {
            float value = 0f;
            if (i == 10) {
                value = alongX ? span : 1f;
            } else if (i == 12) {
                value = alongX ? 1f : span;
            }
            face.add(new JsonPrimitive(value));
        }
        return face;
    }

    private static JsonObject lateralModel(String id, boolean alongX, int span) {
        return model(id, lateralFace(alongX, span));
    }

    /**
     * 1.7.10 的结构状态 id 只有 {@code mod:block@meta}，不含 part/half 等属性，
     * 因此每格都会保留原模型（不会误藏任何格子）。
     */
    @Test
    void realStateIdsWithoutPartPropertiesKeepEveryCell() {
        JsonArray fullTwoCells = quad(0, 0, 0, 1, 1, 2);
        JsonArray states = states(
                model("demo:bed@0", fullTwoCells),
                model("demo:bed@1", fullTwoCells));
        StructureData data = data(1, 1, 2);
        put(data, 0, 0, 0, 0);
        put(data, 0, 0, 1, 1);
        assertEquals(set(), hide(states, data));
    }

    /**
     * 以下用带属性的 id 验证 StructureParts 的部件归并规则本身。
     * 1.7.10 的真实状态 id 不会产生这种形式（见上一个测试），但该类与 1.8.9/1.12.2/1.13.2 同源，
     * 这里在 1.7.10 的 JUnit 环境里跑通同一套 Java 8 规则：床、上下半、棋盘、越界与几何差异。
     */
    @Test
    void bedHidesOnlyWhenFacingAndModelMatch() {
        JsonArray headAnchored = quad(0, 0, 0, 1, 1, 2);
        JsonArray footAnchored = quad(0, 0, -1, 1, 1, 1);

        // head 模型覆盖 +z 的 foot：head 隐藏 foot
        JsonArray bed = states(
                model("Block{demo:bed}[facing=north,half=head]", headAnchored),
                model("Block{demo:bed}[facing=north,half=foot]", headAnchored));
        StructureData data = data(1, 1, 2);
        put(data, 0, 0, 0, 0);
        put(data, 0, 0, 1, 1);
        assertEquals(set(1), hide(bed, data));

        // foot 模型覆盖 -z 的 head：foot 隐藏 head
        JsonArray bedFromFoot = states(
                model("Block{demo:bed}[facing=north,half=head]", footAnchored),
                model("Block{demo:bed}[facing=north,half=foot]", footAnchored));
        assertEquals(set(0), hide(bedFromFoot, data));

        // 朝向不匹配，不隐藏
        JsonArray bedWrongFacing = states(
                model("Block{demo:bed}[facing=east,half=head]", headAnchored),
                model("Block{demo:bed}[facing=north,half=foot]", headAnchored));
        assertEquals(set(), hide(bedWrongFacing, data));

        // 缺少 head 主格，foot 保留
        StructureData orphan = data(1, 1, 2);
        put(orphan, 0, 0, 1, 0);
        JsonArray onlyFoot = states(model("Block{demo:bed}[facing=north,half=foot]", headAnchored));
        assertEquals(set(), hide(onlyFoot, orphan));

        // 两半几何不同（UV 不同），不合并
        JsonArray different = replace(quad(0, 0, 0, 1, 1, 2), 3, new JsonPrimitive(0.5f));
        JsonArray bedDifferent = states(
                model("Block{demo:bed}[facing=north,half=head]", headAnchored),
                model("Block{demo:bed}[facing=north,half=foot]", different));
        assertEquals(set(), hide(bedDifferent, data));
    }

    @Test
    void verticalHalfHidesTheOtherHalfOnlyForSameModel() {
        // lower 锚定（local y 0..2）→ upper 隐藏
        JsonArray lowerAnchored = quad(0, 0, 0, 1, 2, 1);
        JsonArray halves = states(
                model("demo:double[half=lower]", lowerAnchored),
                model("demo:double[half=upper]", lowerAnchored));
        StructureData data = data(1, 2, 1);
        put(data, 0, 0, 0, 0);
        put(data, 0, 1, 0, 1);
        assertEquals(set(1), hide(halves, data));

        // upper 锚定（local y -1..1）→ lower 隐藏
        JsonArray upperAnchored = quad(0, -1, 0, 1, 1, 1);
        JsonArray halvesFromUpper = states(
                model("demo:double[half=lower]", upperAnchored),
                model("demo:double[half=upper]", upperAnchored));
        assertEquals(set(0), hide(halvesFromUpper, data));

        // 几何不同：upper 只有单格模型，不隐藏
        JsonArray single = quad(0, 0, 0, 1, 1, 1);
        JsonArray mismatched = states(
                model("demo:double[half=lower]", lowerAnchored),
                model("demo:double[half=upper]", single));
        assertEquals(set(), hide(mismatched, data));
    }

    @Test
    void centerHidesSurroundingCopiesOnCheckerboard() {
        JsonArray full = quad(-1, 0, -1, 2, 1, 2);
        JsonArray board = states(
                model("demo:board[part=center]", full),
                model("demo:board[part=edge]", full));
        StructureData data = data(3, 1, 3);
        for (int z = 0; z < 3; z++) {
            for (int x = 0; x < 3; x++) {
                put(data, x, 0, z, x == 1 && z == 1 ? 0 : 1);
            }
        }
        Set<Integer> hidden = hide(board, data);
        assertEquals(8, hidden.size());
        for (int value : hidden) {
            int x = value % 3;
            int z = value / 3;
            assertEquals(false, x == 1 && z == 1, "center must stay visible");
        }
    }

    @Test
    void edgeOverflowAndVanillaLikeGeometryAreKept() {
        // 只多出 0.4 的边缘装饰，不覆盖邻格中心 → 保留原模型
        JsonArray edgeOnly = quad(0, 0, 0, 1.4f, 1, 1.4f);
        JsonArray tiny = states(
                model("demo:tiny[half=lower]", edgeOnly),
                model("demo:tiny[half=upper]", edgeOnly));
        StructureData data = data(1, 2, 1);
        put(data, 0, 0, 0, 0);
        put(data, 0, 1, 0, 1);
        assertEquals(set(), hide(tiny, data));

        // 原版床式：两半各自只有 0..1 几何，没有可隐藏的副本
        JsonArray half = quad(0, 0, 0, 1, 1, 1);
        JsonArray vanillaBed = states(
                model("minecraft:bed[facing=north,half=head]", half),
                model("minecraft:bed[facing=north,half=foot]", half));
        StructureData bedData = data(1, 1, 2);
        put(bedData, 0, 0, 0, 0);
        put(bedData, 0, 0, 1, 1);
        assertEquals(set(), hide(vanillaBed, bedData));
    }

    @Test
    void lateralTableKeepsBothCellsButDrawsOneCompleteModel() {
        for (String facing : new String[]{"east", "north"}) {
            for (int span = 1; span <= 2; span++) {
                JsonArray states = states(
                        lateralModel("Block{demo:desk}[facing=" + facing + ",type=right,waterlogged=false]", false, span),
                        lateralModel("Block{demo:desk}[facing=" + facing + ",type=left,waterlogged=false]", false, span));
                StructureData data = data(1, 1, 4);
                put(data, 0, 0, 0, 0);
                put(data, 0, 0, 1, 1);
                put(data, 0, 0, 3, 1);
                Set<Integer> expected = span == 2 && "east".equals(facing) ? set(1) : set();
                assertEquals(expected, hide(states, data));
                // 只隐藏绘制副本，格子、状态和孤立半格都保留
                assertEquals(1, data.cells[data.index(0, 0, 1)]);
                assertEquals(1, data.cells[data.index(0, 0, 3)]);
            }
        }
    }

    @Test
    void lateralTableDoesNotMisMergeAcrossFacingTablesAndTextures() {
        // 正反朝向：模型沿 X 延伸时 north/south 隐藏 +x 副本，east/west 不合并
        for (String facing : new String[]{"north", "south", "east", "west"}) {
            JsonArray states = states(
                    lateralModel("Block{demo:desk}[facing=" + facing + ",type=right,waterlogged=false]", true, 2),
                    lateralModel("Block{demo:desk}[facing=" + facing + ",type=left,waterlogged=false]", true, 2));
            StructureData data = data(4, 1, 1);
            put(data, 0, 0, 0, 0);
            put(data, 1, 0, 0, 1);
            put(data, 3, 0, 0, 1);
            Set<Integer> expected = "north".equals(facing) || "south".equals(facing) ? set(1) : set();
            assertEquals(expected, hide(states, data));
        }

        // 并排的独立桌子（垂直于模型延伸方向相邻）各自只隐藏自己的副本
        JsonArray sideBySide = states(
                lateralModel("Block{demo:desk}[facing=east,type=right,waterlogged=false]", false, 2),
                lateralModel("Block{demo:desk}[facing=east,type=left,waterlogged=false]", false, 2));
        StructureData row = data(2, 1, 2);
        put(row, 0, 0, 0, 0);
        put(row, 1, 0, 0, 0);
        put(row, 0, 0, 1, 1);
        put(row, 1, 0, 1, 1);
        assertEquals(set(2, 3), hide(sideBySide, row));

        // 首尾相接的独立桌子不能被前一桌的副本串联合并
        StructureData chain = data(1, 1, 4);
        put(chain, 0, 0, 0, 0);
        put(chain, 0, 0, 1, 1);
        put(chain, 0, 0, 2, 0);
        put(chain, 0, 0, 3, 1);
        assertEquals(set(1, 3), hide(sideBySide, chain));
        assertEquals(0, chain.cells[chain.index(0, 0, 0)]);
        assertEquals(0, chain.cells[chain.index(0, 0, 2)]);

        // 其余状态（如含水）不同、贴图/颜色不同都不合并
        JsonArray differentState = states(
                lateralModel("Block{demo:desk}[facing=east,type=right,waterlogged=false]", false, 2),
                lateralModel("Block{demo:desk}[facing=east,type=left,waterlogged=true]", false, 2));
        StructureData pair = data(1, 1, 2);
        put(pair, 0, 0, 0, 0);
        put(pair, 0, 0, 1, 1);
        assertEquals(set(), hide(differentState, pair));
        JsonArray differentTexture = states(
                lateralModel("Block{demo:desk}[facing=east,type=right,waterlogged=false]", false, 2),
                model("Block{demo:desk}[facing=east,type=left,waterlogged=false]",
                        replace(lateralFace(false, 2), 3, new JsonPrimitive(0.5f))));
        assertEquals(set(), hide(differentTexture, pair));
    }
}
