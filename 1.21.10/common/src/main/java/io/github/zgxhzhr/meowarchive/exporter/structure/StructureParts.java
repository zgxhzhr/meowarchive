package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.Direction;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** 多格方块可能在每格返回同一份完整模型。仅合并几何、UV、着色及其余状态完全一致的部件。 */
final class StructureParts {
    private static final Pattern PART = Pattern.compile("(?<=[\\[,])"
            + "(part|half|segment|piece|section|position|side|master|controller|dummy|slave|proxy|type(?==(?:left|right)[,\\]]))"
            + "=([a-z0-9_]+)(?=[,\\]])");
    private record Model(String family, JsonArray opaque, JsonArray alpha) {}
    private record Part(Model model, String role, Bounds bounds) {}

    /** 邻格中心必须落在模型覆盖范围内，排除只有边缘装饰略微越界的情况。 */
    private record Bounds(int x0, int y0, int z0, int x1, int y1, int z1) {
        static Bounds of(Model model) {
            double[] min = {0, 0, 0}, max = {1, 1, 1};
            for (JsonArray faces : new JsonArray[]{model.opaque, model.alpha}) {
                if (faces == null) continue;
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
        Map<Model, Model> shared = new HashMap<>();
        for (int i = 0; i < states.size(); i++) {
            JsonObject state = states.get(i).getAsJsonObject();
            var part = PART.matcher(state.get("id").getAsString());
            if (!part.find()) continue;
            String role = switch (part.group(1)) {
                case "master", "controller" -> "true".equals(part.group(2)) ? "main" : "secondary";
                case "dummy", "slave", "proxy" -> "false".equals(part.group(2)) ? "main" : "secondary";
                default -> part.group(2);
            };
            var model = new Model(part.replaceFirst("$1=*"), state.getAsJsonArray("q"), state.getAsJsonArray("qAlpha"));
            var bounds = Bounds.of(model);
            if (bounds == null) continue;
            var first = shared.putIfAbsent(model, model);
            if (first != null) hasParts = true;
            parts[i] = new Part(first == null ? model : first, role, bounds);
        }
    }

    void hideCopies(StructureData data, java.util.Set<Integer> hidden) {
        if (!hasParts) return;
        hideLateralCopies(data, hidden);
        for (int cell : data.nonAirCells()) {
            int index = data.cell(cell);
            if (index < 0 || index >= parts.length || parts[index] == null) continue;
            Part owner = parts[index];
            // 左右双格需要沿模型延伸方向整排配对，已在上面的步骤单独处理。
            if ("left".equals(owner.role) || "right".equals(owner.role)) continue;
            boolean hasEntity = data.blockEntities.containsKey(cell);
            if (!hasEntity && !isOwner(owner)) continue;
            int x = cell % data.sizeX, z = cell / data.sizeX % data.sizeZ, y = cell / (data.sizeX * data.sizeZ);
            var b = owner.bounds;
            for (int dy = Math.max(b.y0, -y); dy <= Math.min(b.y1, data.sizeY - y - 1); dy++) {
                for (int dz = Math.max(b.z0, -z); dz <= Math.min(b.z1, data.sizeZ - z - 1); dz++) {
                    for (int dx = Math.max(b.x0, -x); dx <= Math.min(b.x1, data.sizeX - x - 1); dx++) {
                        int other = data.index(x + dx, y + dy, z + dz);
                        int state = data.cell(other);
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
    private void hideLateralCopies(StructureData data, java.util.Set<Integer> hidden) {
        // 稀疏快照无法按体积分配 byte[]，用两个位图记录已判定与副本格。
        java.util.BitSet decided = new java.util.BitSet(data.cellCount());
        for (int cell : data.nonAirCells()) {
            if (decided.get(cell)) continue;
            var part = lateralPart(data, cell);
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
            boolean copy = false;
            for (int current = first; current >= 0; ) {
                decided.set(current);
                if (copy) {
                    hidden.add(current);
                }
                current = lateralNeighbor(data, current, step, 1);
                copy = !copy;
            }
        }
    }

    private Part lateralPart(StructureData data, int cell) {
        int index = data.cell(cell);
        if (index < 0 || index >= parts.length || parts[index] == null) return null;
        var part = parts[index];
        if (!"left".equals(part.role) && !"right".equals(part.role)) return null;
        return lateralPair(part) ? part : null;
    }

    /** 返回沿模型延伸方向相邻的互补格；模型不一致、角色不互补或越界时返回 -1。 */
    private int lateralNeighbor(StructureData data, int cell, int[] step, int sign) {
        var part = lateralPart(data, cell);
        if (part == null) return -1;
        int x = cell % data.sizeX, z = cell / data.sizeX % data.sizeZ, y = cell / (data.sizeX * data.sizeZ);
        int nx = x + step[0] * sign, nz = z + step[1] * sign;
        if (nx < 0 || nx >= data.sizeX || nz < 0 || nz >= data.sizeZ) return -1;
        int neighbor = data.index(nx, y, nz);
        var other = lateralPart(data, neighbor);
        if (other == null || other.model != part.model) return -1;
        String expected = "left".equals(part.role) ? "right" : "left";
        return expected.equals(other.role) ? neighbor : -1;
    }

    /** 模型相对本格只沿横轴单侧延伸一格时返回延伸方向；否则返回 null。 */
    private static int[] lateralStep(Part part) {
        var b = part.bounds;
        if (b.x1 != b.x0) return new int[]{b.x1 != 0 ? 1 : -1, 0};
        if (b.z1 != b.z0) return new int[]{0, b.z1 != 0 ? 1 : -1};
        return null;
    }

    private static boolean isOwner(Part part) {
        return switch (part.role) {
            case "center", "main", "master", "origin", "controller", "core", "base", "head", "lower", "bottom" -> true;
            case "upper", "top" -> part.bounds.y0 < 0 && part.bounds.y1 == 0;
            case "foot" -> towardOtherEnd(part, 1);
            case "left", "right" -> lateralPair(part);
            default -> false;
        };
    }

    // 左右两格共用同一完整模型时，只有模型横向单侧伸入的那一格是副本。
    private static boolean lateralPair(Part part) {
        var b = part.bounds;
        if (b.y0 != 0 || b.y1 != 0 || b.x1 - b.x0 + b.z1 - b.z0 != 1) return false;
        for (var face : Direction.Plane.HORIZONTAL) {
            if (part.model.family.contains("facing=" + face.getName())) {
                return face.getStepX() != 0 ? b.z1 != b.z0 : b.x1 != b.x0;
            }
        }
        return false;
    }

    private static boolean towardOtherEnd(Part part, int sign) {
        var b = part.bounds;
        for (var face : Direction.Plane.HORIZONTAL) {
            if (!part.model.family.contains("facing=" + face.getName())) continue;
            int x = sign * face.getStepX(), z = sign * face.getStepZ();
            return b.x0 <= x && x <= b.x1 && b.z0 <= z && z <= b.z1;
        }
        return false;
    }

    private static boolean belongs(Part owner, Part child, int x, int y, int z, boolean onlyOwnerHasEntity) {
        return switch (owner.role) {
            case "head", "foot" -> {
                int sign = owner.role.equals("head") ? -1 : 1;
                if (y != 0 || Math.abs(x) + Math.abs(z) != 1 || !child.role.equals(sign == -1 ? "foot" : "head")) yield false;
                var face = horizontal(x * sign, z * sign);
                yield face != null && owner.model.family.contains("facing=" + face.getName())
                        && (sign == -1 || !towardOtherEnd(owner, -1));
            }
            case "lower", "bottom" -> x == 0 && z == 0 && y == 1 && (child.role.equals("upper") || child.role.equals("top"));
            case "upper", "top" -> owner.bounds.y1 == 0 && x == 0 && z == 0 && y == -1 && (child.role.equals("lower") || child.role.equals("bottom"));
            case "center", "main", "master", "origin", "controller", "core", "base" -> !isOwner(child);
            default -> onlyOwnerHasEntity && !isOwner(child);
        };
    }

    /** 1.21.5 起没有 Direction.fromDelta，按水平步进反查方向。 */
    private static Direction horizontal(int x, int z) {
        for (Direction face : Direction.Plane.HORIZONTAL) {
            if (face.getStepX() == x && face.getStepZ() == z) return face;
        }
        return null;
    }
}
