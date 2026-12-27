package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructureEntityPreviewTest {
    private static BufferedImage transparent(int w, int h) {
        return new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
    }

    @Test
    void alphaBoundsCropUsesThresholdAndIgnoresFaintPixels() {
        BufferedImage image = transparent(8, 8);
        // alpha 12 低于阈值，不应计入边界
        image.setRGB(0, 0, 0x0CFFFFFF);
        // alpha 13 恰好达到阈值
        image.setRGB(1, 2, 0x0DFFFFFF);
        image.setRGB(5, 6, 0xFFFF0000);
        int[] bounds = StructureEntityPreview.alphaBounds(image);
        assertNotNull(bounds);
        assertArrayEqualsInts(new int[]{1, 2, 5, 6}, bounds);
        BufferedImage cropped = StructureEntityPreview.cropAlpha(image);
        assertNotNull(cropped);
        assertEquals(5, cropped.getWidth());
        assertEquals(5, cropped.getHeight());
        assertEquals(0x0DFFFFFF, cropped.getRGB(0, 0));
        assertEquals(0xFFFF0000, cropped.getRGB(4, 4));
        // 裁剪后不应残留原图边缘的微弱像素
        assertEquals(0, cropped.getRGB(0, 1) >>> 24);
    }

    @Test
    void fullyTransparentImageHasNoSprite() {
        BufferedImage image = transparent(16, 16);
        image.setRGB(3, 3, 0x0B123456);
        assertNull(StructureEntityPreview.alphaBounds(image));
        assertNull(StructureEntityPreview.cropAlpha(image));
    }

    @Test
    void displaySizeScalesLongestSideToMobAndKeepsAspect() {
        float[] tall = StructureEntityPreview.displaySize(40, 50, 0.9F, 1.3F);
        assertEquals(1.3F, tall[1], 0.0001F);
        assertEquals(1.04F, tall[0], 0.0001F);
        // 碰撞箱两边都很小时至少按 0.2 格显示
        float[] tiny = StructureEntityPreview.displaySize(64, 32, 0.05F, 0.04F);
        assertEquals(0.2F, tiny[0], 0.0001F);
        assertEquals(0.1F, tiny[1], 0.0001F);
        // 宽碰撞箱以宽为准
        float[] wide = StructureEntityPreview.displaySize(50, 25, 1.6F, 0.5F);
        assertEquals(1.6F, wide[0], 0.0001F);
        assertEquals(0.8F, wide[1], 0.0001F);
    }

    @Test
    void spriteBoxIsMinThenMaxAndRoundsToThreeDecimals() {
        float[] box = StructureEntityPreview.spriteBox(2.5F, 3.0F, -1.0F, 1.04F, 1.3F);
        assertEquals(6, box.length);
        assertEquals(1.98F, box[0], 0.0001F);
        assertEquals(3.0F, box[1], 0.0001F);
        assertEquals(-1.52F, box[2], 0.0001F);
        assertEquals(3.02F, box[3], 0.0001F);
        assertEquals(4.3F, box[4], 0.0001F);
        assertEquals(-0.48F, box[5], 0.0001F);
        JsonArray json = StructureEntityPreview.boxJson(2.5F, 3.0F, -1.0F, 1.04F, 1.3F);
        assertEquals(6, json.size());
        assertEquals(1.98F, json.get(0).getAsFloat(), 0.0001F);
        assertEquals(3.0F, json.get(1).getAsFloat(), 0.0001F);
        assertEquals(-1.52F, json.get(2).getAsFloat(), 0.0001F);
        assertEquals(3.02F, json.get(3).getAsFloat(), 0.0001F);
        assertEquals(4.3F, json.get(4).getAsFloat(), 0.0001F);
        assertEquals(-0.48F, json.get(5).getAsFloat(), 0.0001F);
    }

    @Test
    void spriteUvInsetsHalfPixelInsideTile() {
        float[] uv = StructureEntityPreview.spriteUv(64, 128, 40, 50, 512, 512);
        assertEquals(64.5F / 512, uv[0], 1.0e-7F);
        assertEquals(128.5F / 512, uv[1], 1.0e-7F);
        assertEquals(103.5F / 512, uv[2], 1.0e-7F);
        assertEquals(177.5F / 512, uv[3], 1.0e-7F);
        // 乘回图集尺寸后仍是半像素边界，不会压到相邻格子
        assertEquals(64.5F, uv[0] * 512, 1.0e-4F);
        assertEquals(177.5F, uv[3] * 512, 1.0e-4F);
        // 单像素贴片 UV 仍向内收半像素，宽度为一个像素
        float[] one = StructureEntityPreview.spriteUv(0, 0, 1, 1, 64, 64);
        assertEquals(0.5F / 64, one[0], 1.0e-7F);
        assertEquals(0.5F / 64, one[2], 1.0e-7F);
    }

    @Test
    void spriteJsonMarksOnlyPaintingsAsDecoration() {
        StructureData.EntitySnap cow = new StructureData.EntitySnap(
                new ResourceLocation("minecraft", "cow"), 2.5, 3.0, -1.0, "{}");
        StructureEntityPreview.Sprite cowSprite = new StructureEntityPreview.Sprite(
                cow, 3, 2.5F, 3.0F, -1.0F, 1.04F, 1.3F, false);
        JsonArray cowJson = StructureEntityPreview.spriteJson(cowSprite, 64, 128, 40, 50, 512, 512);
        assertEquals(9, cowJson.size());
        assertEquals(2.5F, cowJson.get(0).getAsFloat(), 0.0001F);
        assertEquals(3.0F, cowJson.get(1).getAsFloat(), 0.0001F);
        assertEquals(-1.0F, cowJson.get(2).getAsFloat(), 0.0001F);
        assertEquals(1.04F, cowJson.get(3).getAsFloat(), 0.0001F);
        assertEquals(1.3F, cowJson.get(4).getAsFloat(), 0.0001F);
        assertEquals(64.5F / 512, cowJson.get(5).getAsFloat(), 1.0e-6F);
        assertEquals(128.5F / 512, cowJson.get(6).getAsFloat(), 1.0e-6F);
        assertEquals(103.5F / 512, cowJson.get(7).getAsFloat(), 1.0e-6F);
        assertEquals(177.5F / 512, cowJson.get(8).getAsFloat(), 1.0e-6F);

        StructureData.EntitySnap painting = new StructureData.EntitySnap(
                new ResourceLocation("minecraft", "painting"), 1.0, 2.0, 3.0, "{}");
        StructureEntityPreview.Sprite paintingSprite = new StructureEntityPreview.Sprite(
                painting, 4, 1.0F, 2.0F, 3.0F, 1.5F, 1.0F, true);
        JsonArray paintingJson = StructureEntityPreview.spriteJson(paintingSprite, 0, 0, 64, 64, 512, 512);
        assertEquals(10, paintingJson.size());
        assertTrue(paintingJson.get(9).getAsBoolean());
    }

    @Test
    void paintingTypesAreDecorationEvenWithModNamespace() {
        assertTrue(StructureEntityPreview.isDecorationType(new ResourceLocation("minecraft", "painting")));
        assertTrue(StructureEntityPreview.isDecorationType(new ResourceLocation("mymod", "painting")));
        assertFalse(StructureEntityPreview.isDecorationType(new ResourceLocation("minecraft", "cow")));
        assertFalse(StructureEntityPreview.isDecorationType(new ResourceLocation("minecraft", "item_frame")));
        assertFalse(StructureEntityPreview.isDecorationType(null));
    }

    @Test
    void missingBoxIsEmptyAndLimitIsPerEntityCap() {
        StructureData.EntitySnap snap = new StructureData.EntitySnap(
                new ResourceLocation("minecraft", "cow"), 0, 0, 0, "{}");
        StructureEntityPreview.Capture capture = new StructureEntityPreview.Capture();
        JsonArray box = capture.boxOf(snap);
        assertNotNull(box);
        assertEquals(0, box.size());
        // 失败/无实例的实体写入空数组，网页按不可拾取处理
        assertFalse(StructureEntityPreview.reachedLimit(0));
        assertFalse(StructureEntityPreview.reachedLimit(95));
        assertTrue(StructureEntityPreview.reachedLimit(96));
        assertTrue(StructureEntityPreview.reachedLimit(97));
        assertEquals(96, StructureEntityPreview.MAX_SPRITES);
        assertEquals(64, StructureEntityPreview.ICON_SIZE);
    }

    @Test
    void spritesJsonUsesAtlasLayoutAndSkipsMissingTiles() {
        StructureData.EntitySnap first = new StructureData.EntitySnap(
                new ResourceLocation("minecraft", "cow"), 1.5, 2.0, 3.0, "{}");
        StructureData.EntitySnap second = new StructureData.EntitySnap(
                new ResourceLocation("minecraft", "cow"), 2.5, 2.0, 3.0, "{}");
        StructureEntityPreview.Capture capture = new StructureEntityPreview.Capture();
        capture.sprites.add(new StructureEntityPreview.Sprite(
                first, 1, 1.5F, 2.0F, 3.0F, 0.8F, 1.2F, false));
        capture.sprites.add(new StructureEntityPreview.Sprite(
                second, 7, 2.5F, 2.0F, 3.0F, 0.8F, 1.2F, false));
        StructureModelBuilder.Atlas atlas = new StructureModelBuilder.Atlas();
        atlas.sprites.add(new StructureModelBuilder.Sprite(transparent(16, 16)));
        StructureModelBuilder.Sprite tile = new StructureModelBuilder.Sprite(transparent(20, 24));
        tile.x = 64;
        tile.y = 16;
        atlas.sprites.add(tile);
        JsonArray sprites = capture.spritesJson(atlas, 256, 128);
        // tile 7 不存在：跳过该贴片，不写残缺 UV
        assertEquals(1, sprites.size());
        JsonArray item = sprites.get(0).getAsJsonArray();
        assertEquals(9, item.size());
        assertEquals(1.5F, item.get(0).getAsFloat(), 0.0001F);
        assertEquals(2.0F, item.get(1).getAsFloat(), 0.0001F);
        assertEquals(3.0F, item.get(2).getAsFloat(), 0.0001F);
        assertEquals(0.8F, item.get(3).getAsFloat(), 0.0001F);
        assertEquals(1.2F, item.get(4).getAsFloat(), 0.0001F);
        assertEquals(64.5F / 256, item.get(5).getAsFloat(), 1.0e-7F);
        assertEquals(16.5F / 128, item.get(6).getAsFloat(), 1.0e-7F);
        assertEquals(83.5F / 256, item.get(7).getAsFloat(), 1.0e-7F);
        assertEquals(39.5F / 128, item.get(8).getAsFloat(), 1.0e-7F);
    }

    @Test
    void atlasAddKeepsOneTilePerEntityAndRejectsNull() {
        StructureModelBuilder.Atlas atlas = new StructureModelBuilder.Atlas();
        assertEquals(0, atlas.add(transparent(4, 4)));
        // 同尺寸的第二只生物单独占一格，不按内容去重
        assertEquals(1, atlas.add(transparent(4, 4)));
        assertEquals(2, atlas.sprites.size());
        assertEquals(-1, atlas.add(null));
        assertEquals(2, atlas.sprites.size());
    }

    private static void assertArrayEqualsInts(int[] expected, int[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], actual[i], "index " + i);
        }
    }
}
