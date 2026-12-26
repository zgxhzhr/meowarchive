package io.github.zgxhzhr.meowarchive.exporter.core;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 一批图标的编码结果，供 JSON 和 HTML 分别按条读取。只在超出内存预算时创建一个临时文件。 */
final class BatchIconStore implements AutoCloseable {
    interface Bytes {
        byte[] read();
    }

    private final Path directory;
    private int remaining;
    private Path file;
    private RandomAccessFile spool;

    BatchIconStore(Path directory, int budget) {
        this.directory = directory;
        this.remaining = budget;
    }

    Bytes keep(byte[] data) {
        if (data.length <= remaining) {
            remaining -= data.length;
            return () -> data;
        }
        try {
            if (spool == null) {
                file = Files.createTempFile(directory, ".meow-icons-", ".tmp");
                spool = new RandomAccessFile(file.toFile(), "rw");
            }
            long offset = spool.length();
            spool.seek(offset);
            spool.write(data);
            int length = data.length;
            // 闭包只引用位置和长度，不能捕获原字节数组。
            return () -> read(offset, length);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private byte[] read(long offset, int length) {
        byte[] data = new byte[length];
        try {
            spool.seek(offset);
            spool.readFully(data);
            return data;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() throws IOException {
        try {
            if (spool != null) spool.close();
        } finally {
            if (file != null) Files.deleteIfExists(file);
        }
    }
}
