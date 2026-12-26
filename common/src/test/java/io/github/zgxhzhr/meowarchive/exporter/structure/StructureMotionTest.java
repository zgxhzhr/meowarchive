package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
        com.google.gson.JsonObject definition = new JsonParser().parse("{\"width\":1,\"height\":1,\"frametime\":3,\"interpolate\":true,\n                 \"frames\":[1,{\"index\":0,\"time\":5},1]}").getAsJsonObject();
        BufferedImage sheet = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        sheet.setRGB(0, 0, 0x80FFFFFF);
        sheet.setRGB(1, 0, 0xFF000000);
        StructureMotion motion = new StructureMotion();
        motion.add(0, sheet, AnimationMetadataSection.SERIALIZER.fromJson(definition), 1, 1, 0xFF336699, 255);
        JsonObject model = new JsonObject();
        motion.write(model, i -> new JsonArray());
        com.google.gson.JsonObject clip = model.getAsJsonObject("motion").getAsJsonArray("clips").get(0).getAsJsonObject();
        assertTrue(clip.get("interpolate").getAsBoolean());
        assertEquals("[1,3,0,5,1,3]", clip.get("order").toString());
        assertArrayEquals(new byte[]{51, 102, -103, -128, 0, 0, 0, -1},
                Base64.getDecoder().decode(clip.get("rgba").getAsString()));
    }

    @Test
    void playbackScriptOnlyInAnimatedExports(@TempDir Path dir) throws IOException {
        JsonObject model = new JsonParser().parse("{\"id\":\"test\",\"size\":[1,1,1],\"blocks\":[[0,0,0,0]],\"states\":[{\"id\":\"test\",\"q\":[]}]}").getAsJsonObject();
        StructureModelBuilder.Result result = new StructureModelBuilder.Result(model, new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB));
        Path file = dir.resolve("preview.html");
        for (boolean enabled : new boolean[]{false, true, false}) {
            if (enabled) {
                StructureMotion motion = new StructureMotion();
                motion.fluid("water", 0, 0, 0, 0);
                motion.write(model, i -> new JsonParser().parse("[0,0,1,1]").getAsJsonArray());
            } else model.remove("motion");
            StructureHtmlWriter.write(file, null, result);
            String html = new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(enabled, html.contains("function createFluidField("));
            assertEquals(enabled, html.contains("暂停动画"));
            assertEquals(enabled, html.contains("继续播放"));
            assertFalse(html.contains("<script src="));
        }
    }
}
