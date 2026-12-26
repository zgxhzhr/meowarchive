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
