package io.github.zgxhzhr.meowarchive.exporter.structure;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class StructureAtlasTest {
    private final StructureAtlas atlas = new StructureAtlas();

    @Test
    void emptyAtlasIsValid() {
        BufferedImage image = atlas.pack();
        assertEquals(16, image.getWidth());
        assertEquals(16, image.getHeight());
    }

    @Test
    void wideTextureKeepsRightEdgeAndDoesNotOverlapNextShelf() {
        BufferedImage small = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        small.setRGB(0, 0, 0xFF112233);
        int a = atlas.add(small);
        BufferedImage wide = new BufferedImage(2048, 32, BufferedImage.TYPE_INT_ARGB);
        wide.setRGB(2047, 31, 0xFFABCDEF);
        int b = atlas.add(wide);

        BufferedImage image = atlas.pack();
        assertEquals(2048, image.getWidth());
        assertEquals(0, atlas.sprites.get(b).y);
        assertEquals(32, atlas.sprites.get(a).y);
        assertEquals(0xFFABCDEF, image.getRGB(2047, 31));
        assertEquals(0xFF112233, image.getRGB(0, 32));
    }

    @Test
    void onlyTheTranslucentHalfOfTheSpriteNeedsBlending() {
        BufferedImage image = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xFFFFFFFF);
        image.setRGB(1, 0, 0x80FF00FF);
        StructureAtlas.Sprite sprite = new StructureAtlas.Sprite(image);
        assertTrue(sprite.blended);
        assertFalse(StructureAtlas.quadBlended(sprite, new float[]{0, 0, .5f, 0, .5f, 1, 0, 1}));
        assertTrue(StructureAtlas.quadBlended(sprite, new float[]{.5f, 0, 1, 0, 1, 1, .5f, 1}));
    }

    @Test
    void repeatedSkinsAndFailuresAreCachedWithinOneExport() {
        StructureHeads heads = new StructureHeads(atlas);
        String hash = String.join("", java.util.Collections.nCopies(32, "ab"));
        assertEquals(0, heads.skinIndex(hash, key -> new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)));
        assertEquals(0, heads.skinIndex(hash, key -> fail("duplicate download")));
        assertEquals(-1, heads.skinIndex("missing", key -> null));
        assertEquals(-1, heads.skinIndex("missing", key -> fail("duplicate retry")));
        assertEquals(1, atlas.sprites.size());
        assertEquals(0, new StructureHeads(new StructureAtlas()).skinIndex("missing",
                key -> new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)));
    }

    @Test
    void acceptsTextureIdsOnly() {
        String hash = String.join("", java.util.Collections.nCopies(32, "ab"));
        assertEquals(hash, StructureHeads.skinHashFromValue(encodedSkin(hash)));
        assertNull(StructureHeads.skinHashFromValue(encodedSkin("..%5Cother")));
        assertNull(StructureHeads.skinHashFromValue("invalid base64"));
    }

    private static String encodedSkin(String id) {
        String json = String.format("{\"textures\":{\"SKIN\":{\"url\":\"https://textures.minecraft.net/texture/%s\"}}}", id);
        return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
