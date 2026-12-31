package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.nio.ByteBuffer;
import java.util.HashMap;

/** 每个 16×16 区块单独按 y/z/x 游程编码。0 为空气，低位为隐藏标志。 */
final class TerrainTiles {
    private final Run[] tiles;
    private final int columns;
    private final int height;
    private int count;
    private boolean hasHidden;

    TerrainTiles(int width, int height, int depth) {
        if (width < 16 || width > 512 || depth < 16 || depth > 512 || height < 1 || height > 256 || (long)width * height * depth > 33554432L
                || width % 16 != 0 || depth % 16 != 0) throw new IllegalArgumentException("无效地貌尺寸");
        columns = width / 16;
        this.height = height;
        tiles = new Run[columns * (depth / 16)];
        for (int i = 0; i < tiles.length; i++) tiles[i] = new Run();
    }

    void add(int x, int y, int z, int state, boolean hidden) {
        Run tile = tiles[(z >> 4) * columns + (x >> 4)];
        int at = y * 256 + (z & 15) * 16 + (x & 15);
        tile.advance(at, 0);
        tile.advance(at + 1, (state + 1) * 2 + (hidden ? 1 : 0));
        count++;
        hasHidden |= hidden;
    }

    JsonObject finish() {
        JsonObject result = new JsonObject();
        result.addProperty("version", 1);
        result.addProperty("count", count);
        result.addProperty("hidden", hasHidden);
        // 连续实心层合为一段。完全相同的区块只保留首次内容，后续用 0 + 先前区块号引用。
        // 长度与状态分流，避免随机长度打断 LZMA 对重复材质序列的匹配。
        var lengths = new ByteArrayOutputStream();
        var values = new ByteArrayOutputStream();
        var seen = new HashMap<ByteBuffer, Integer>();
        for (int i = 0; i < tiles.length; i++) {
            Run tile = tiles[i];
            tile.advance(height * 256, 0);
            tile.flush();
            byte[] bytes = tile.bytes.toByteArray();
            tiles[i] = null;
            Integer ref = seen.putIfAbsent(ByteBuffer.wrap(bytes), i);
            if (ref != null) {
                lengths.write(0);
                StructureHtmlPacker.writeVar(values, ref);
                continue;
            }
            boolean length = true;
            for (byte b : bytes) {
                (length ? lengths : values).write(b);
                if (b >= 0) length = !length;
            }
        }
        result.addProperty("lengths", Base64.getEncoder().encodeToString(lengths.toByteArray()));
        result.addProperty("values", Base64.getEncoder().encodeToString(values.toByteArray()));
        return result;
    }

    // 独立 JSON 用 Base64，HTML / JSONL 的二进制容器直接写原始字节。
    static StructureBlocks pack(JsonObject tiles) {
        byte[] lengths = Base64.getDecoder().decode(tiles.get("lengths").getAsString());
        byte[] values = Base64.getDecoder().decode(tiles.get("values").getAsString());
        var bytes = new ByteArrayOutputStream(lengths.length + values.length + 8);
        StructureHtmlPacker.writeVar(bytes, lengths.length);
        bytes.writeBytes(lengths);
        bytes.writeBytes(values);
        return new StructureBlocks(tiles.get("count").getAsInt(), tiles.get("hidden").getAsBoolean(),
                StructureBlocks.TERRAIN, bytes.toByteArray());
    }

    private static final class Run {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int end, value, length;

        void advance(int next, int code) {
            if (next == end) return;
            if (next < end) throw new IllegalArgumentException("区块写入顺序异常");
            if (value != code) flush();
            value = code;
            length += next - end;
            end = next;
        }

        void flush() {
            if (length == 0) return;
            StructureHtmlPacker.writeVar(bytes, length);
            StructureHtmlPacker.writeVar(bytes, value);
            length = 0;
        }
    }
}
