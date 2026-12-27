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
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StructureSpriteTest {
    private static final StructureData.EntitySnap BEAST = new StructureData.EntitySnap(
            new ResourceLocation("example", "beast"), 1, 0, 1, "{}");
    private static final StructureData.EntitySnap PAINTING = new StructureData.EntitySnap(
            new ResourceLocation("minecraft", "painting"), 1, 0, 1, "{}");

    private static void assertNumbers(JsonArray array, float... expected) {
        assertTrue(array.size() >= expected.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], array.get(i).getAsFloat(), 1e-4F, "index " + i);
        }
    }

    /** 16x16 图中 x=5..10、y=2..13 有不透明图案；实体 1x2 高，裁剪后为 6x12 → 显示 1x2。 */
    private static BufferedImage pattern() {
        BufferedImage icon = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 2; y < 14; y++) {
            for (int x = 5; x < 11; x++) {
                icon.setRGB(x, y, 0xff00ccff);
            }
        }
        return icon;
    }

    @Test
    void cropsTransparentPaddingAndAnchorsFeet() {
        BufferedImage icon = pattern();
        StructureModelBuilder.SpriteCrop crop = StructureModelBuilder.cropSprite(icon, 1, 2);
        assertNotNull(crop);
        assertEquals(6, crop.image.getWidth());
        assertEquals(12, crop.image.getHeight());
        assertEquals(0xff00ccff, crop.image.getRGB(0, 0));
        assertEquals(0xff00ccff, crop.image.getRGB(5, 11));
        assertEquals(1F, crop.width, 1e-5F);
        assertEquals(2F, crop.height, 1e-5F);

        StructureAtlas atlas = new StructureAtlas();
        List<StructureModelBuilder.EntitySprite> sprites = new ArrayList<>();
        Map<StructureData.EntitySnap, JsonArray> bounds = new IdentityHashMap<>();
        StructureModelBuilder.EntitySprite sprite = StructureModelBuilder.addSprite(
                atlas, sprites, bounds, BEAST, icon, 1F, 2F, null);
        assertNotNull(sprite);
        assertEquals(1F, sprite.width, 1e-5F);
        assertEquals(2F, sprite.height, 1e-5F);
        assertFalse(sprite.decoration);
        assertEquals(1, sprites.size());
        assertEquals(1, atlas.sprites.size());
        assertNumbers(bounds.get(BEAST), 0.5F, 0F, 0.5F, 1.5F, 2F, 1.5F);
    }

    @Test
    void ignoresPixelsBelowAlphaThresholdAndRejectsEmptyImage() {
        BufferedImage icon = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        assertNull(StructureModelBuilder.cropSprite(icon, 1, 2));
        assertNull(StructureModelBuilder.cropSprite(null, 1, 2));
        // alpha 12 视为透明；alpha 13 是阈值内第一个可见像素。
        icon.setRGB(0, 0, 0x0cffffff);
        assertNull(StructureModelBuilder.cropSprite(icon, 1, 2));
        icon.setRGB(4, 6, 0x0dffffff);
        StructureModelBuilder.SpriteCrop crop = StructureModelBuilder.cropSprite(icon, 1, 1);
        assertNotNull(crop);
        assertEquals(1, crop.image.getWidth());
        assertEquals(1, crop.image.getHeight());
        assertEquals(1F, crop.width, 1e-5F);
        assertEquals(1F, crop.height, 1e-5F);
    }

    @Test
    void emptyImageProducesNoSpriteAtlasTileOrBounds() {
        StructureAtlas atlas = new StructureAtlas();
        List<StructureModelBuilder.EntitySprite> sprites = new ArrayList<>();
        Map<StructureData.EntitySnap, JsonArray> bounds = new IdentityHashMap<>();
        BufferedImage blank = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        assertNull(StructureModelBuilder.addSprite(atlas, sprites, bounds, BEAST, blank, 1F, 2F, null));
        assertTrue(sprites.isEmpty());
        assertTrue(atlas.sprites.isEmpty());
        assertTrue(bounds.isEmpty());
    }

    @Test
    void scalesByEntityExtentAndKeepsCroppedAspect() {
        // 8x4 的裁剪图，实体 0.1x0.1：按最小 0.2 定基准，显示 0.2x0.1。
        BufferedImage icon = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 4; y < 8; y++) {
            for (int x = 2; x < 10; x++) {
                icon.setRGB(x, y, 0xffffffff);
            }
        }
        StructureModelBuilder.SpriteCrop crop = StructureModelBuilder.cropSprite(icon, 0.1F, 0.1F);
        assertNotNull(crop);
        assertEquals(8, crop.image.getWidth());
        assertEquals(4, crop.image.getHeight());
        assertEquals(0.2F, crop.width, 1e-5F);
        assertEquals(0.1F, crop.height, 1e-5F);
    }

    @Test
    void marksPaintingsAsAlwaysVisibleDecorations() {
        assertTrue(StructureModelBuilder.isDecoration(PAINTING, null));
        assertFalse(StructureModelBuilder.isDecoration(BEAST, null));
        StructureAtlas atlas = new StructureAtlas();
        List<StructureModelBuilder.EntitySprite> sprites = new ArrayList<>();
        Map<StructureData.EntitySnap, JsonArray> bounds = new IdentityHashMap<>();
        StructureModelBuilder.EntitySprite sprite = StructureModelBuilder.addSprite(
                atlas, sprites, bounds, PAINTING, pattern(), 1F, 2F, null);
        assertNotNull(sprite);
        assertTrue(sprite.decoration);
        assertEquals(0, sprites.get(0).tile);
    }

    @Test
    void writesLegacyNineItemsAndTenthDecorationFlag() {
        StructureAtlas.Sprite tile = new StructureAtlas.Sprite(
                new BufferedImage(6, 12, BufferedImage.TYPE_INT_ARGB));
        tile.x = 0;
        tile.y = 0;
        StructureModelBuilder.EntitySprite plain = new StructureModelBuilder.EntitySprite(
                0, 1, 0, 1, 1, 2, false);
        JsonArray nine = StructureModelBuilder.spriteJson(plain, tile, 1024, 16);
        assertEquals(9, nine.size());
        assertNumbers(nine, 1F, 0F, 1F, 1F, 2F, 0.0005F, 0.0313F, 0.0054F, 0.7188F);

        StructureModelBuilder.EntitySprite decoration = new StructureModelBuilder.EntitySprite(
                0, 1, 0, 1, 1, 2, true);
        JsonArray ten = StructureModelBuilder.spriteJson(decoration, tile, 1024, 16);
        assertEquals(10, ten.size());
        assertTrue(ten.get(9).getAsBoolean());
        assertNumbers(ten, 1F, 0F, 1F, 1F, 2F, 0.0005F, 0.0313F, 0.0054F, 0.7188F);
    }

    @Test
    void packedMetadataKeepsLegacyAndDecorationSprites() {
        StructureAtlas.Sprite tile = new StructureAtlas.Sprite(
                new BufferedImage(6, 12, BufferedImage.TYPE_INT_ARGB));
        tile.x = 0;
        tile.y = 0;
        JsonArray sprites = new JsonArray();
        sprites.add(StructureModelBuilder.spriteJson(
                new StructureModelBuilder.EntitySprite(0, 1, 0, 1, 1, 2, false), tile, 1024, 16));
        sprites.add(StructureModelBuilder.spriteJson(
                new StructureModelBuilder.EntitySprite(0, 2, 0, 2, 1, 2, true), tile, 1024, 16));
        JsonObject root = new JsonParser().parse(
                "{\"id\":\"test:scene\",\"size\":[2,2,2],\"states\":[],\"blocks\":[],\"entities\":[],\"blockEntities\":{}}"
        ).getAsJsonObject();
        root.add("entitySprites", sprites);
        BufferedImage atlasImage = new BufferedImage(1024, 16, BufferedImage.TYPE_INT_ARGB);
        byte[] payload = StructureHtmlPacker.packContainer(root, atlasImage);
        int length = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt(3);
        JsonObject meta = new JsonParser().parse(new String(payload, 7, length, StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonArray packed = meta.getAsJsonArray("entitySprites");
        assertEquals(2, packed.size());
        assertEquals(9, packed.get(0).getAsJsonArray().size());
        JsonArray decoration = packed.get(1).getAsJsonArray();
        assertEquals(10, decoration.size());
        assertTrue(decoration.get(9).getAsBoolean());
    }

    @Test
    void rollbackDropsPartialAppendAndKeepsEarlierQuads() {
        List<StructureMesh.Quad> out = new ArrayList<>();
        StructureMesh.Quad existing = new StructureMesh.Quad();
        out.add(existing);

        // 返回 false：追加了半截也必须撤回，之前的 quad 保持原样。
        assertFalse(StructureModelBuilder.appendRollback(out, 1, () -> {
            out.add(new StructureMesh.Quad());
            out.add(new StructureMesh.Quad());
            return false;
        }));
        assertEquals(1, out.size());
        assertSame(existing, out.get(0));

        // 抛出异常：同样撤回本次写入的残片。
        assertFalse(StructureModelBuilder.appendRollback(out, 1, () -> {
            out.add(new StructureMesh.Quad());
            throw new IllegalStateException("missing texture");
        }));
        assertEquals(1, out.size());
        assertSame(existing, out.get(0));

        // 面数不符由调用方算完返回 false，同样整次回滚。
        assertFalse(StructureModelBuilder.appendRollback(out, 1, () -> {
            out.add(new StructureMesh.Quad());
            return out.size() - 1 == 2;
        }));
        assertEquals(1, out.size());
        assertSame(existing, out.get(0));

        // 成功时保留本次追加。
        assertTrue(StructureModelBuilder.appendRollback(out, 1, () -> {
            out.add(new StructureMesh.Quad());
            return true;
        }));
        assertEquals(2, out.size());
        assertSame(existing, out.get(0));
    }
}
