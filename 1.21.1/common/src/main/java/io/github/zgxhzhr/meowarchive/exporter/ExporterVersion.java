package io.github.zgxhzhr.meowarchive.exporter;

import com.google.gson.JsonObject;

import java.io.InputStream;
import java.util.Properties;

/** 导出器版本信息：写入导出的 JSON，用于判定产物是哪个版本导出的。 */
public final class ExporterVersion {
    /** 自动读取构建时生成的版本资源，与 gradle.properties 的 version 保持一致。 */
    public static final String VERSION = resolveVersion();
    public static final String FIELD = "exporterVersion";

    private ExporterVersion() {
    }

    private static String resolveVersion() {
        try (InputStream in = ExporterVersion.class.getResourceAsStream("/meowarchive-version.properties")) {
            if (in != null) {
                Properties properties = new Properties();
                properties.load(in);
                String version = properties.getProperty("version");
                if (version != null && !version.trim().isEmpty() && !version.contains("${")) {
                    return version.trim();
                }
            }
        } catch (Exception ignored) {
            // 资源缺失或损坏时继续尝试构建清单。
        }
        try {
            Package pkg = ExporterVersion.class.getPackage();
            String version = pkg == null ? null : pkg.getImplementationVersion();
            if (version != null && !version.trim().isEmpty()) {
                return version.trim();
            }
        } catch (RuntimeException ignored) {
            // 部分加载器不提供实现版本。
        }
        return "dev";
    }

    /** 给导出的 JSON 对象加上导出器版本字段。 */
    public static JsonObject stamp(JsonObject json) {
        if (json != null) {
            json.addProperty(FIELD, VERSION);
        }
        return json;
    }
}
