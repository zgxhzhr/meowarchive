package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** 方块流沿用两种已有编码。位置与状态打包到 long，排序时无需装箱或复制下标表。 */
final class StructureBlocks {
    final int count;
    final boolean hasFifth;
    final byte encoding;
    final byte[] bytes;

    StructureBlocks(int count, boolean hasFifth, byte encoding, byte[] bytes) {
        this.count = count;
        this.hasFifth = hasFifth;
        this.encoding = encoding;
        this.bytes = bytes;
    }
    int count() { return count; }
    boolean hasFifth() { return hasFifth; }
    byte encoding() { return encoding; }
    byte[] bytes() { return bytes; }
    static final byte LAYERS = 0;
    static final byte COLUMNS = 12; // 26.1.2 的稀疏 x/z/y 编码

    static StructureBlocks encode(JsonArray blocks, JsonArray size, int stateCount) {
        int count = blocks == null ? 0 : blocks.size();
        int w = size == null ? 1 : size.get(0).getAsInt();
        int h = size == null ? 1 : size.get(1).getAsInt();
        int d = size == null ? 1 : size.get(2).getAsInt();
        // 按列编码的解码器要遍历体素表。只在大结构且平均每 16 格至少 1 个方块时使用。
        // 15 位状态值须容纳隐藏标志及保留的 0。
        boolean columns = count >= 131072 && (long) w * h * d <= 16L * count && stateCount <= 16383;
        boolean hasFifth = false, sorted = true;
        long[] entries = new long[count];
        for (int i = 0; i < count; i++) {
            JsonArray block = blocks.get(i).getAsJsonArray();
            int x = block.get(0).getAsInt();
            int y = block.get(1).getAsInt();
            int z = block.get(2).getAsInt();
            int state = block.size() > 3 ? block.get(3).getAsInt() : 0;
            if (block.size() > 4) {
                hasFifth = true;
                if (block.get(4).getAsInt() != 0) state += stateCount;
            }
            int index = columns ? (x * d + z) * h + y : (y * d + z) * w + x;
            entries[i] = ((long) index << 32) | state;
            if (i > 0 && entries[i] < entries[i - 1]) sorted = false;
        }

        if (!sorted) Arrays.sort(entries);
        if (columns) {
            return new StructureBlocks(count, hasFifth, COLUMNS, columns(entries));
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int previous = -1;
        for (long entry : entries) {
            int index = (int) (entry >>> 32);
            StructureHtmlPacker.writeVar(bytes, index - previous - 1);
            previous = index;
        }
        for (long entry : entries) StructureHtmlPacker.writeVar(bytes, (int) entry);
        return new StructureBlocks(count, hasFifth, LAYERS, bytes.toByteArray());
    }

    /** 0 表示连续空气，其长度写入独立的小端表。其余值为状态编号加一。 */
    static byte[] columns(long[] entries) {
        int gaps = 0, previous = -1, length = entries.length;
        for (long entry : entries) {
            int index = (int) (entry >>> 32);
            if (index != previous + 1) gaps++;
            if ((int) entry + 1 >= 128) length++;
            previous = index;
        }
        ByteBuffer bytes = ByteBuffer.allocate(4 + gaps * 5 + length).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(gaps);
        int gapOffset = 4;
        bytes.position(4 + gaps * 4);
        previous = -1;
        for (long entry : entries) {
            int index = (int) (entry >>> 32);
            if (index != previous + 1) {
                bytes.putInt(gapOffset, index - previous - 1);
                gapOffset += 4;
                bytes.put((byte) 0);
            }
            int value = (int) entry + 1;
            if (value >= 128) bytes.put((byte) (128 | (value >>> 8)));
            bytes.put((byte) value);
            previous = index;
        }
        return bytes.array();
    }
}
