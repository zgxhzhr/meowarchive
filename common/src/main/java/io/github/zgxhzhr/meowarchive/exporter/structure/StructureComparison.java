package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;

import java.util.BitSet;

/** 在裁剪前按世界坐标核对同一个起点。只保护现场已经存在的方块，不将两份结果拼在一起。 */
final class StructureComparison {
    static final int MAX_CELLS = 12_000_000;
    private final BitSet matches = new BitSet();
    private final int expected;
    private final int unresolved;
    private final boolean replay;
    private int occupied;
    private int outside;
    private int protectedCells;

    StructureComparison(StructureData actual, StructureData reference) {
        expected = reference.nonAirCount;
        replay = reference.templateSource == null;
        unresolved = replay || !reference.templateSource.has("unresolvedPieces")
                ? 0 : reference.templateSource.get("unresolvedPieces").getAsInt();
        BlockPos offset = reference.tintOrigin.subtract(actual.tintOrigin);
        for (int i = 0; i < reference.cells.length; i++) {
            int state = reference.cells[i];
            if (state < 0) {
                continue;
            }
            int x = offset.getX() + i % reference.sizeX;
            int z = offset.getZ() + i / reference.sizeX % reference.sizeZ;
            int y = offset.getY() + i / (reference.sizeX * reference.sizeZ);
            if (x < 0 || y < 0 || z < 0 || x >= actual.sizeX || y >= actual.sizeY || z >= actual.sizeZ) {
                outside++;
                continue;
            }
            int cell = actual.index(x, y, z);
            int current = actual.cells[cell];
            if (current < 0) {
                continue;
            }
            occupied++;
            // 朝向、含水、连接等以现场为准。处理器换掉的方块不能凭模板恢复。
            if (actual.states.get(current).is(reference.states.get(state).getBlock())) {
                matches.set(cell);
            }
        }
    }

    void protect(BitSet keep) {
        if (replay) return;
        // 高度投影和二次定位可能让两份布局错位。少量偶然重合不能证明那里有地基。
        int count = matches.cardinality();
        if (outside != 0 || occupied * 2 < expected || count * 4 < expected) {
            return;
        }
        int before = keep.cardinality();
        keep.or(matches);
        protectedCells = keep.cardinality() - before;
    }

    boolean preferReplay(StructureData actual) {
        // 仅用于大包围盒中几乎为空的结果。纯模板没有运行处理器，不能替换成功的放置。
        if (!replay || outside != 0 || expected < 64 || actual.nonAirCount > 8
                || !actual.blockEntities.isEmpty() || !actual.entities.isEmpty()) {
            return false;
        }
        for (int i = 0; i < actual.cells.length; i++) {
            if (actual.cells[i] >= 0 && !matches.get(i)) {
                return false;
            }
        }
        return true;
    }

    JsonObject report() {
        JsonObject result = new JsonObject();
        result.addProperty("source", replay ? "postProcess" : "pieces");
        result.addProperty("blocks", expected);
        result.addProperty("occupied", occupied);
        result.addProperty("matched", matches.cardinality());
        result.addProperty("outside", outside);
        result.addProperty("protected", protectedCells);
        if (unresolved > 0) {
            result.addProperty("unresolvedPieces", unresolved);
        }
        return result;
    }
}
