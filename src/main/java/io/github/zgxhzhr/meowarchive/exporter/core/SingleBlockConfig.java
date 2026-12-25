package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockRenderOptions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 单方块预览界面自己的配置，与实体/批量导出分开存放。
 */
public final class SingleBlockConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static SingleBlockConfig instance;

    public BlockRenderOptions options = new BlockRenderOptions();
    public List<Integer> sizes = new ArrayList<>(Arrays.asList(128));

    public static SingleBlockConfig get() {
        if (instance == null) {
            load();
        }
        return instance;
    }

    public static void load() {
        Path path = configPath();
        SingleBlockConfig cfg = new SingleBlockConfig();
        if (Files.isRegularFile(path)) {
            try {
                String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                SingleBlockConfig read = GSON.fromJson(text, SingleBlockConfig.class);
                if (read != null) {
                    cfg = read;
                }
            } catch (Exception e) {
                ExporterLog.LOG.warn("读取单方块配置失败，使用默认值: {}", e.toString());
            }
        }
        if (cfg.options == null) {
            cfg.options = new BlockRenderOptions();
        }
        if (cfg.sizes == null || cfg.sizes.isEmpty()) {
            cfg.sizes = new ArrayList<>(Arrays.asList(128));
        }
        instance = cfg;
        save();
    }

    public static void save() {
        try {
            Path path = configPath();
            Files.createDirectories(path.getParent());
            Files.write(path, GSON.toJson(get()).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            ExporterLog.LOG.warn("保存单方块配置失败: {}", e.toString());
        }
    }

    private static Path configPath() {
        return ClientPlatform.configDir().resolve("meowarchive-single-block.json");
    }
}
