package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import io.github.zgxhzhr.meowarchive.exporter.render.WebpEncoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExportFilesTest {
    @Test
    void partialOutputIsNeverPublished(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("items.json");
        Files.write(file, "old".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> ExportFiles.writeText(file, writer -> {
            writer.write("incomplete");
            writer.flush();
            assertEquals("old", new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8));
            throw new IOException("interrupted");
        }));
        assertEquals("old", new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8));
        try (java.util.stream.Stream<java.nio.file.Path> entries = Files.list(dir)) {
            assertEquals(java.util.Arrays.asList(file), entries.collect(java.util.stream.Collectors.toList()));
        }
        assertEquals(6, ExportFiles.writeText(file, writer -> writer.write("完整")));
        assertEquals("完整", new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void validAnimationsMatchOnlyTheirOwnSizeAndFormat() throws IOException {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(5, 5, 0xFFFF2200);
        java.util.List<BufferedImage> frames = java.util.Arrays.asList(image, image);
        java.util.List<Integer> delays = java.util.Arrays.asList(100, 120);
        check(ImageUtil.gif(frames, delays), "gif");
        if (WebpEncoder.available()) check(WebpEncoder.animate(frames, delays), "webp");
    }

    private static void check(byte[] bytes, String ext) throws IOException {
        assertTrue(IconCache.matches(bytes, ext, 32));
        assertFalse(IconCache.matches(bytes, ext, 128));
        assertFalse(IconCache.matches(bytes, ext.equals("gif") ? "webp" : "gif", 32));
        assertFalse(IconCache.matches(Arrays.copyOf(bytes, bytes.length - 1), ext, 32));
    }
}
