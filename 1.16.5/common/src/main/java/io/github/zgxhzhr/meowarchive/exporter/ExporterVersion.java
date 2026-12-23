package io.github.zgxhzhr.meowarchive.exporter;

import com.google.gson.JsonObject;

/** 导出器版本信息：写入导出的 JSON，用于判定产物是哪个版本导出的。 */
public final class ExporterVersion {
    /** 与 gradle.properties 中的 version 保持一致。 */
    public static final String VERSION = "2.2.0";
    public static final String FIELD = "exporterVersion";

    private ExporterVersion() {
    }

    /** 给导出的 JSON 对象加上导出器版本字段。 */
    public static JsonObject stamp(JsonObject json) {
        if (json != null) {
            json.addProperty(FIELD, VERSION);
        }
        return json;
    }
}
