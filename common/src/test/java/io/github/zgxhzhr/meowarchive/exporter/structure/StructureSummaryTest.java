package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StructureSummaryTest {
    @TempDir Path dir;

    @Test
    void packedRecordsRemainSingleLinesAndFailuresStayEmpty() throws IOException {
        Path path = dir.resolve("models.jsonl");
        String payload = " \n\t\u0001\"\\中文\u00e9 ";
        try (StructureSummary summary = new StructureSummary(path)) {
            for (boolean structure : new boolean[]{true, false}) {
                JsonObject row = new JsonObject();
                StructureSummary.addPayload(row, structure, payload);
                summary.append(row);
            }
            summary.commit();
        }
        var lines = Files.readAllLines(path);
        assertEquals(2, lines.size());
        for (int i = 0; i < lines.size(); i++) {
            var row = com.google.gson.JsonParser.parseString(lines.get(i)).getAsJsonObject();
            assertEquals("meowarchive-v1", row.get("encoding").getAsString());
            assertEquals(payload, row.get(i == 0 ? "structure" : "data").getAsString());
        }
        JsonObject failed = new JsonObject();
        StructureSummary.addPayload(failed, true, null);
        assertFalse(failed.has("encoding"));
        assertEquals(0, failed.getAsJsonObject("structure").size());
    }

    @Test
    void cancellationKeepsPreviousSummary() throws IOException {
        Path file = Files.writeString(dir.resolve("result.jsonl"), "old\n");
        try (var summary = new StructureSummary(file)) {
            summary.append(new JsonObject());
            assertEquals("old\n", Files.readString(file));
        }
        assertEquals("old\n", Files.readString(file));
        assertNoTemporaryFiles();
    }

    @Test
    void commitReplacesWholeFile() throws IOException {
        Path file = Files.writeString(dir.resolve("result.jsonl"), "old\n");
        try (var summary = new StructureSummary(file)) {
            summary.append(new JsonObject());
            summary.append(new JsonObject());
            summary.commit();
        }
        assertEquals("{}\n{}\n", Files.readString(file));
        assertNoTemporaryFiles();
    }

    @Test
    void failedCommitReportsErrorAndCleansUp() throws IOException {
        Path target = Files.createDirectory(dir.resolve("result.jsonl"));
        Files.writeString(target.resolve("keep"), "old");
        try (var summary = new StructureSummary(target)) {
            summary.append(new JsonObject());
            assertThrows(IOException.class, summary::commit);
        }
        assertEquals("old", Files.readString(target.resolve("keep")));
        assertNoTemporaryFiles();
    }

    private void assertNoTemporaryFiles() throws IOException {
        try (var files = Files.list(dir)) {
            assertEquals(1L, files.count());
        }
    }
}
