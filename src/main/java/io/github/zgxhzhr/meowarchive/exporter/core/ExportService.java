package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.render.AnimatedIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.EffectIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.FluidCubeAnimator;
import io.github.zgxhzhr.meowarchive.exporter.render.FluidIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import io.github.zgxhzhr.meowarchive.exporter.render.ItemIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import net.minecraft.client.Minecraft;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导出编排：扫描 → 每帧渲染一个目标 → 落 PNG → 写导出 JSON。
 * 所有方法都在客户端主线程调用；渲染只在 HUD 阶段执行。
 */
public final class ExportService {
    private static final ExportService INSTANCE = new ExportService();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /** JSON 固定输出两种尺寸的图标字段，尺寸勾选只决定是否落地图片文件。 */
    private static final int[] ALL_ICON_SIZES = {32, 128};

    private boolean running;
    private ExportRequest request;
    private List<Target> targets = new ArrayList<>();
    private int index;
    private final Map<String, String> failures = new LinkedHashMap<>();
    private final Map<String, String> noVisualTargets = new LinkedHashMap<>();
    private final Map<String, String> suspectTargets = new LinkedHashMap<>();
    private String error = "";
    private String currentLabel = "";
    private String lastResult = "";
    private final Deque<String> log = new ArrayDeque<>();
    private Path output;
    private long startedAt;
    private volatile boolean cancelRequested;

    private ExportService() {
    }

    public static ExportService get() {
        return INSTANCE;
    }

    public synchronized String start(ExportRequest req) {
        if (running) {
            return "已有导出任务在运行";
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) {
            return "请先进入一个世界";
        }
        if (req.mode == ExportMode.SINGLE_ICON) {
            if (req.singleTarget == null) {
                return "没有选择要导出的条目";
            }
            targets = Collections.singletonList(req.singleTarget);
        } else {
            try {
                targets = RegistryScanner.scan(req);
            } catch (Throwable t) {
                ExporterLog.LOG.error("扫描注册表失败", t);
                return "扫描失败：" + t.getMessage();
            }
        }
        if (targets.isEmpty()) {
            return "所选命名空间没有可导出的内容";
        }
        request = req;
        running = true;
        cancelRequested = false;
        index = 0;
        failures.clear();
        noVisualTargets.clear();
        suspectTargets.clear();
        error = "";
        lastResult = "";
        startedAt = System.currentTimeMillis();
        output = ExporterConfig.get().outputPath();
        log.clear();
        try {
            Files.createDirectories(output);
        } catch (IOException e) {
            running = false;
            return "无法创建输出目录：" + e.getMessage();
        }
        log.add("开始导出 " + targets.size() + " 条 → " + output);
        return null;
    }

