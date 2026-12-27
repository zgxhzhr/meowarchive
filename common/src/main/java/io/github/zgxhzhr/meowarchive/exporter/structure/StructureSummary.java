package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportFiles;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 逐条写入同目录临时文件，任务结束且关闭成功后才替换上一次的汇总。 */
final class StructureSummary implements AutoCloseable {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final Path target;
    private Path temporary;
    private BufferedWriter writer;

    StructureSummary(Path target) {
        this.target = target;
    }

    static void addPayload(JsonObject line, boolean structure, String payload) {
        String key = structure ? "structure" : "data";
        if (payload == null) {
            // 失败记录保留原有空对象，不标为可解压数据。
            line.add(key, new JsonObject());
            return;
        }
        line.addProperty("encoding", "meowarchive-v1");
        line.addProperty(key, payload);
    }

    void append(JsonObject line) throws IOException {
        if (writer == null) {
            Files.createDirectories(target.getParent());
            temporary = Files.createTempFile(target.getParent(), ".summary-", ".tmp");
            writer = Files.newBufferedWriter(temporary);
        }
        GSON.toJson(line, writer);
        writer.write('\n');
    }

    void commit() throws IOException {
        if (writer == null) {
            return;
        }
        writer.close();
        writer = null;
        ExportFiles.replace(temporary, target);
        temporary = null;
    }

    @Override
    public void close() throws IOException {
        try {
            if (writer != null) {
                writer.close();
            }
        } finally {
            if (temporary != null) {
                Files.deleteIfExists(temporary);
            }
        }
    }
}
