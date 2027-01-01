package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportFiles;
import io.github.zgxhzhr.meowarchive.exporter.ExporterVersion;

import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.LinkOption;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;

/**
 * 生成单文件结构预览页：three.js 不参与，直接用 WebGL2 实例化绘制，
 * 数据、图集、脚本全部内联，双击即可打开离线把玩。
 */
public final class StructureHtmlWriter {
    private static final Gson PRETTY =
            new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private StructureHtmlWriter() {
    }

    public static void write(Path html, Path jsonFile, StructureModelBuilder.Result result) throws IOException {
        writePacked(html, jsonFile, result);
    }

    /** JSONL 与 HTML 共用同一份载荷。独立 JSON 的 UV 调整在压缩后进行。 */
    static String writePacked(Path html, Path jsonFile, StructureModelBuilder.Result result) throws IOException {
        String blobText = StructureHtmlPacker.pack(result.json, result.atlas);
        // 静态资源只读取一次，按原文内联。只有模型和图集进入压缩数据段。
        com.google.gson.JsonObject sky = result.json.getAsJsonObject("sky");
        boolean aurora = sky != null && sky.has("profile") && sky.getAsJsonObject("profile").has("aurora");
        Page page = page(result.json.has("motion") || aurora);
        ExportFiles.writeText(html, writer -> {
            writer.write(page.beforeData());
            writer.write(blobText);
            writer.write(page.afterData());
        });
        if (jsonFile != null) {
            // 单独落盘的 JSON 仍保留可读的 data URL 图集，方便调试
            StructureUv.insetEdges(result.json, result.atlas.getWidth(), result.atlas.getHeight());
            String atlas = dataUrl(result.atlas);
            result.json.addProperty("atlasImage", atlas);
            ExporterVersion.stamp(result.json);
            ExportFiles.writeText(jsonFile, writer -> PRETTY.toJson(result.json, writer));
        }
        return blobText;
    }

    private static final class Page {
        final String beforeData;
        final String afterData;

        Page(String beforeData, String afterData) {
            this.beforeData = beforeData;
            this.afterData = afterData;
        }
        String beforeData() { return beforeData; }
        String afterData() { return afterData; }
    }

    private static Page cachedPage;
    private static Page motionPage;

    private static synchronized Page page(boolean motion) throws IOException {
        Page page = motion ? motionPage : cachedPage;
        if (page == null) {
            String template = resource("preview.html")
                    .replace("{{STYLE}}", resource("preview.css"))
                    .replace("{{CODEC}}", resource("codec.js"))
                    .replace("{{VIEWER}}", (motion ? resource("motion.js") + "\n" : "") + resource("viewer.js"));
            String marker = "{{DATA}}";
            int index = template.indexOf(marker);
            if (index < 0 || index != template.lastIndexOf(marker)) {
                throw new IOException("结构预览模板需要一个 " + marker + " 数据占位符");
            }
            page = new Page(template.substring(0, index), template.substring(index + marker.length()));
            if (motion) motionPage = page;
            else cachedPage = page;
        }
        return page;
    }

    private static String resource(String name) throws IOException {
        String path = "/meowarchive/structure/" + name;
        try (java.io.InputStream stream = StructureHtmlWriter.class.getResourceAsStream(path)) {
            if (stream == null) {
                throw new IOException("缺少结构预览资源 " + path);
            }
            return new String(com.google.common.io.ByteStreams.toByteArray(stream), StandardCharsets.UTF_8);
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
        return INDEX_TEMPLATE
                .replace("__NS__", escape(namespace))
                .replace("__LABEL__", escape(label))
                .replace("__COUNT__", String.valueOf(entries.size()))
                .replace("__ROWS__", rows.toString());
    }

    private static String dataUrl(java.awt.image.BufferedImage image) {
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

    private static final String INDEX_TEMPLATE = "<!DOCTYPE html>\n" +
            "<html lang=\"zh-CN\">\n" +
            "<head>\n" +
            "<meta charset=\"utf-8\">\n" +
            "<title>__NS__ · __LABEL__预览</title>\n" +
            "<style>\n" +
            "  body { margin: 0; background: #14181d; color: #dfe6ee;\n" +
            "         font-family: \"Microsoft YaHei\", system-ui, sans-serif; padding: 32px; }\n" +
            "  h1 { font-size: 20px; font-weight: 600; margin: 0 0 6px; }\n" +
            "  p.hint { color: #78828d; font-size: 13px; margin: 0 0 22px; }\n" +
            "  .grid { display: grid; gap: 10px;\n" +
            "          grid-template-columns: repeat(auto-fill, minmax(220px, 1fr)); }\n" +
            "  .card { display: flex; flex-direction: column; gap: 4px; padding: 12px 14px;\n" +
            "          border: 1px solid #2a323b; border-radius: 8px; background: #1b2128;\n" +
            "          color: inherit; text-decoration: none; }\n" +
            "  .card:hover { border-color: #4a90d9; background: #212a33; }\n" +
            "  .card b { font-size: 14px; font-weight: 600; }\n" +
            "  .card span { font-size: 12px; color: #78828d; }\n" +
            "</style>\n" +
            "</head>\n" +
            "<body>\n" +
            "<h1>__NS__ · __LABEL__预览</h1>\n" +
            "<p class=\"hint\">共 __COUNT__ 个__LABEL__，点击进入可旋转的 3D 预览。</p>\n" +
            "<div class=\"grid\">\n" +
            "__ROWS__\n" +
            "</div>\n" +
            "</body>\n" +
            "</html>\n";
}