    public void onHudRender() {
        if (!running || request == null) {
            return;
        }
        // 取消优先于 targetDone / 虚空 pending：等待实体同步时也必须能中断
        if (cancelRequested) {
            cancelRequested = false;
            finish("导出已中断（已完成 " + index + "/" + targets.size() + "）");
            return;
        }
        if (targetDone()) {
            return;
        }
        Target target = targets.get(index);
        currentLabel = displayName(target);
        // 虚空拍照是异步的：还没出结果就跳过本帧，不推进下一条
        if (target.kind == Target.Kind.ENTITY
                && request.entityRenderMode == EntityRenderMode.VOID) {
            EntityCapture.Backend cap = EntityCapture.get();
            if (cap != null && cap.isPending()) {
                return;
            }
        }
        boolean any = false;
        int baseSize = 128;
        BufferedImage base = null;
        if (target.kind != Target.Kind.EFFECT && target.kind != Target.Kind.FLUID) {
            // 只在最大尺寸上离屏渲染一次，其余尺寸由它缩放而来：同一目标在多个尺寸之间
            // 连续离屏渲染时，上一尺寸的几何体会串进下一张纹理（表现为图标角落的缩小副本）。
            base = target.icons.get(baseSize);
            if (base == null) {
                if (target.kind == Target.Kind.ENTITY
                        && request.entityRenderMode == EntityRenderMode.VOID) {
                    EntityCapture.Backend cap = EntityCapture.get();
                    if (cap != null) {
                        base = cap.poll(target.entityClass, baseSize);
                        if (base == null) {
                            if (!cap.isFailed(target.entityClass)) {
                                // 虚空拍照还在进行：本帧什么都不写，下一帧再来
                                return;
                            }
                            base = EntityIconRenderer.render(target.entityClass, baseSize);
                        }
                    } else {
                        base = EntityIconRenderer.render(target.entityClass, baseSize);
                    }
                } else {
                    // OFFSCREEN 分支绝不触碰虚空拍照后端，只走离屏渲染
                    base = target.kind == Target.Kind.ITEM
                            ? ItemIconRenderer.render(target.stack, baseSize, request.itemRenderMode)
                            : EntityIconRenderer.render(target.entityClass, baseSize);
                }
                if (base != null && !ImageUtil.blank(base)) {
                    target.icons.put(baseSize, base);
                    writePng(target, baseSize, base);
                    any = true;
                } else {
                    base = null;
                }
            }
        }
        for (int size : ALL_ICON_SIZES) {
            if (target.kind == Target.Kind.ITEM) {
                // 平面动画物品额外导出 GIF，静态 PNG 仍保留作兜底
                exportAnimated(target, size);
            }
            if (target.icons.containsKey(size)) {
                continue;
            }
            BufferedImage image;
            if (target.kind == Target.Kind.FLUID) {
                // 平面图（静止贴图/桶）保留一份，主图标用立体方块
                BufferedImage flat = FluidIconRenderer.renderFlat(target, size);
                if (flat != null) {
                    target.stillIcons.put(size, flat);
                    writePng(target, size, flat, "_still");
                }
                image = FluidIconRenderer.renderCube(target, size);
                if (image != null) {
                    target.fluidIconSource = "cube";
                } else {
                    image = flat;
                    target.fluidIconSource = flat == null ? "" : target.fluidStillIconSource;
                }
                if ("cube".equals(target.fluidIconSource)) {
                    // 动画流体的立体图标同样额外导出 GIF
                    exportFluidAnimated(target, size);
                }
                if (size == 32 && "texture".equals(target.fluidStillIconSource)) {
                    // 小图标用的单面静止贴图也导出 GIF
                    exportFluidStillAnimated(target, size);
                }
            } else if (base != null) {
                image = ImageUtil.fit(base, size);
            } else if (target.kind == Target.Kind.EFFECT) {
                image = EffectIconRenderer.render(target.effect, size);
            } else {
                continue;
            }
            if (image != null && !ImageUtil.blank(image)) {
                target.icons.put(size, image);
                writePng(target, size, image, "");
                any = true;
            }
        }
        if (target.kind == Target.Kind.EFFECT) {
            int expected = EffectIconRenderer.sourceColorCount(target.effect);
            target.expectedColorCount = expected;
            int actual = target.icons.containsKey(128) ? ImageUtil.colorCount(target.icons.get(128)) : 0;
            if (expected > 0 && actual != expected) {
                target.suspect = true;
                target.suspectReason = "sprite-upscale-blur";
            }
            if (target.suspect) {
                suspectTargets.put(target.uid(), target.suspectReason);
            }
        }
        if (target.kind == Target.Kind.ENTITY) {
            if (!target.icons.containsKey(128)) {
                BufferedImage retry = EntityIconRenderer.render(target.entityClass, 128);
                if (retry != null && !ImageUtil.blank(retry)) {
                    target.icons.put(128, retry);
                    writePng(target, 128, retry);
                    any = true;
                }
            }
            if (!target.icons.containsKey(128)) {
                target.noVisual = true;
                noVisualTargets.put(target.uid(), "离屏渲染为空");
            } else {
                int colors = ImageUtil.colorCount(target.icons.get(128));
                if (colors <= 2) {
                    target.suspect = true;
                    target.suspectReason = "flat-color";
                    suspectTargets.put(target.uid(), target.suspectReason);
                }
            }
        }
        if (!any && target.kind == Target.Kind.FLUID) {
            target.noVisual = true;
            noVisualTargets.put(target.uid(), "无桶物品且无静止贴图");
        }
        if (!any && target.kind == Target.Kind.ITEM) {
            failures.put(target.uid(), "渲染为空");
            log.add("渲染为空：" + target.uid());
            ExporterLog.LOG.warn("渲染为空：{}", target.uid());
        }
        index++;
        if (targetDone()) {
            String message;
            if (request.mode == ExportMode.SINGLE_ICON) {
                message = "单个图标导出完成（仅写入 PNG）";
            } else if (request.mode == ExportMode.ICONS_ONLY) {
                message = "图标导出完成";
            } else if (request.mode == ExportMode.JSON_ONLY) {
                message = "仅 JSON 导出完成";
            } else {
                message = "导出完成";
            }
            finish(message);
        }
    }

    private boolean targetDone() {
        return running && index >= targets.size();
    }

    private boolean writePng(Target target, int size, BufferedImage image) {
        return writePng(target, size, image, "");
    }

