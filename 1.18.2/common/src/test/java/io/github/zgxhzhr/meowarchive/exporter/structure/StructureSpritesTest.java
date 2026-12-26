package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StructureSpritesTest {
    @Test
    void paintingAtlasRestoresDirectoryForFrontAndBack() {
        var atlas = new ResourceLocation("textures/atlas/paintings.png");
        assertEquals("minecraft:textures/painting/burning_skull.png",
                StructureSprites.textureFile(atlas, new ResourceLocation("burning_skull")).toString());
        assertEquals("minecraft:textures/painting/back.png",
                StructureSprites.textureFile(atlas, new ResourceLocation("back")).toString());
        assertEquals("example:textures/painting/gallery/cat.png",
                StructureSprites.textureFile(atlas, new ResourceLocation("example:gallery/cat")).toString());
    }

    @Test
    void atlasFrameIsAnIndependentArgbCopy() {
        try (var pixels = new com.mojang.blaze3d.platform.NativeImage(4, 4, true)) {
            pixels.setPixelRGBA(2, 2, 0x7f123456);
            var copy = StructureSprites.copyFrame(pixels, 2, 2, 3);
            pixels.setPixelRGBA(2, 2, 0);
            assertEquals(0x7f563412, copy.getRGB(0, 0));
            org.junit.jupiter.api.Assertions.assertNull(StructureSprites.copyFrame(pixels, 2, 2, 4));
        }
    }

    @Test
    void otherAtlasesKeepTheirOriginalPrefixes() {
        var atlas = new ResourceLocation("textures/atlas/blocks.png");
        assertEquals("minecraft:textures/block/stone.png",
                StructureSprites.textureFile(atlas, new ResourceLocation("block/stone")).toString());
    }
}
