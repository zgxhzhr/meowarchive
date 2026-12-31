package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StructureHtmlWriterTest {
    private final BufferedImage atlas = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);

    @Test
    void noEmptyIndexOrDirectoryAndOnlyRemoveOurOwnEmptyPage(@TempDir Path dir) throws IOException {
        for (var job : StructureExportService.Job.values()) {
            Path parent = dir.resolve(job.folder + "_demo");
            String ns = parent.getFileName().toString();
            Path index = parent.resolve(job.folder).resolve("index.html");
            StructureHtmlWriter.updateIndex(dir, ns, job, List.of());
            assertFalse(Files.exists(parent));
            assertTrue(Files.isDirectory(dir));
            Files.createDirectories(index.getParent());
            Files.writeString(index, StructureHtmlWriter.indexHtml(ns, job.label, List.of()));
            StructureHtmlWriter.updateIndex(dir, ns, job, List.of());
            assertFalse(Files.exists(parent));
            assertTrue(Files.isDirectory(dir));
            Files.createDirectories(index.getParent());
            Path summary = Files.writeString(parent.resolve(ns + job.suffix + ".jsonl"), "failed");
            StructureHtmlWriter.updateIndex(dir, ns, job, List.of());
            assertFalse(Files.exists(index.getParent()));
            assertEquals("failed", Files.readString(summary));
            Files.createDirectories(index.getParent());
            Files.writeString(index, "custom");
            StructureHtmlWriter.updateIndex(dir, ns, job, List.of());
            assertEquals("custom", Files.readString(index));
            StructureHtmlWriter.updateIndex(dir, ns, job,
                    List.<String[]>of(new String[]{"tower.html", "demo:tower", "1 × 2 × 3"}));
            String previous = Files.readString(index);
            assertTrue(previous.contains("tower.html"));
            StructureHtmlWriter.updateIndex(dir, ns, job, List.of());
            assertEquals(previous, Files.readString(index));
        }
    }

    @Test
    void cleanupNeverEscapesOutputOrRecursesIntoOtherFolders(@TempDir Path dir) throws IOException {
        var job = StructureExportService.Job.STRUCTURE;
        Path output = Files.createDirectory(dir.resolve("out"));
        Path outside = Files.createDirectory(dir.resolve("structures"));
        StructureHtmlWriter.updateIndex(output, "..", job, List.of());
        StructureHtmlWriter.updateIndex(output, ".", job, List.of());
        assertTrue(Files.isDirectory(outside));
        assertTrue(Files.isDirectory(output));
        Path child = Files.createDirectories(output.resolve("demo/structures/keep"));
        StructureHtmlWriter.updateIndex(output, "demo", job, List.of());
        assertTrue(Files.isDirectory(child));
    }

    private JsonObject sample(String blocks) {
        return JsonParser.parseString("""
                {"id":"test:block","size":[2,2,1],"states":[{"id":"test:a","q":[]},{"id":"test:b","q":[]}],
                 "blocks":%s,"entities":[],"blockEntities":{}}
                """.formatted(blocks)).getAsJsonObject();
    }

    @Test
    void onlyModelAndTextureAreCompressed(@TempDir Path dir) throws IOException {
        JsonObject data = sample("[[0,0,0,0],[1,1,0,1,1]]");
        String payload = StructureHtmlPacker.pack(data, atlas);
        Path page = dir.resolve("test.html");
        assertEquals(payload, StructureHtmlWriter.writePacked(page, null, new StructureModelBuilder.Result(data, atlas)));
        String html = Files.readString(page);
        String marker = "id=\"blob\">";
        int start = html.indexOf(marker);
        assertTrue(start >= 0);
        start += marker.length();
        assertEquals(payload, html.substring(start, html.indexOf("</script>", start)));
        assertEquals(1, html.split("application/octet-stream", -1).length - 1);
        assertFalse(html.contains("id=\"code\""));
        assertFalse(html.contains("{{DATA}}"));
        assertFalse(html.contains("<script src="));
        assertFalse(html.contains("<link rel=\"stylesheet\""));
        try (var files = Files.list(dir)) {
            assertEquals(java.util.List.of(page), files.toList());
        }
        assertTrue(html.contains("const { model, texture } = decodeStructure(source.textContent)"));
        assertTrue(html.contains("renderStructure(model, texture)"));
        for (String file : new String[]{"codec.js", "viewer.js", "preview.css"}) {
            try (var stream = getClass().getResourceAsStream("/meowarchive/structure/" + file)) {
                assertNotNull(stream);
                assertTrue(html.contains(new String(stream.readAllBytes(), StandardCharsets.UTF_8)), file);
            }
        }
    }

    @Test
    void templateChangesOnlyAtTheDataSlot(@TempDir Path dir) throws IOException {
        Path first = dir.resolve("first.html");
        Path second = dir.resolve("second.html");
        StructureHtmlWriter.write(first, null, new StructureModelBuilder.Result(sample("[]"), atlas));
        atlas.setRGB(1, 1, 0xff123456);
        StructureHtmlWriter.write(second, null, new StructureModelBuilder.Result(sample("[[0,0,0,0]]"), atlas));
        String a = Files.readString(first);
        String b = Files.readString(second);
        String marker = "id=\"blob\">";
        int start = a.indexOf(marker) + marker.length();
        assertNotEquals(a, b);
        assertEquals(a.substring(0, start), b.substring(0, start));
        assertEquals(a.substring(a.indexOf("</script>", start)), b.substring(b.indexOf("</script>", start)));
    }

    @Test
    void lastPartialGroupCannotEmitNulOrMarkup() {
        String nul = StructureHtmlPacker.safeEncode(new byte[]{2});
        String markup = StructureHtmlPacker.safeEncode(new byte[]{85, 85, 85, 85, 79});
        assertEquals(2, nul.length());
        assertEquals(6, markup.length());
        assertEquals(1, nul.charAt(1));
        assertEquals(61, markup.charAt(5));
    }

    private JsonArray face(float u, float v) {
        JsonArray q = new JsonArray();
        // 水平翻转，旋转的 UV 不依赖顶点编号判断内收方向。
        for (int i = 0; i < 4; i++) {
            q.add(i / 2);
            q.add(i % 2);
            q.add(0);
            q.add(i < 2 ? u : 0.75F);
            q.add(i == 0 || i == 3 ? v : 0.875F);
        }
        q.add(1);
        q.add(1);
        q.add(1);
        return q;
    }

    @Test
    void sourcePrecisionDoesNotIncreasePackedData() {
        JsonObject precise = sample("[[0,0,0,0]]");
        JsonObject rounded = precise.deepCopy();
        for (String key : new String[]{"q", "qAlpha"}) {
            precise.getAsJsonArray("states").get(0).getAsJsonObject().add(key, face(0.90625F, 0.765625F));
            rounded.getAsJsonArray("states").get(0).getAsJsonObject().add(key, face(0.9063F, 0.7656F));
        }
        for (String key : StructureUv.EXTRA_KEYS) {
            precise.add(key, face(0.90625F, 0.765625F));
            rounded.add(key, face(0.9063F, 0.7656F));
        }
        assertArrayEquals(StructureHtmlPacker.packContainer(rounded, atlas),
                StructureHtmlPacker.packContainer(precise, atlas));
        assertEquals(0.765625F, precise.getAsJsonArray("extra").get(4).getAsFloat());
    }

    @Test
    void fixesLegacyOakSeamAndPreservesInteriorCoordinates() {
        JsonObject model = sample("[]");
        for (String key : StructureUv.EXTRA_KEYS) {
            model.add(key, face(0.9063F, 0.7656F));
        }
        JsonObject state = model.getAsJsonArray("states").get(0).getAsJsonObject();
        state.add("q", face(0.90625F, 0.765625F));
        state.add("qAlpha", face(0.90625F, 0.765625F));
        StructureUv.insetEdges(model, 1024, 2048);
        for (String key : StructureUv.EXTRA_KEYS) {
            JsonArray q = model.getAsJsonArray(key);
            assertEquals(1568.02, q.get(4).getAsDouble() * 2048, 0.001);
            assertEquals(927.98, q.get(3).getAsDouble() * 1024, 0.001);
            assertEquals(1, q.get(20).getAsInt());
        }
        for (String key : new String[]{"q", "qAlpha"}) {
            assertEquals(1568.02, state.getAsJsonArray(key).get(4).getAsDouble() * 2048, 0.001);
        }
    }

    @Test
    void jsonAndSummaryShareSafeCoordinates(@TempDir Path dir) throws IOException {
        JsonObject model = sample("[[0,0,0,0]]");
        model.add("extra", face(0.9375F, 0.123456F));
        Path json = dir.resolve("structure.json");
        StructureHtmlWriter.write(dir.resolve("structure.html"), json, new StructureModelBuilder.Result(model, atlas));
        JsonArray exported = JsonParser.parseString(Files.readString(json)).getAsJsonObject().getAsJsonArray("extra");
        assertEquals(14.98, exported.get(3).getAsDouble() * 16, 0.001);
        assertEquals(0.123456F, exported.get(4).getAsFloat());
        assertEquals(model.getAsJsonArray("extra").get(3).getAsFloat(), exported.get(3).getAsFloat());
    }

    @Test
    void sortingPreservesStateAndExtraGeometryMarker() {
        JsonObject sorted = sample("[[0,0,0,0],[1,0,0,1,1],[0,1,0,1]]");
        JsonObject unsorted = sample("[[1,0,0,1,1],[0,1,0,1],[0,0,0,0]]");
        assertArrayEquals(StructureHtmlPacker.packContainer(sorted, atlas),
                StructureHtmlPacker.packContainer(unsorted, atlas));
    }
}
