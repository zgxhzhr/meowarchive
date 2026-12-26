package io.github.zgxhzhr.meowarchive.exporter.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import static org.junit.jupiter.api.Assertions.*;

class ExportFilesTest {
    @Test
    void failedWritePreservesPreviousArchive(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("items.json");
        ExportFiles.writeText(file, writer -> writer.write("complete"));
        assertThrows(IOException.class, () -> ExportFiles.writeText(file, writer -> {
            writer.write("partial");
            throw new IOException("cancel");
        }));
        assertEquals("complete", Files.readAllLines(file).get(0));
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void checksCacheDimensionsAndTruncation() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB), "gif", bytes);
        assertTrue(IconCache.matches(bytes.toByteArray(), "gif", 32));
        assertFalse(IconCache.matches(bytes.toByteArray(), "gif", 128));
        assertFalse(IconCache.matches(new byte[3], "gif", 32));
    }

    @Test
    void conflictingPathsDoNotShareCacheOrRemoveOtherIcons() {
        Target fluid = Target.fluid(new net.minecraft.util.ResourceLocation("demo:water"), null);
        Target same = Target.entity(new net.minecraft.util.ResourceLocation("demo:Water"), null);
        Target namedStill = Target.entity(new net.minecraft.util.ResourceLocation("demo:water_still"), null);
        IconNames names = new IconNames(java.util.Arrays.asList(fluid, same, namedStill));
        assertTrue(names.ambiguous(fluid));
        assertTrue(names.ambiguous(same));
        assertFalse(names.base(fluid).equalsIgnoreCase(names.base(same)));
        assertFalse(new IconNames(java.util.Arrays.asList(fluid, namedStill)).canCleanStill(fluid));
    }

    @Test
    void spilledIconsRoundTripThroughBothWriters(@TempDir Path output) throws IOException {
        Target target = Target.entity(new net.minecraft.util.ResourceLocation("demo:lamp"), null);
        java.awt.image.BufferedImage image =
                new java.awt.image.BufferedImage(128, 128, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xffabcdef);
        byte[] png = io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil.png(image);
        byte[] animation = new byte[65537];
        new java.util.Random(1).nextBytes(animation);
        System.arraycopy("GIF89a".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, animation, 0, 6);
        try (BatchIconStore store = new BatchIconStore(output, 1)) {
            byte[] first = {1};
            assertSame(first, store.keep(first).read());
            target.rememberPng(128, image, store.keep(png));
            target.rememberAnimation(32, store.keep(animation));
            try (Stream<Path> files = Files.list(output)) {
                assertEquals(1, files.count());
            }
            ArchiveWriter.write(output, java.util.Collections.singletonList(target), true, "BUFF");
            PreviewWriter.write(output, java.util.Collections.singletonList(target));
            String json = new String(Files.readAllBytes(output.resolve("demo/demo_entities.json")),
                    java.nio.charset.StandardCharsets.UTF_8);
            String html = new String(Files.readAllBytes(output.resolve("demo/preview.html")),
                    java.nio.charset.StandardCharsets.UTF_8);
            for (byte[] bytes : java.util.Arrays.asList(png, animation)) {
                String encoded = java.util.Base64.getEncoder().encodeToString(bytes);
                assertTrue(json.contains(encoded));
                assertTrue(html.contains(encoded));
                assertTrue(html.contains(encoded.length() + " chars"));
            }
        }
        try (Stream<Path> files = Files.list(output)) {
            assertFalse(files.anyMatch(path -> path.toString().endsWith(".tmp")));
        }
    }

    @Test
    void onlyStandaloneIconsSkipUnselectedSizes() {
        for (ExportMode mode : ExportMode.values()) {
            ExportRequest request = new ExportRequest(mode);
            request.sizes.add(32);
            assertTrue(request.needsIcon(32));
            assertEquals(mode == ExportMode.FULL || mode == ExportMode.JSON_ONLY, request.needsIcon(128));
        }
    }
}
