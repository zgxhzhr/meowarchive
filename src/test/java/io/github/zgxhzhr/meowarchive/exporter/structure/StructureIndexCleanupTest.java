package io.github.zgxhzhr.meowarchive.exporter.structure;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class StructureIndexCleanupTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void cleanupPreservesUnrelatedFiles() throws Exception {
        Path output = temp.newFolder("output").toPath();
        List<String[]> empty = Collections.emptyList();
        for (StructureExportService.Job job : StructureExportService.Job.values()) {
            String ns = job.folder + "_test";
            Path parent = output.resolve(ns);
            Path dir = parent.resolve(job.folder);
            Path index = dir.resolve("index.html");
            StructureHtmlWriter.updateIndex(output, ns, job, empty);
            assertFalse(Files.exists(parent));
            Files.createDirectories(dir);
            Files.write(index, StructureHtmlWriter.indexHtml(ns, job.label, empty).getBytes(StandardCharsets.UTF_8));
            StructureHtmlWriter.updateIndex(output, ns, job, empty);
            assertFalse(Files.exists(parent));
            Files.createDirectories(dir);
            Path summary = parent.resolve(ns + job.suffix + ".jsonl");
            Files.write(summary, new byte[]{42});
            StructureHtmlWriter.updateIndex(output, ns, job, empty);
            assertFalse(Files.exists(dir));
            assertTrue(Files.exists(summary));
            Files.createDirectories(dir.resolve("nested"));
            Files.write(index, "custom".getBytes(StandardCharsets.UTF_8));
            StructureHtmlWriter.updateIndex(output, ns, job, empty);
            assertEquals("custom", new String(Files.readAllBytes(index), StandardCharsets.UTF_8));
            assertTrue(Files.isDirectory(dir.resolve("nested")));
            StructureHtmlWriter.updateIndex(output, ns, job, Collections.singletonList(new String[]{"a.html", "test:a", "1"}));
            byte[] historical = Files.readAllBytes(index);
            StructureHtmlWriter.updateIndex(output, ns, job, empty);
            assertArrayEquals(historical, Files.readAllBytes(index));
        }
        StructureHtmlWriter.updateIndex(output, "..", StructureExportService.Job.STRUCTURE, empty);
        assertTrue(Files.isDirectory(output));
    }
}
