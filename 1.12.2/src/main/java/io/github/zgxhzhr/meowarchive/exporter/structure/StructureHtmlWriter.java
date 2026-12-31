package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.core.ExportFiles;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.LinkOption;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;

/**
 * 结构预览页写出：html / json 共用同一份数据（结构模型 + 内联图集）。
 * 数据、图集、脚本全部内联，双击即可打开离线把玩。
 */
public final class StructureHtmlWriter {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static String previewTemplate;
    private static String indexTemplate;

    private StructureHtmlWriter() {
    }

    public static void write(Path html, Path jsonFile, StructureModelBuilder.Result result) throws IOException {
        String atlas = dataUrl(result.atlas);
        // 图集直接内联进 JSON，这样单独一份 json 就自带贴图
        result.json.addProperty("atlasImage", atlas);
        result.json.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
        String dataJson = GSON.toJson(result.json);
        // 数据量较大时改成“二进制容器 + raw DEFLATE + base64”，页面内置解码器同步还原成同一对象
        String packed = StructureHtmlPacker.pack(result.json);
        String embedded = packed != null && packed.length() < dataJson.length() ? packed : dataJson;
        // 内联进 <script> 时把 </ 拆开，避免字符串里出现 </script 提前结束脚本
        String htmlText = previewTemplate().replace("__DATA__", embedded.replace("</", "<\\/"));
        ExportFiles.writeText(html, writer -> writer.write(htmlText));
        if (jsonFile != null) {
            ExportFiles.writeText(jsonFile, writer -> new GsonBuilder().disableHtmlEscaping()
                    .setPrettyPrinting().create().toJson(result.json, writer));
        }
    }

    /** 命名空间下的索引页。条目为 {文件名, 显示名, 尺寸说明}。 */
    public static void writeIndex(Path file, String namespace, String label,
                                  List<String[]> entries) throws IOException {
        if (entries.isEmpty()) return;
        String html = indexHtml(namespace, label, entries);
        ExportFiles.writeText(file, writer -> writer.write(html));
    }

    static void updateIndex(Path output, String namespace, StructureExportService.Job job,
                            List<String[]> entries) throws IOException {
        if (!namespace.matches("[a-z0-9_.-]+") || namespace.equals(".") || namespace.equals("..")) {
            if (entries.isEmpty()) return;
            throw new IOException("非法命名空间");
        }
        Path parent = output.resolve(namespace);
        Path dir = parent.resolve(job.folder);
        Path file = dir.resolve("index.html");
        if (!entries.isEmpty()) {
            writeIndex(file, namespace, job.label, entries);
            return;
        }
        if (!Files.isDirectory(output, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] empty = indexHtml(namespace, job.label, entries).getBytes(StandardCharsets.UTF_8);
                if (Files.size(file) == empty.length && Arrays.equals(Files.readAllBytes(file), empty)) {
                    Files.deleteIfExists(file);
                }
            }
            removeEmptyDirectory(dir);
        }
        removeEmptyDirectory(parent);
    }

    private static void removeEmptyDirectory(Path dir) throws IOException {
        try {
            Files.deleteIfExists(dir);
        } catch (DirectoryNotEmptyException ignored) {
            // 保留非空目录。
        }
    }

    static String indexHtml(String namespace, String label, List<String[]> entries) throws IOException {
        StringBuilder rows = new StringBuilder();
        for (String[] entry : entries) {
            rows.append("<a class=\"card\" href=\"").append(entry[0]).append("\">")
                    .append("<b>").append(escape(entry[1])).append("</b>")
                    .append("<span>").append(escape(entry[2])).append("</span>")
                    .append("</a>\n");
        }
        return indexTemplate()
                .replace("__NS__", escape(namespace))
                .replace("__LABEL__", escape(label))
                .replace("__COUNT__", String.valueOf(entries.size()))
                .replace("__ROWS__", rows.toString());
    }

    private static String previewTemplate() throws IOException {
        if (previewTemplate == null) {
            previewTemplate = readResource("assets/meowarchive/structure-preview.html");
        }
        return previewTemplate;
    }

    private static String indexTemplate() throws IOException {
        if (indexTemplate == null) {
            indexTemplate = readResource("assets/meowarchive/structure-index.html");
        }
        return indexTemplate;
    }

    private static String readResource(String path) throws IOException {
        InputStream in = StructureHtmlWriter.class.getClassLoader().getResourceAsStream(path);
        if (in == null) {
            throw new IOException("缺少预览模板资源：" + path);
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    private static String dataUrl(BufferedImage image) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (IOException e) {
            return "";
        }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
