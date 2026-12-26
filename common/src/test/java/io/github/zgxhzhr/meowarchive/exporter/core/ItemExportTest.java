package io.github.zgxhzhr.meowarchive.exporter.core;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ItemExportTest {
    @BeforeAll
    static void init() {
        Bootstrap.bootStrap();
    }

    @Test
    void identityPreservesNbtAndIgnoresCountAndKeyOrder() {
        ItemStack stack = new ItemStack(Items.STONE);
        stack.getOrCreateTag().putInt("CustomModelData", 5);
        stack.getOrCreateTag().putString("mod", "abc");
        ItemIdentity original = new ItemIdentity(stack);
        ItemStack copy = new ItemStack(Items.STONE, 2);
        copy.getOrCreateTag().putString("mod", "abc");
        copy.getOrCreateTag().putInt("CustomModelData", 5);
        assertEquals(original, new ItemIdentity(copy));
        assertEquals(original.hashCode(), new ItemIdentity(copy).hashCode());
        stack.getOrCreateTag().putInt("CustomModelData", 6);
        assertNotEquals(original, new ItemIdentity(stack));
    }

    @Test
    void flattenedPathsDoNotOverwriteEachOther() {
        Target flat = Target.item(new ResourceLocation("test:a_b"), new ItemStack(Items.STONE));
        Target nested = Target.item(new ResourceLocation("test:a/b"), new ItemStack(Items.DIRT));
        IconNames names = new IconNames(Arrays.asList(nested, flat));
        assertEquals("a_b", names.base(flat));
        assertNotEquals(names.base(flat), names.base(nested));
        assertEquals(names.base(nested), new IconNames(Arrays.asList(flat, nested)).base(nested));
    }

    @Test
    void mergedBatchProducesOneRowAndSingleFilePreview(@org.junit.jupiter.api.io.TempDir Path root)
            throws java.io.IOException {
        List<Target> targets = mergedBatch();
        ArchiveWriter.write(root, targets, false, "neutral");
        PreviewWriter.write(root, targets);
        List<String> rows = Files.readAllLines(root.resolve("minecraft/minecraft_items.json"));
        assertEquals(1, rows.size());
        assertEquals("minecraft:stone", new com.google.gson.JsonParser().parse(rows.get(0))
                .getAsJsonObject().get("registerName").getAsString());
        String html = new String(Files.readAllBytes(root.resolve("minecraft/preview.html")), StandardCharsets.UTF_8);
        assertFalse(html.contains("__CARDS__"));
        assertTrue(html.contains("minecraft:stone"));
    }

    @Test
    void matchingDatapackStackKeepsRegistryId() {
        List<Target> targets = mergedBatch();
        assertEquals(1, targets.size());
        assertEquals("minecraft:stone", targets.get(0).id.toString());
        assertEquals(Target.ItemSource.BOTH, targets.get(0).itemSource);
    }

    private List<Target> mergedBatch() {
        Target stone = Target.item(new ResourceLocation("minecraft:stone"), new ItemStack(Items.STONE));
        List<Target> targets = new ArrayList<>();
        targets.add(stone);
        DatapackItemExport.Snapshot snapshot = new DatapackItemExport.Snapshot(
                Collections.singletonList("minecraft"), Collections.emptyMap(),
                Collections.singletonMap("minecraft", Collections.singletonList(new ItemStack(Items.STONE, 4))));
        DatapackItemExport.appendTargets(targets, Collections.singleton("minecraft"), snapshot);
        return targets;
    }

    @Test
    void spilledIconsRoundTripThroughBothWriters(@org.junit.jupiter.api.io.TempDir Path output)
            throws java.io.IOException {
        Target target = Target.item(new ResourceLocation("demo:lamp"), new ItemStack(Items.LANTERN));
        java.awt.image.BufferedImage image =
                new java.awt.image.BufferedImage(128, 128, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xffabcdef);
        byte[] png = io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil.png(image);
        byte[] animation = new byte[65537];
        new java.util.Random(1).nextBytes(animation);
        System.arraycopy("GIF89a".getBytes(StandardCharsets.US_ASCII), 0, animation, 0, 6);
        try (BatchIconStore store = new BatchIconStore(output, 1)) {
            byte[] first = {1};
            assertSame(first, store.keep(first).read());
            target.rememberPng(128, image, store.keep(png));
            target.rememberAnimation(32, store.keep(animation));
            try (java.util.stream.Stream<Path> files = Files.list(output)) {
                assertEquals(1, files.count());
            }
            ArchiveWriter.write(output, Collections.singletonList(target), true, "BUFF");
            PreviewWriter.write(output, Collections.singletonList(target));
            String json = new String(Files.readAllBytes(output.resolve("demo/demo_items.json")),
                    StandardCharsets.UTF_8);
            String html = new String(Files.readAllBytes(output.resolve("demo/preview.html")),
                    StandardCharsets.UTF_8);
            for (byte[] bytes : Arrays.asList(png, animation)) {
                String encoded = java.util.Base64.getEncoder().encodeToString(bytes);
                assertTrue(json.contains(encoded));
                assertTrue(html.contains(encoded));
                assertTrue(html.contains(encoded.length() + " chars"));
            }
        }
        try (java.util.stream.Stream<Path> files = Files.list(output)) {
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

    @Test
    void resumeReusesIconBytesWithoutDecodedPixels(@org.junit.jupiter.api.io.TempDir Path output)
            throws java.io.IOException {
        Path dir = Files.createDirectories(output.resolve("demo/icons"));
        for (int size : new int[]{32, 128}) {
            java.awt.image.BufferedImage image =
                    new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    image.setRGB(x, y, 0xFF2277BB);
                }
            }
            Files.write(dir.resolve("lamp_" + size + ".png"),
                    io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil.png(image));
        }
        io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig config =
                new io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig();
        config.outputDir = output.toString();
        config.embedIcons = false;
        config.resume = true;
        ExportService service = new ExportService();
        ExportRequest request = new ExportRequest(ExportMode.FULL);
        request.sizes.add(32);
        request.sizes.add(128);
        Target target = Target.item(new ResourceLocation("demo:lamp"), new ItemStack(Items.LANTERN));
        assertNull(service.startBatch(request, Collections.singletonList(target), config));
        String line = Files.readAllLines(output.resolve("events.jsonl")).get(0);
        com.google.gson.JsonObject event = new com.google.gson.JsonParser().parse(line).getAsJsonObject();
        assertEquals("resume", event.get("event").getAsString());
        assertEquals(1, event.get("reusedTargets").getAsInt());
        assertTrue(target.animatedGifs.isEmpty());
        assertTrue(target.icons.isEmpty(), "续跑不应保留解码像素");
        for (int size : request.sizes) {
            assertTrue(target.hasPng(size));
            assertArrayEquals(Files.readAllBytes(dir.resolve("lamp_" + size + ".png")), target.iconBytes(size));
        }
        service.onHudRender(null);
        assertFalse(service.isRunning());
        assertEquals(0, service.failed());
        assertEquals(1, service.total());
        assertEquals(1, service.done());
        assertEquals(1.0, service.progressFraction());
    }
}
