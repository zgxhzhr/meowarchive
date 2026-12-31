package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 旧版没有 blockstates 资源解析器，只验证最后一步的缺失粒子保护。 */
class StructureParticleGuardTest {
    @Test
    void missingParticleDoesNotBuildCube() {
        assertFalse(StructureModelBuilder.usableParticle(null, null));
        TextureAtlasSprite sprite = new TextureAtlasSprite("demo:block/stone") {};
        assertTrue(StructureModelBuilder.usableParticle(sprite, null));
        assertFalse(StructureModelBuilder.usableParticle(sprite, sprite));
    }
}
