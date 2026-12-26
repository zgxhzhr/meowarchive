package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class StructureBlocksTest {
    @Test
    void columnGapsAndTwoByteStatesFollowExistingFormat() {
        long[] entries = {(2L << 32) | 126, (3L << 32) | 127, (264L << 32) | 32765};
        assertArrayEquals(new byte[]{
                2, 0, 0, 0,  2, 0, 0, 0,  4, 1, 0, 0,
                0, 127, (byte) 128, (byte) 128, 0, (byte) 255, (byte) 254
        }, StructureBlocks.columns(entries));
    }

    @Test
    void denseModelRoundTripsWithLayerOrderAndHiddenFlags() {
        int w = 64, h = 96, d = 32;
        JsonArray size = new JsonParser().parse("[64,96,32]").getAsJsonArray();
        JsonArray blocks = new JsonArray();
        for (int i = 0; i < w * h * d; i++) {
            if (i % 9 == 0) continue;
            JsonArray block = new JsonArray();
            block.add(i % w);
            block.add(i / (w * d));
            block.add(i / w % d);
            block.add(i % 200);
            if (i % 7 == 0) block.add(1);
            blocks.add(block);
        }
        StructureBlocks packed = StructureBlocks.encode(blocks, size, 200);
        assertEquals(StructureBlocks.COLUMNS, packed.encoding());
        assertTrue(packed.hasFifth());
        ByteBuffer data = ByteBuffer.wrap(packed.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        int gapCount = data.getInt();
        data.position(4 + gapCount * 4);
        int gaps = 0, position = -1;
        for (int i = 0; i < blocks.size(); i++) {
            int value = data.get() & 255;
            if (value == 0) {
                position += data.getInt(4 + 4 * gaps++);
                value = data.get() & 255;
            }
            if (value >= 128) value = (value - 128) * 256 + (data.get() & 255);
            position++;
            int index = (position % h * d + position / h % d) * w + position / h / d;
            assertNotEquals(0, index % 9);
            assertEquals(index % 200 + (index % 7 == 0 ? 200 : 0), value - 1);
        }
        assertEquals(gapCount, gaps);
        assertFalse(data.hasRemaining());
        assertEquals(StructureBlocks.LAYERS, StructureBlocks.encode(blocks, size, 16384).encoding());
    }
}
