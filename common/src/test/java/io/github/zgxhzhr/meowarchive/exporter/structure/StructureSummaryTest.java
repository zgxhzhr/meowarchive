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
        Path file = Files.write(dir.resolve("result.jsonl"), "old\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try (StructureSummary summary = new StructureSummary(file)) {
            summary.append(new JsonObject());
            assertEquals("old\n", new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8));
        }
        assertEquals("old\n", new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8));
        assertNoTemporaryFiles();
    }

    @Test
    void commitReplacesWholeFile() throws IOException {
        Path file = Files.write(dir.resolve("result.jsonl"), "old\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try (StructureSummary summary = new StructureSummary(file)) {
            summary.append(new JsonObject());
            summary.append(new JsonObject());
            summary.commit();
        }
        assertEquals("{}\n{}\n", new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8));
        assertNoTemporaryFiles();
    }

    @Test
    void failedCommitReportsErrorAndCleansUp() throws IOException {
        Path target = Files.createDirectory(dir.resolve("result.jsonl"));
        Files.write(target.resolve("keep"), "old".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try (StructureSummary summary = new StructureSummary(target)) {
            summary.append(new JsonObject());
            assertThrows(IOException.class, summary::commit);
        }
        assertEquals("old", new String(Files.readAllBytes(target.resolve("keep")), java.nio.charset.StandardCharsets.UTF_8));
        assertNoTemporaryFiles();
    }

    private void assertNoTemporaryFiles() throws IOException {
        try (java.util.stream.Stream<java.nio.file.Path> files = Files.list(dir)) {
            assertEquals(1L, files.count());
        }
    }
}
