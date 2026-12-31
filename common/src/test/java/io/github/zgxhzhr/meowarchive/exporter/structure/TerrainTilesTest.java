package io.github.zgxhzhr.meowarchive.exporter.structure;

import java.util.Base64;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainTilesTest {
    @Test void mergesWholeLayersAndReferencesOnlyExactTiles() {
        TerrainTiles t = new TerrainTiles(64, 2, 16);
        for (int y=0; y<2; y++) for (int z=0; z<16; z++) for (int x=0; x<64; x++) {
            t.add(x, y, z, x >= 48 ? 1 : 0, x >= 32 && x < 48);
        }
        var json = t.finish();
        assertEquals(2048, json.get("count").getAsInt());
        assertArrayEquals(new byte[]{-128,4,0,-128,4,-128,4}, Base64.getDecoder().decode(json.get("lengths").getAsString()));
        assertArrayEquals(new byte[]{2,0,3,4}, Base64.getDecoder().decode(json.get("values").getAsString()));
        var packed = TerrainTiles.pack(json);
        assertTrue(packed.hasFifth());
        assertEquals(13, packed.encoding());
        assertEquals(12, packed.bytes().length);
    }

    @Test void preservesAirAndLargeIndices() {
        TerrainTiles t = new TerrainTiles(16, 1, 16);
        t.add(15, 0, 15, 1023, false);
        assertThrows(IllegalArgumentException.class, () -> t.add(14,0,15,1,false));
        assertArrayEquals(new byte[]{3,-1,1,1,0,-128,16}, TerrainTiles.pack(t.finish()).bytes());
    }
}
