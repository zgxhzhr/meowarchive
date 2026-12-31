package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 旧版没有 blockstates 资源解析器，只验证最后一步的缺失粒子保护。 */
public class StructureParticleGuardTest {
    @Test
    public void missingParticleDoesNotBuildCube() {
        assertFalse(StructureModelBuilder.usableParticle(null, null));
        TextureAtlasSprite sprite = new TextureAtlasSprite(new net.minecraft.util.ResourceLocation("demo:block/stone"), 16, 16) {};
        assertTrue(StructureModelBuilder.usableParticle(sprite, null));
        assertFalse(StructureModelBuilder.usableParticle(sprite, sprite));
    }
}
