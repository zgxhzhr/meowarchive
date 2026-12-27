package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;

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

    /** 模拟 Forge 生产环境：没有 SpriteAccess，只有 SRG 编号的主帧字段。 */
    static final class SrgSprite extends TextureAtlasSprite {
        @SuppressWarnings("unused")
        private NativeImage[] field_195670_c;

        SrgSprite(NativeImage[] images) {
            super(new ResourceLocation("test", "srg_sprite"), 2, 2);
            this.field_195670_c = images;
        }
    }

    /** 模拟 Forge 开发环境：主帧字段仍叫 official 名。 */
    static final class DevSprite extends TextureAtlasSprite {
        private NativeImage[] mainImage;

        DevSprite(NativeImage[] images) {
            super(new ResourceLocation("test", "dev_sprite"), 2, 2);
            this.mainImage = images;
        }
    }

    @Test
    void firstFrameFallsBackToReflectedMainImageWhenSpriteAccessIsUnavailable() {
        // 测试环境没有本地图像库，不分配像素内存；用空数组验证字段确实沿继承链被找到。
        NativeImage[] images = new NativeImage[1];
        assertNotNull(StructureSprites.reflectedImages(new SrgSprite(images)));
        assertEquals(images, StructureSprites.reflectedImages(new SrgSprite(images)));
        assertEquals(images, StructureSprites.reflectedImages(new DevSprite(images)));
        // 没有主帧时仍按约定返回 null，转为资源包贴图回退。
        assertNull(StructureSprites.firstFrame(new SrgSprite(null)));
        assertNull(StructureSprites.firstFrame(null));
    }
}
