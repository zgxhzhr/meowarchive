package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StructureSpritesTest {
    @Test
    void paintingAtlasRestoresDirectoryForFrontAndBack() {
        var atlas = Identifier.withDefaultNamespace("textures/atlas/paintings.png");
        assertEquals("minecraft:textures/painting/burning_skull.png",
                StructureSprites.textureFile(atlas, Identifier.withDefaultNamespace("burning_skull")).toString());
        assertEquals("minecraft:textures/painting/back.png",
                StructureSprites.textureFile(atlas, Identifier.withDefaultNamespace("back")).toString());
        assertEquals("example:textures/painting/gallery/cat.png",
                StructureSprites.textureFile(atlas, Identifier.parse("example:gallery/cat")).toString());
    }

    @Test
    void otherAtlasesKeepTheirOriginalPrefixes() {
        var atlas = Identifier.withDefaultNamespace("textures/atlas/blocks.png");
        assertEquals("minecraft:textures/block/stone.png",
                StructureSprites.textureFile(atlas, Identifier.withDefaultNamespace("block/stone")).toString());
    }
}
