package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 无人值守导出的启动前预检：Java、loader、必需前置模组、内存和输出目录。
 * 失败时写 preflight_failed 事件，由 AutoExport 决定是否以退出码 4 结束。
 * 预检只能发现进程启动之后的问题；JVM 层面的硬崩溃仍需外部 supervisor 兜底。
 */
final class Preflight {
    /** 当前版本运行所需的最低 Java 主版本；1.12.2 需要 Java 8。 */
    private static final int MIN_JAVA = 8;
    /** 本版本只有 Forge 加载器。 */
    private static final String LOADER = "forge";

    private Preflight() {
    }

    static boolean run(String namespace, String world, boolean exitWhenDone,
                       String expectedLoader, String[] requiredMods, int minMemoryMb) {
        List<String> problems = new ArrayList<>();
        int javaMajor = javaMajor();
        String loader = LOADER;
        long maxMemoryMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
        Path outputDir = ExporterConfig.get().outputPath();

        if (javaMajor < MIN_JAVA) {
            problems.add("Java " + javaMajor + " < " + MIN_JAVA);
        }
        if (!expectedLoader.isEmpty() && !expectedLoader.equalsIgnoreCase(loader)) {
            problems.add("loader=" + loader + "，期望 " + expectedLoader);
        }
        List<String> loadedMods = ClientPlatform.loadedModIds();
        for (String required : requiredMods) {
            if (required.isEmpty()) {
                continue;
            }
            boolean found = false;
            for (String id : loadedMods) {
                if (id.equalsIgnoreCase(required)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                problems.add("缺少前置模组 " + required);
            }
        }
        if (minMemoryMb > 0 && maxMemoryMb < minMemoryMb) {
            problems.add("最大堆 " + maxMemoryMb + "MB < " + minMemoryMb + "MB");
        }
        try {
            Files.createDirectories(outputDir);
            if (!Files.isWritable(outputDir)) {
                problems.add("输出目录不可写 " + outputDir);
            }
        } catch (Exception e) {
            problems.add("输出目录不可用 " + outputDir + "：" + e);
        }

        JsonObject detail = new JsonObject();
        detail.addProperty("namespace", namespace);
        detail.addProperty("world", world);
        detail.addProperty("java", javaMajor);
        detail.addProperty("loader", loader);
        detail.addProperty("memoryMb", maxMemoryMb);
        detail.addProperty("outputDir", outputDir.toString());
        if (problems.isEmpty()) {
            AutoExport.event("preflight", detail);
            return true;
        }
        JsonArray list = new JsonArray();
        for (String problem : problems) {
            list.add(new com.google.gson.JsonPrimitive(problem));
        }
        detail.add("problems", list);
        AutoExport.event("preflight_failed", detail);
        ExporterLog.LOG.error("启动前预检失败：{}", String.join("；", problems));
        if (!exitWhenDone) {
            ExporterLog.LOG.warn("exitWhenDone=false，保留客户端并停用自动导出");
        }
        return false;
    }

    /** Java 8 没有 Runtime.version()，用 java.specification.version 兼容全部版本。 */
    private static int javaMajor() {
        String spec = System.getProperty("java.specification.version", "");
        try {
            if (spec.startsWith("1.")) {
                return Integer.parseInt(spec.substring(2));
            }
            int dot = spec.indexOf('.');
            return Integer.parseInt(dot < 0 ? spec : spec.substring(0, dot));
        } catch (Exception e) {
            return 0;
        }
    }
}
