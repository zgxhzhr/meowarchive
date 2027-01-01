package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class StructureMotionTest {
    @Test
    void frameOrderTintAndInterpolationArePreserved() {
        var definition = JsonParser.parseString("""
                {"width":1,"height":1,"frametime":3,"interpolate":true,
                 "frames":[1,{"index":0,"time":5},1]}
                """).getAsJsonObject();
        var sheet = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        sheet.setRGB(0, 0, 0x80FFFFFF);
        sheet.setRGB(1, 0, 0xFF000000);
        var motion = new StructureMotion();
        motion.add(0, sheet, AnimationMetadataSection.CODEC.parse(JsonOps.INSTANCE, definition).getOrThrow(),
                1, 1, 0xFF336699, 255);
        var model = new JsonObject();
        motion.write(model, i -> new JsonArray());
        var clip = model.getAsJsonObject("motion").getAsJsonArray("clips").get(0).getAsJsonObject();
        assertTrue(clip.get("interpolate").getAsBoolean());
        assertEquals("[1,3,0,5,1,3]", clip.get("order").toString());
        assertArrayEquals(new byte[]{51, 102, -103, -128, 0, 0, 0, -1},
                Base64.getDecoder().decode(clip.get("rgba").getAsString()));
    }

    @Test
    void playbackScriptOnlyInAnimatedExports(@TempDir Path dir) throws IOException {
        var model = JsonParser.parseString("""
                {"id":"test","size":[1,1,1],"blocks":[[0,0,0,0]],"states":[{"id":"test","q":[]}]}
                """).getAsJsonObject();
        var result = new StructureModelBuilder.Result(model, new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB));
        Path file = dir.resolve("preview.html");
        for (boolean enabled : new boolean[]{false, true, false}) {
            if (enabled) {
                var motion = new StructureMotion();
                motion.fluid("water", 0, 0, 0, 0);
                motion.write(model, i -> JsonParser.parseString("[0,0,1,1]").getAsJsonArray());
            } else model.remove("motion");
            StructureHtmlWriter.write(file, null, result);
            String html = Files.readString(file);
            assertEquals(enabled, html.contains("function createFluidField("));
            assertEquals(enabled, html.contains("暂停动画"));
            assertEquals(enabled, html.contains("继续播放"));
            assertFalse(html.contains("<script src="));
        }
    }
    @Test
    void aliasesTolerateSkippedVariantIndices() {
        var motion = new StructureMotion();
        motion.fluid("water", 0, 0, 0, 0);
        motion.fluid("water", 1, -1, 0, 0);
        motion.shapes.add(4159);
        motion.shapes.add(63);
        // 变体跳号（上下文模型或染色在初始状态之后追加），不应抛异常且按索引补齐
        motion.alias(0, 4);
        motion.alias(1, 5);
        var model = new JsonObject();
        motion.write(model, i -> new JsonArray());
        var json = model.getAsJsonObject("motion");
        var shapes = json.getAsJsonArray("shapes");
        assertEquals(6, shapes.size());
        assertEquals(4159, shapes.get(4).getAsInt());
        assertEquals(63, shapes.get(5).getAsInt());
        var levels = json.getAsJsonObject("fluids").getAsJsonObject("water").getAsJsonObject("levels");
        assertEquals(levels.get("0"), levels.get("4"));
        assertEquals(levels.get("1"), levels.get("5"));
    }
}
