package io.github.zgxhzhr.meowarchive.exporter.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.EntityRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class ExporterConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static ExporterConfig instance;

    public String outputDir = "meowarchive-export";
    public List<String> targets = new ArrayList<>(Arrays.asList("items", "blocks", "entities", "effects"));
    public List<Integer> sizes = new ArrayList<>(Arrays.asList(32, 128));
    public String effectNeutral = "BUFF";
    public boolean embedIcons = true;
    /** 是否额外输出合并文件 &lt;ns&gt;_all.json。默认关闭：预览页直接由内存数据生成，不依赖该文件。 */
    public boolean animatedIcons = true;
    /** 物品 / 方块图标亮度倍数（读回后对 RGB 做乘法），默认 1.0 不改变。 */
    public float iconBrightness = 1.0F;
    /** 实体图标渲染方式："capture"（虚空拍照，默认）或 "offscreen"（离屏渲染）。 */
    public String entityRenderMode = "capture";
    /** 物品图标渲染方式："vanilla"（原版渲染，默认）或 "offscreen"（离屏自绘）。 */
    public String itemRenderMode = "vanilla";
    /** 是否启用虚空实体拍照（真实召唤实体）；关闭后实体图标全部走离屏渲染。 */
    public boolean voidCapture = true;
    /** 虚空拍照位置策略：false = 速度优先（固定位置），true = 质量优先（每次换槽位）。 */
    public boolean voidCaptureQuality = false;
    /** 断点续跑：复用 outputDir 中已有的 PNG/GIF，只补缺失尺寸。 */
    public boolean resume = false;

    public static ExporterConfig get() {
        if (instance == null) {
            load();
        }
        return instance;
    }

    public static void load() {
        Path path = configPath();
        ExporterConfig cfg = new ExporterConfig();
        if (Files.isRegularFile(path)) {
            try {
                String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                ExporterConfig read = GSON.fromJson(text, ExporterConfig.class);
                if (read != null) {
                    cfg = read;
                }
            } catch (Exception e) {
                ExporterLog.LOG.warn("读取配置失败，使用默认值: {}", e.toString());
            }
        }
        if (cfg.targets == null || cfg.targets.isEmpty()) {
            cfg.targets = new ArrayList<>(Arrays.asList("items", "blocks", "entities", "effects"));
        }
        if (cfg.sizes == null || cfg.sizes.isEmpty()) {
            cfg.sizes = new ArrayList<>(Arrays.asList(32, 128));
        }
        if (cfg.iconBrightness <= 0.0F) {
            cfg.iconBrightness = 1.0F;
        }
        cfg.iconBrightness = Math.max(0.5F, Math.min(3.0F, cfg.iconBrightness));
        cfg.entityRenderMode = EntityRenderMode.byId(cfg.entityRenderMode).id;
        cfg.itemRenderMode = ItemRenderMode.byId(cfg.itemRenderMode).id;
        instance = cfg;
        save();
    }

    public static void save() {
        try {
            Path path = configPath();
            Files.createDirectories(path.getParent());
            Files.write(path, GSON.toJson(get()).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            ExporterLog.LOG.warn("保存配置失败: {}", e.toString());
        }
    }

    public Path outputPath() {
        Path p = Paths.get(outputDir);
        if (p.isAbsolute()) {
            return p;
        }
        return Services.PLATFORM.gameDir().resolve(outputDir);
    }

    private static Path configPath() {
        return Services.PLATFORM.configDir().resolve("meowarchive.json");
    }
}
