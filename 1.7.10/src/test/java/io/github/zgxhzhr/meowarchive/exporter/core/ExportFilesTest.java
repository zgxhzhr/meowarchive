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
}