    private boolean writePng(Target target, int size, BufferedImage image, String extraSuffix) {

        if (request.mode == ExportMode.JSON_ONLY) {
            return true;
        }
        // 尺寸勾选只控制文件是否落地，图标仍会渲染供 JSON 内嵌。
        if (!request.sizes.contains(size)) {
            return true;
        }
        try {
            Path dir = output.resolve(target.namespace()).resolve("icons");
            Files.createDirectories(dir);
            // 元数据子类型要带后缀，否则同注册名的变体会互相覆盖图标
            String suffix = target.kind == Target.Kind.ITEM && target.stack.getItemDamage() != 0
                    ? "_" + target.stack.getItemDamage()
                    : "";
            suffix += extraSuffix;
            Path file = dir.resolve(fileBase(target) + suffix + "_" + size + ".png");
            Files.write(file, ImageUtil.png(image));
            return true;
        } catch (IOException e) {
            failures.putIfAbsent(target.uid(), "写图失败：" + e.getMessage());
            log.add("写图失败：" + target.uid() + "：" + e.getMessage());
            return false;
        }
    }

    /** 平面动画物品：合成 GIF 落盘并缓存字节，供 JSON / 预览页直接内嵌。 */
    private void exportAnimated(Target target, int size) {
        if (!ExporterConfig.get().animatedIcons) {
            return;
        }
        try {
            AnimatedIconRenderer.AnimatedIcon icon = AnimatedIconRenderer.render(target.stack, size);
            if (icon == null) {
                return;
            }
            byte[] gif = ImageUtil.gif(icon.frames, icon.delaysMillis);
            if (writeGif(target, size, gif)) {
                target.animatedGifs.put(size, gif);
                log.add("动图 " + target.uid() + " @" + size + "：" + icon.frames.size() + " 帧");
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("GIF 导出失败: " + target.uid(), t);
        }
    }

    /** 动画流体：逐帧合成 still + flowing 的立体图标并写 GIF。 */
    private void exportFluidAnimated(Target target, int size) {
        if (!ExporterConfig.get().animatedIcons) {
            return;
        }
        try {
            AnimatedIconRenderer.AnimatedIcon icon = FluidCubeAnimator.render(target, size);
            if (icon == null) {
                return;
            }
            byte[] gif = ImageUtil.gif(icon.frames, icon.delaysMillis);
            if (writeGif(target, size, gif, "")) {
                target.animatedGifs.put(size, gif);
                log.add("动图 " + target.uid() + " @" + size + "：" + icon.frames.size() + " 帧");
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("流体 GIF 导出失败: " + target.uid(), t);
        }
    }

    /** 动画流体单面静止贴图：只取静止贴图逐帧合成 GIF，供小图标内嵌。 */
    private void exportFluidStillAnimated(Target target, int size) {
        if (!ExporterConfig.get().animatedIcons) {
            return;
        }
        try {
            AnimatedIconRenderer.AnimatedIcon icon = FluidCubeAnimator.renderFlat(target, size);
            if (icon == null) {
                return;
            }
            byte[] gif = ImageUtil.gif(icon.frames, icon.delaysMillis);
            if (writeGif(target, size, gif, "_still")) {
                target.stillAnimatedGifs.put(size, gif);
                log.add("动图 " + target.uid() + " @still" + size + "：" + icon.frames.size() + " 帧");
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("流体静止 GIF 导出失败: " + target.uid(), t);
        }
    }

    private boolean writeGif(Target target, int size, byte[] gif) {
        return writeGif(target, size, gif, "");
    }

    private boolean writeGif(Target target, int size, byte[] gif, String extraSuffix) {

        if (request.mode == ExportMode.JSON_ONLY) {
            return true;
        }
        // 与 PNG 一致：尺寸勾选只控制 GIF 文件是否落地。
        if (!request.sizes.contains(size)) {
            return true;
        }
        try {
            Path dir = output.resolve(target.namespace()).resolve("icons");
            Files.createDirectories(dir);
            String suffix = target.stack == null || target.stack.getItemDamage() == 0
                    ? ""
                    : "_" + target.stack.getItemDamage();
            suffix += extraSuffix;
            Files.write(dir.resolve(fileBase(target) + suffix + "_" + size + ".gif"), gif);
            return true;
        } catch (IOException e) {
            failures.putIfAbsent(target.uid(), "写 GIF 失败：" + e.getMessage());
            log.add("写 GIF 失败：" + target.uid() + "：" + e.getMessage());
            return false;
        }
    }

    private void finish(String message) {
        // 先还原现场（玩家/虚空场景）再写盘，取消时能立刻让玩家回到原世界
        resetCaptureBackend();
        try {
            if (request.mode == ExportMode.FULL || request.mode == ExportMode.JSON_ONLY) {
                ArchiveWriter.write(output, targets, true, ExporterConfig.get().effectNeutral);
                PreviewWriter.write(output, targets);
            }
            writeFailureReport();
            writeStatus("DONE", message);
            int success = Math.max(0, targets.size() - failures.size() - noVisualTargets.size());
            lastResult = message + " · 成功 " + success + "，失败 " + failures.size()
                    + (noVisualTargets.isEmpty() ? "" : "，无可见模型 " + noVisualTargets.size())
                    + (suspectTargets.isEmpty() ? "" : "，可疑 " + suspectTargets.size());
            if (!failures.isEmpty()) {
                lastResult += "（" + sampleIds(failures)
                        + (failures.size() > 3 ? "，见 failures.txt" : "") + "）";
            }
            log.add(lastResult);
        } catch (IOException e) {
            fail("写 JSON 失败：" + e.getMessage());
            return;
        }
        running = false;
        request = null;
    }

    /** 导出收尾：让捕获后端还原玩家、清掉临时实体。 */
    private static void resetCaptureBackend() {
        EntityCapture.Backend cap = EntityCapture.get();
        if (cap != null) {
            cap.reset();
        }
    }

    private void fail(String message) {
        error = message;
        lastResult = "失败：" + message;
        try {
            writeStatus("FAILED", message);
        } catch (IOException ignored) {
        }
        log.add("失败：" + message);
        resetCaptureBackend();
        running = false;
        request = null;
    }

    /** 请求中断当前导出（下一次 HUD 阶段生效）。 */
    public void requestCancel() {
        cancelRequested = true;
        // 有自动导出配置时，导出结束后它可能再次启动，这里一并停掉
        AutoExport.cancel();
    }

    private void writeStatus(String state, String message) throws IOException {
        JsonObject o = new JsonObject();
        o.addProperty("state", state);
        o.addProperty("message", message);
        o.addProperty("total", targets.size());
        o.addProperty("failed", failures.size());
        o.addProperty("noVisual", noVisualTargets.size());
        o.addProperty("suspect", suspectTargets.size());
        o.add("failedEntries", entriesArray(failures));
        o.add("noVisualEntries", entriesArray(noVisualTargets));
        o.add("suspectEntries", entriesArray(suspectTargets));
        o.addProperty("failureReport", "failures.txt");
        o.addProperty("output", output.toString());
        o.addProperty("startedAt", Instant.ofEpochMilli(startedAt).toString());
        o.addProperty("updatedAt", Instant.now().toString());
        Files.write(output.resolve("status.json"), GSON.toJson(o).getBytes(StandardCharsets.UTF_8));
    }

    /** 每个条目一行：注册名 \t 原因；分失败 / 无可见模型 / 可疑三段。 */
    private void writeFailureReport() throws IOException {
        if (failures.isEmpty() && noVisualTargets.isEmpty() && suspectTargets.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        appendSection(sb, "失败", failures);
        appendSection(sb, "无可见模型", noVisualTargets);
        appendSection(sb, "可疑", suspectTargets);
        Files.write(output.resolve("failures.txt"), sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void appendSection(StringBuilder sb, String title, Map<String, String> entries) {
        if (entries.isEmpty()) {
            return;
        }
        sb.append("# ").append(title).append('\n');
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            sb.append(entry.getKey()).append('\t').append(entry.getValue()).append('\n');
        }
        sb.append('\n');
    }

    private static JsonArray entriesArray(Map<String, String> entries) {
        JsonArray array = new JsonArray();
        for (Map.Entry<String, String> e : entries.entrySet()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", e.getKey());
            entry.addProperty("reason", e.getValue());
            array.add(entry);
        }
        return array;
    }

    private static String sampleIds(Map<String, String> entries) {
        List<String> ids = new ArrayList<>(entries.keySet());
        int shown = Math.min(3, ids.size());
        StringBuilder sample = new StringBuilder();
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                sample.append("、");
            }
            sample.append(ids.get(i));
        }
        return ids.size() > shown ? sample + " 等" : sample.toString();
    }

    private static String displayName(Target target) {
        String name = !target.nameZh.isEmpty() ? target.nameZh : target.nameEn;
        return name.isEmpty() ? target.id.toString() : name;
    }

    public boolean isRunning() {
        return running;
    }

    public String error() {
        return error;
    }

    public String currentLabel() {
        return currentLabel;
    }

    /** 最近一次导出的结果摘要（成功/失败条数），供界面在空闲时展示。 */
    public String lastResult() {
        return lastResult;
    }

    public int done() {
        return index;
    }

    public int total() {
        return targets.size();
    }

    public int failed() {
        return failures.size();
    }

    public int noVisual() {
        return noVisualTargets.size();
    }

    public int suspect() {
        return suspectTargets.size();
    }

    public Path output() {
        return output;
    }

    public List<String> recentLog() {
        return new ArrayList<>(log);
    }

    /** 注册名可能带子目录（如 dust/brick_dust），落盘前统一压平成安全文件名。 */
    private static String fileBase(Target target) {
        return target.path().replace('/', '_');
    }
}
