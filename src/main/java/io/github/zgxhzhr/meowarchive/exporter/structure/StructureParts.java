package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 多格方块可能在每格返回同一份完整模型。仅合并几何、UV、着色及其余状态完全一致的部件。
 *
 * <p>旧版预览只有一份 {@code q} 几何（没有 qAlpha），因此只比较 q；朝向用属性名和步进表判断，
 * 不依赖各版本可能不同的 Minecraft Direction 枚举。部件属性来自状态 id：
 * 1.8.9/1.12.2 为 {@code mod:block[part=...]}，1.13.2 为 {@code Block{mod:block}[part=...]}。
 * 1.7.10 的 id 是 {@code mod:block@meta}，不含部件属性，因此不会识别出任何部件，保留原模型。
 * 左右双格只识别命名属性 {@code type=left/right}；依赖数值 metadata、没有对应状态属性或缺少几何的
 * 方块保留原模型，不做猜测。
 */
final class StructureParts {
    private static final Pattern PART = Pattern.compile("(?<=[\\[,])"
            + "(part|half|segment|piece|section|position|side|master|controller|dummy|slave|proxy|type(?==(?:left|right)[,\\]])"
            + ")=([a-z0-9_]+)(?=[,\\]])");
    /** 水平朝向名与对应步进，顺序与 Direction.Plane.HORIZONTAL 一致。 */
    private static final String[] HORIZONTAL = {"north", "south", "west", "east"};
    private static final int[][] STEPS = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};

    private static final class Model {
        final String key;
        final String family;
        final JsonArray opaque;

        Model(String key, String family, JsonArray opaque) {
            this.key = key;
            this.family = family;
            this.opaque = opaque;
        }
    }

    private static final class Part {
        final Model model;
        final String role;
        final Bounds bounds;

        Part(Model model, String role, Bounds bounds) {
            this.model = model;
            this.role = role;
            this.bounds = bounds;
        }
    }

    /** 邻格中心必须落在模型覆盖范围内，排除只有边缘装饰略微越界的情况。 */
    private static final class Bounds {
        final int x0;
        final int y0;
        final int z0;
        final int x1;
        final int y1;
        final int z1;

        Bounds(int x0, int y0, int z0, int x1, int y1, int z1) {
            this.x0 = x0;
            this.y0 = y0;
            this.z0 = z0;
            this.x1 = x1;
            this.y1 = y1;
            this.z1 = z1;
        }

        static Bounds of(JsonArray faces) {
            double[] min = {0, 0, 0}, max = {1, 1, 1};
            if (faces != null) {
                for (int i = 0; i + 22 < faces.size(); i += 23) {
                    for (int j = i; j < i + 20; j += 5) {
                        for (int k = 0; k < 3; k++) {
                            double v = faces.get(j + k).getAsDouble();
                            min[k] = Math.min(min[k], v);
                            max[k] = Math.max(max[k], v);
                        }
                    }
                }
            }
            int x0 = (int) Math.ceil(min[0] - .5), y0 = (int) Math.ceil(min[1] - .5), z0 = (int) Math.ceil(min[2] - .5);
            int x1 = (int) Math.floor(max[0] - .5), y1 = (int) Math.floor(max[1] - .5), z1 = (int) Math.floor(max[2] - .5);
            if (x0 == x1 && y0 == y1 && z0 == z1) return null;
            return new Bounds(x0, y0, z0, x1, y1, z1);
        }
    }

    private final Part[] parts;
    private boolean hasParts;

    StructureParts(JsonArray states) {
        parts = new Part[states.size()];
        Map<String, Model> shared = new HashMap<>();
        for (int i = 0; i < states.size(); i++) {
            JsonObject state = states.get(i).getAsJsonObject();
            if (state == null || !state.has("id") || !state.has("q")) continue;
            Matcher part = PART.matcher(state.get("id").getAsString());
            if (!part.find()) continue;
            String property = part.group(1);
            String value = part.group(2);
            String role;
            if ("master".equals(property) || "controller".equals(property)) {
                role = "true".equals(value) ? "main" : "secondary";
            } else if ("dummy".equals(property) || "slave".equals(property) || "proxy".equals(property)) {
                role = "false".equals(value) ? "main" : "secondary";
            } else {
                role = value;
            }
            String family = part.replaceFirst("$1=*");
            JsonArray opaque = state.getAsJsonArray("q");
            String translucent = state.has("translucent") ? state.get("translucent").toString() : "";
            // 共享模型按完整面片内容归并：不依赖 Gson 是否实现 JsonArray 的内容判等。
            Model model = new Model(family + '\u0001' + translucent + '\u0001' + opaque, family, opaque);
            Bounds bounds = Bounds.of(opaque);
            if (bounds == null) continue;
            Model first = shared.get(model.key);
            if (first == null) {
                shared.put(model.key, model);
                first = model;
            } else {
                hasParts = true;
            }
            parts[i] = new Part(first, role, bounds);
        }
    }

    void hideCopies(StructureData data, Set<Integer> hidden) {
        if (!hasParts) return;
        hideLateralCopies(data, hidden);
        for (int cell = 0; cell < data.cells.length; cell++) {
            int index = data.cells[cell];
            if (index < 0 || index >= parts.length || parts[index] == null) continue;
            Part owner = parts[index];
            // 左右双格需要沿模型延伸方向整排配对，已在上面的步骤单独处理。
            if ("left".equals(owner.role) || "right".equals(owner.role)) continue;
            boolean hasEntity = data.blockEntities.containsKey(cell);
            if (!hasEntity && !isOwner(owner)) continue;
            int x = cell % data.sizeX, z = cell / data.sizeX % data.sizeZ, y = cell / (data.sizeX * data.sizeZ);
            Bounds b = owner.bounds;
            for (int dy = Math.max(b.y0, -y); dy <= Math.min(b.y1, data.sizeY - y - 1); dy++) {
                for (int dz = Math.max(b.z0, -z); dz <= Math.min(b.z1, data.sizeZ - z - 1); dz++) {
                    for (int dx = Math.max(b.x0, -x); dx <= Math.min(b.x1, data.sizeX - x - 1); dx++) {
                        int other = data.index(x + dx, y + dy, z + dz);
                        int state = data.cells[other];
                        if (state < 0 || state >= parts.length || state == index || parts[state] == null) continue;
                        Part child = parts[state];
                        // 共享模型已按完整面片内容归并，这里只比较引用。
                        if (child.model != owner.model || owner.role.equals(child.role)) continue;
                        if (belongs(owner, child, dx, dy, dz, hasEntity && !data.blockEntities.containsKey(other))) {
                            hidden.add(other);
                        }
                    }
                }
            }
        }
    }

    /**
     * 左右两格共用同一份完整模型时，沿模型延伸方向把互补的两格两两配对：
     * 每对中模型覆盖邻格中心的一格是主格，另一格只隐藏重复模型。
     * 相邻的独立双格方块会重新配对，不会把下一张桌子的主格当成副本。
     */
    private void hideLateralCopies(StructureData data, Set<Integer> hidden) {
        byte[] paired = new byte[data.cells.length]; // 0 未判定，1 主格，2 副本
        for (int cell = 0; cell < data.cells.length; cell++) {
            if (paired[cell] != 0) continue;
            Part part = lateralPart(data, cell);
            if (part == null) continue;
            int[] step = lateralStep(part);
            if (step == null) continue;
            // 沿延伸方向的反方向走到这一排的起点，再按主格、副本交替标记。
            int first = cell;
            while (true) {
                int previous = lateralNeighbor(data, first, step, -1);
                if (previous < 0) break;
                first = previous;
            }
            byte state = 1;
            for (int current = first; current >= 0; ) {
                paired[current] = state;
                if (state == 2) hidden.add(current);
                current = lateralNeighbor(data, current, step, 1);
                state = (byte) (3 - state);
            }
        }
    }

    private Part lateralPart(StructureData data, int cell) {
        int index = data.cells[cell];
        if (index < 0 || index >= parts.length || parts[index] == null) return null;
        Part part = parts[index];
        if (!"left".equals(part.role) && !"right".equals(part.role)) return null;
        return lateralPair(part) ? part : null;
    }

    /** 返回沿模型延伸方向相邻的互补格；模型不一致、角色不互补或越界时返回 -1。 */
    private int lateralNeighbor(StructureData data, int cell, int[] step, int sign) {
        Part part = lateralPart(data, cell);
        if (part == null) return -1;
        int x = cell % data.sizeX, z = cell / data.sizeX % data.sizeZ, y = cell / (data.sizeX * data.sizeZ);
        int nx = x + step[0] * sign, nz = z + step[1] * sign;
        if (nx < 0 || nx >= data.sizeX || nz < 0 || nz >= data.sizeZ) return -1;
        int neighbor = data.index(nx, y, nz);
        Part other = lateralPart(data, neighbor);
        if (other == null || other.model != part.model) return -1;
        String expected = "left".equals(part.role) ? "right" : "left";
        return expected.equals(other.role) ? neighbor : -1;
    }

    /** 模型相对本格只沿横轴单侧延伸一格时返回延伸方向；否则返回 null。 */
    private static int[] lateralStep(Part part) {
        Bounds b = part.bounds;
        if (b.x1 != b.x0) return new int[]{b.x1 != 0 ? 1 : -1, 0};
        if (b.z1 != b.z0) return new int[]{0, b.z1 != 0 ? 1 : -1};
        return null;
    }

    /** 模型必须沿 facing 的横轴单侧覆盖恰好一个相邻格中心，沿朝向轴延伸的不算。 */
    private static boolean lateralPair(Part part) {
        Bounds b = part.bounds;
        if (b.y0 != 0 || b.y1 != 0 || b.x1 - b.x0 + b.z1 - b.z0 != 1) return false;
        for (int i = 0; i < HORIZONTAL.length; i++) {
            if (part.model.family.contains("facing=" + HORIZONTAL[i])) {
                return STEPS[i][0] != 0 ? b.z1 != b.z0 : b.x1 != b.x0;
            }
        }
        return false;
    }

    private static boolean isOwner(Part part) {
        String role = part.role;
        if ("center".equals(role) || "main".equals(role) || "master".equals(role) || "origin".equals(role)
                || "controller".equals(role) || "core".equals(role) || "base".equals(role)
                || "head".equals(role) || "lower".equals(role) || "bottom".equals(role)) {
            return true;
        }
        if ("upper".equals(role) || "top".equals(role)) {
            return part.bounds.y0 < 0 && part.bounds.y1 == 0;
        }
        if ("foot".equals(role)) {
            return towardOtherEnd(part, 1);
        }
        if ("left".equals(role) || "right".equals(role)) {
            return lateralPair(part);
        }
        return false;
    }

    private static boolean towardOtherEnd(Part part, int sign) {
        Bounds b = part.bounds;
        for (int i = 0; i < HORIZONTAL.length; i++) {
            if (!part.model.family.contains("facing=" + HORIZONTAL[i])) continue;
            int x = sign * STEPS[i][0], z = sign * STEPS[i][1];
            return b.x0 <= x && x <= b.x1 && b.z0 <= z && z <= b.z1;
        }
        return false;
    }

    private static String directionName(int x, int z) {
        for (int i = 0; i < HORIZONTAL.length; i++) {
            if (STEPS[i][0] == x && STEPS[i][1] == z) return HORIZONTAL[i];
        }
        return null;
    }

    private static boolean belongs(Part owner, Part child, int x, int y, int z, boolean onlyOwnerHasEntity) {
        String role = owner.role;
        if ("head".equals(role) || "foot".equals(role)) {
            int sign = "head".equals(role) ? -1 : 1;
            if (y != 0 || Math.abs(x) + Math.abs(z) != 1 || !child.role.equals(sign == -1 ? "foot" : "head")) {
                return false;
            }
            String face = directionName(x * sign, z * sign);
            return face != null && owner.model.family.contains("facing=" + face)
                    && (sign == -1 || !towardOtherEnd(owner, -1));
        }
        if ("lower".equals(role) || "bottom".equals(role)) {
            return x == 0 && z == 0 && y == 1 && ("upper".equals(child.role) || "top".equals(child.role));
        }
        if ("upper".equals(role) || "top".equals(role)) {
            return owner.bounds.y1 == 0 && x == 0 && z == 0 && y == -1
                    && ("lower".equals(child.role) || "bottom".equals(child.role));
        }
        if ("center".equals(role) || "main".equals(role) || "master".equals(role) || "origin".equals(role)
                || "controller".equals(role) || "core".equals(role) || "base".equals(role)) {
            return !isOwner(child);
        }
        return onlyOwnerHasEntity && !isOwner(child);
    }
}
