package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class StructureEntitiesTest {
    @Test
    void hiddenBonesCannotStretchSelectionAcrossThousandsOfBlocks() {
        assertTrue(StructureEntities.withinRenderRange(new float[]{-1, 2, 0.5f}, 64));
        assertFalse(StructureEntities.withinRenderRange(new float[]{0, 1, -7187}, 64));
        assertFalse(StructureEntities.withinRenderRange(new float[]{Float.NaN, 0, 0}, 64));
        assertFalse(StructureEntities.withinRenderRange(new float[]{Float.POSITIVE_INFINITY, 0, 0}, 64));
        assertFalse(StructureEntities.withinRenderRange(new float[]{0, 65, 0}, 64));
    }

    private final StructureAtlas atlas = new StructureAtlas();
    private final StructureEntities capture = new StructureEntities(atlas);
    private final StructureData.EntitySnap entity = new StructureData.EntitySnap(
            new ResourceLocation("example", "beast"), 1, 0, 1, "{}");
    private final BufferedImage icon = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);

    @Test
    void emptyImageProducesNeitherTileNorMetadata() {
        assertFalse(capture.addSprite(entity, icon, 1, 2));
        JsonObject root = new JsonObject();
        capture.writeSprites(root, atlas.pack());
        assertFalse(root.has("entitySprites"));
        assertTrue(atlas.sprites.isEmpty());
        assertEquals(0, capture.bounds(entity).size());
    }

    @Test
    void cropsPaddingAnchorsFeetAndKeepsSpriteInPackedHtml() {
        for (int y = 2; y < 14; y++) {
            for (int x = 5; x < 11; x++) icon.setRGB(x, y, 0xff00ccff);
        }
        assertTrue(capture.addSprite(entity, icon, 1, 2));
        assertEquals(new JsonParser().parse("[0.5,0,0.5,1.5,2,1.5]"), capture.bounds(entity));
        BufferedImage image = atlas.pack();
        JsonObject root = new JsonParser().parse(
                "{\"id\":\"test:scene\",\"size\":[2,2,2],\"states\":[],\"blocks\":[],\"entities\":[],\"blockEntities\":{}}")
                .getAsJsonObject();
        capture.writeSprites(root, image);
        JsonArray sprite = root.getAsJsonArray("entitySprites").get(0).getAsJsonArray();
        assertEquals(1, sprite.get(3).getAsFloat());
        assertEquals(2, sprite.get(4).getAsFloat());
        assertEquals(0.5F / image.getWidth(), sprite.get(5).getAsFloat());
        assertEquals(11.5F / image.getHeight(), sprite.get(8).getAsFloat());

        byte[] payload = StructureHtmlPacker.packContainer(root, image);
        int length = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt(3);
        JsonObject meta = new JsonParser().parse(new String(payload, 7, length, StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonArray packed = meta.getAsJsonArray("entitySprites").get(0).getAsJsonArray();
        assertEquals(sprite.size(), packed.size());
        for (int i = 0; i < sprite.size(); i++) {
            assertEquals(sprite.get(i).getAsFloat(), packed.get(i).getAsFloat());
        }
    }
}
