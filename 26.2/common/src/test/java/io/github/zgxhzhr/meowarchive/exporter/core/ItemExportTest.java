package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.SharedConstants;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ItemExportTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static Target item(String path) {
        return Target.item(Identifier.fromNamespaceAndPath("demo", path), ItemStack.EMPTY);
    }

    @Test
    void onlyRequestedSizesAreWrittenForPackAndRegistryItems() {
        for (ExportMode mode : ExportMode.values()) {
            var request = new ExportRequest(mode);
            request.sizes.add(32);
            assertTrue(request.needsIcon(32));
            assertEquals(mode == ExportMode.FULL || mode == ExportMode.JSON_ONLY, request.needsIcon(128));
            assertEquals(mode != ExportMode.JSON_ONLY, request.writesIcon(32));
            assertFalse(request.writesIcon(128));
        }
    }

    @Test
    void spilledIconsRoundTripThroughBothWriters(@TempDir Path output) throws IOException {
        Target target = item("lamp");
        var image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xffabcdef);
        byte[] png = ImageUtil.png(image);
        byte[] animation = new byte[65537];
        new java.util.Random(1).nextBytes(animation);
        System.arraycopy("GIF89a".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, animation, 0, 6);
        try (var store = new BatchIconStore(output, 1)) {
            byte[] first = {1};
            assertSame(first, store.keep(first).read());
            target.rememberPng(128, image, store.keep(png));
            target.rememberAnimation(32, store.keep(animation));
            assertTrue(target.hasIcon());
            assertTrue(target.hasPng(128));
            assertFalse(target.hasPng(32));
            assertTrue(target.hasAnimation(32));
            assertFalse(target.hasAnimation(128));
            try (var files = Files.list(output)) {
                assertEquals(1, files.count());
            }
            ArchiveWriter.write(output, List.of(target), true, "BUFF");
            PreviewWriter.write(output, List.of(target));
            String json = Files.readString(output.resolve("demo/demo_items.json"));
            String html = Files.readString(output.resolve("demo/preview.html"));
            for (byte[] bytes : List.of(png, animation)) {
                String encoded = java.util.Base64.getEncoder().encodeToString(bytes);
                assertTrue(json.contains(encoded));
                assertTrue(html.contains(encoded));
                assertTrue(html.contains(encoded.length() + " chars"));
            }
        }
        try (var files = Files.list(output)) {
            assertTrue(files.noneMatch(path -> path.toString().endsWith(".tmp")));
        }
    }

    @Test
    void storedIconBytesAreReadableWithoutDecodedImages(@TempDir Path temp) throws IOException {
        var image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xffabcdef);
        byte[] png = ImageUtil.png(image);
        Target target = item("lamp");
        try (var store = new BatchIconStore(temp, 16)) {
            target.rememberPng(128, image, store.keep(png));
            assertTrue(target.hasPng(128));
            assertTrue(target.hasIcon());
            assertArrayEquals(png, target.iconBytes(128));
            assertEquals(0, target.largeColorCount());
            Target entity = Target.entity(Identifier.fromNamespaceAndPath("demo", "cat"), null);
            entity.rememberPng(128, image, store.keep(png));
            assertEquals(1, entity.largeColorCount());
            target.forgetStoredIcons();
            assertFalse(target.hasIcon());
            assertFalse(target.hasPng(128));
            assertNull(target.iconBytes(128));
        } finally {
            target.icons.clear();
            target.animatedGifs.clear();
        }
    }

    @Test
    void previewKeepsEmptyGiveName() {
        assertEquals("", PreviewWriter.giveName(ItemStack.EMPTY));
    }
}
