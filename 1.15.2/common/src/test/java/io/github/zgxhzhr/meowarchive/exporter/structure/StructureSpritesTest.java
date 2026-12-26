package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StructureSpritesTest {
    @Test
    void paintingAtlasRestoresDirectoryForFrontAndBack() {
        ResourceLocation atlas = new ResourceLocation("textures/atlas/paintings.png");
        assertEquals("minecraft:textures/painting/burning_skull.png",
                StructureSprites.textureFile(atlas, new ResourceLocation("burning_skull")).toString());
        assertEquals("minecraft:textures/painting/back.png",
                StructureSprites.textureFile(atlas, new ResourceLocation("back")).toString());
        assertEquals("example:textures/painting/gallery/cat.png",
                StructureSprites.textureFile(atlas, new ResourceLocation("example:gallery/cat")).toString());
    }

    @Test
    void otherAtlasesKeepTheirOriginalPrefixes() {
        ResourceLocation atlas = new ResourceLocation("textures/atlas/blocks.png");
        assertEquals("minecraft:textures/block/stone.png",
                StructureSprites.textureFile(atlas, new ResourceLocation("block/stone")).toString());
    }
}
