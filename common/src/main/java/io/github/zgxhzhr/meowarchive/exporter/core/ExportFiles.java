package io.github.zgxhzhr.meowarchive.exporter.core;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 先在目标目录写完并关闭文件，成功后再替换上一份产物。 */
public final class ExportFiles {
    private ExportFiles() {
    }

    @FunctionalInterface
    public interface TextContent {
        void write(BufferedWriter writer) throws IOException;
    }

    @FunctionalInterface
    private interface Output {
        void write(Path temporary) throws IOException;
    }

    public static long writeText(Path target, TextContent content) throws IOException {
        return publish(target, temporary -> {
            try (BufferedWriter writer = Files.newBufferedWriter(temporary)) {
                content.write(writer);
            }
        });
    }

    public static void writeBytes(Path target, byte[] bytes) throws IOException {
        publish(target, temporary -> Files.write(temporary, bytes));
    }

    private static long publish(Path target, Output output) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, ".export-", ".tmp");
        try {
            output.write(temporary);
            long bytes = Files.size(temporary);
            replace(temporary, target);
            return bytes;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static void replace(Path temporary, Path target) throws IOException {
        try {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
