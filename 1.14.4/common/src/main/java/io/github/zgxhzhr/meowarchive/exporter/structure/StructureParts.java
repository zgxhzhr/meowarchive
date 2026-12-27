package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 多格方块可能在每格返回同一份完整模型。仅合并几何、UV、着色及其余状态完全一致的部件。
 *
 * <p>1.14.4～1.16.5 的 Java 8 兼容实现：不依赖 {@code Direction}，朝向直接按
 * {@code north/south/west/east} 字符串与水平步长判断，避免各版本映射差异。
 */
final class StructureParts {
    private static final Pattern PART = Pattern.compile("(?<=[\\[,])"
            + "(part|half|segment|piece|section|position|side|master|controller|dummy|slave|proxy)=([a-z0-9_]+)(?=[,\\]])");
    /** 水平朝向名与对应步长，顺序与 1.20.1 的 {@code Direction.Plane.HORIZONTAL} 一致。 */
    private static final String[] HORIZONTAL_NAMES = {"north", "east", "south", "west"};
    private static final int[][] HORIZONTAL_STEPS = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};

    /** 与 1.20.1 的 record 等价：按完整面片内容归并同一模型。 */
    private static final class Model {
        final String family;
        final JsonArray opaque;
        final JsonArray alpha;

        Model(String family, JsonArray opaque, JsonArray alpha) {
            this.family = family;
            this.opaque = opaque;
            this.alpha = alpha;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Model)) return false;
            Model model = (Model) other;
            return family.equals(model.family)
                    && Objects.equals(opaque, model.opaque)
                    && Objects.equals(alpha, model.alpha);
        }

        @Override
        public int hashCode() {
            return Objects.hash(family, opaque, alpha);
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

        static Bounds of(Model model) {
            double[] min = {0, 0, 0};
            double[] max = {1, 1, 1};
            JsonArray[] groups = {model.opaque, model.alpha};
            for (JsonArray faces : groups) {
                if (faces == null) continue;
                for (int i = 0; i + 22 < faces.size(); i += 23) {
                    for (int j = i; j < i + 20; j += 5) {
                        for (int k = 0; k < 3; k++) {
                            double v = faces.get(j + k).getAsDouble();
                            if (v < min[k]) min[k] = v;
                            if (v > max[k]) max[k] = v;
                        }
                    }
                }
            }
            int x0 = (int) Math.ceil(min[0] - .5);
            int y0 = (int) Math.ceil(min[1] - .5);
            int z0 = (int) Math.ceil(min[2] - .5);
            int x1 = (int) Math.floor(max[0] - .5);
            int y1 = (int) Math.floor(max[1] - .5);
            int z1 = (int) Math.floor(max[2] - .5);
            if (x0 == x1 && y0 == y1 && z0 == z1) return null;
            return new Bounds(x0, y0, z0, x1, y1, z1);
        }
    }

    private final Part[] parts;
    private boolean hasParts;

    StructureParts(JsonArray states) {
        parts = new Part[states.size()];
        Map<Model, Model> shared = new HashMap<>();
        for (int i = 0; i < states.size(); i++) {
            JsonObject state = states.get(i).getAsJsonObject();
            Matcher matcher = PART.matcher(state.get("id").getAsString());
            if (!matcher.find()) continue;
            String key = matcher.group(1);
            String value = matcher.group(2);
            String role;
            if ("master".equals(key) || "controller".equals(key)) {
                role = "true".equals(value) ? "main" : "secondary";
            } else if ("dummy".equals(key) || "slave".equals(key) || "proxy".equals(key)) {
                role = "false".equals(value) ? "main" : "secondary";
            } else {
                role = value;
            }
            matcher.reset();
            String family = matcher.replaceFirst("$1=*");
            Model model = new Model(family, state.getAsJsonArray("q"), state.getAsJsonArray("qAlpha"));
            Bounds bounds = Bounds.of(model);
            if (bounds == null) continue;
            Model first = shared.get(model);
            if (first == null) {
                shared.put(model, model);
                first = model;
            } else {
                hasParts = true;
            }
            parts[i] = new Part(first, role, bounds);
        }
    }

    void hideCopies(StructureData data, Set<Integer> hidden) {
        if (!hasParts) return;
        for (int cell = 0; cell < data.cells.length; cell++) {
            int index = data.cells[cell];
            if (index < 0 || parts[index] == null) continue;
            Part owner = parts[index];
            boolean hasEntity = data.blockEntities.containsKey(cell);
            if (!hasEntity && !isOwner(owner)) continue;
            int x = cell % data.sizeX;
            int z = cell / data.sizeX % data.sizeZ;
            int y = cell / (data.sizeX * data.sizeZ);
            Bounds b = owner.bounds;
            for (int dy = Math.max(b.y0, -y); dy <= Math.min(b.y1, data.sizeY - y - 1); dy++) {
                for (int dz = Math.max(b.z0, -z); dz <= Math.min(b.z1, data.sizeZ - z - 1); dz++) {
                    for (int dx = Math.max(b.x0, -x); dx <= Math.min(b.x1, data.sizeX - x - 1); dx++) {
                        int other = data.index(x + dx, y + dy, z + dz);
                        int state = data.cells[other];
                        if (state < 0 || state == index || parts[state] == null) continue;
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

    private static boolean isOwner(Part part) {
        String role = part.role;
        if ("center".equals(role) || "main".equals(role) || "master".equals(role)
                || "origin".equals(role) || "controller".equals(role) || "core".equals(role)
                || "base".equals(role) || "head".equals(role) || "lower".equals(role)
                || "bottom".equals(role)) {
            return true;
        }
        if ("upper".equals(role) || "top".equals(role)) {
            return part.bounds.y0 < 0 && part.bounds.y1 == 0;
        }
        if ("foot".equals(role)) {
            return towardOtherEnd(part, 1);
        }
        return false;
    }

    private static boolean towardOtherEnd(Part part, int sign) {
        Bounds b = part.bounds;
        for (int i = 0; i < HORIZONTAL_NAMES.length; i++) {
            if (!part.model.family.contains("facing=" + HORIZONTAL_NAMES[i])) continue;
            int x = sign * HORIZONTAL_STEPS[i][0];
            int z = sign * HORIZONTAL_STEPS[i][1];
            return b.x0 <= x && x <= b.x1 && b.z0 <= z && z <= b.z1;
        }
        return false;
    }

    /** 由水平位移得到朝向名；非法位移返回 null。 */
    private static String directionName(int dx, int dz) {
        if (dx == 0) {
            if (dz == 0) return null;
            return dz > 0 ? "south" : "north";
        }
        if (dz != 0) return null;
        return dx > 0 ? "east" : "west";
    }

    private static boolean belongs(Part owner, Part child, int x, int y, int z, boolean onlyOwnerHasEntity) {
        String role = owner.role;
        if ("head".equals(role) || "foot".equals(role)) {
            int sign = "head".equals(role) ? -1 : 1;
            if (y != 0 || Math.abs(x) + Math.abs(z) != 1
                    || !child.role.equals(sign == -1 ? "foot" : "head")) {
                return false;
            }
            String face = directionName(x * sign, z * sign);
            return face != null
                    && owner.model.family.contains("facing=" + face)
                    && (sign == -1 || !towardOtherEnd(owner, -1));
        }
        if ("lower".equals(role) || "bottom".equals(role)) {
            return x == 0 && z == 0 && y == 1
                    && ("upper".equals(child.role) || "top".equals(child.role));
        }
        if ("upper".equals(role) || "top".equals(role)) {
            return owner.bounds.y1 == 0 && x == 0 && z == 0 && y == -1
                    && ("lower".equals(child.role) || "bottom".equals(child.role));
        }
        if ("center".equals(role) || "main".equals(role) || "master".equals(role)
                || "origin".equals(role) || "controller".equals(role) || "core".equals(role)
                || "base".equals(role)) {
            return !isOwner(child);
        }
        return onlyOwnerHasEntity && !isOwner(child);
    }
}
