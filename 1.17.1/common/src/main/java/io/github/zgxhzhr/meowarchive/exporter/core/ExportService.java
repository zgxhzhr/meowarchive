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
import io.github.zgxhzhr.meowarchive.exporter.render.FluidAnimator;
import io.github.zgxhzhr.meowarchive.exporter.render.FluidIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import io.github.zgxhzhr.meowarchive.exporter.render.ItemAnimationRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.ItemIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.Registry;

import java.awt.image.BufferedImage;
import java.io.IOException;
import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
    private volatile boolean cancelRequested;
    private boolean cancelled;
    private boolean embedIcons;
    private boolean webpAnimated;
    private String effectNeutral;
    private ExportRequest request;
    private ClientPacketListener connection;
    private List<Target> targets = List.of();
    private int batchSize;
    private IconNames iconNames;
    private ItemVariantFilter variantFilter;
    private BatchIconStore iconStore;
    private int index;
    private final Map<String, String> failures = new LinkedHashMap<>();
    private final Map<String, String> noVisualTargets = new LinkedHashMap<>();
    private final Map<String, String> suspectTargets = new LinkedHashMap<>();
    private String error = "";
    private String currentLabel = "";
    private String lastResult = "";
    private long lastResultAt;
    private final Deque<String> log = new ArrayDeque<>();
    /** 逐条记录动图判定结果，导出结束写入 animated-report.txt 便于排查。 */
    private final List<String> animReport = new ArrayList<>();
    private Path output;
    private long startedAt;

    ExportService() {
    }

    public static ExportService get() {
        return INSTANCE;
    }

    public synchronized String start(ExportRequest req) {
        if (running) {
            return "已有导出任务在运行";
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return "请先进入一个世界";
        }
        List<Target> batch;
        if (req.mode == ExportMode.SINGLE_ICON) {
            if (req.singleTarget == null) {
                return "没有选择要导出的条目";
            }
            batch = List.of(req.singleTarget);
        } else {
            try {
                batch = req.namespaces.isEmpty() ? new ArrayList<>() : RegistryScanner.scan(req);
                if (req.kinds.contains(Target.Kind.ITEM) && !req.datapackNamespaces.isEmpty()) {
                    DatapackItemExport.appendTargets(batch, req.datapackNamespaces, DatapackItemExport.snapshot());
                }
                if (req.kinds.contains(Target.Kind.ITEM)
                        && (req.mode == ExportMode.FULL || req.mode == ExportMode.JSON_ONLY)) {
                    ItemTagIndex.populate(batch, mc.level.getTagManager().getOrEmpty(Registry.ITEM_REGISTRY));
                }
            } catch (Throwable t) {
                ExporterLog.LOG.error("扫描注册表失败", t);
                return "扫描失败：" + t.getMessage();
            }
        }
        String result = startBatch(req, batch, ExporterConfig.get());
        if (result == null) connection = mc.getConnection();
        return result;
    }

    /** 输入已完成合并的整批目标，固定本轮输出设置。 */
    String startBatch(ExportRequest req, List<Target> batch, ExporterConfig config) {
        if (running) {
            return "已有导出任务在运行";
        }
        if ((req.mode == ExportMode.ICONS_ONLY || req.mode == ExportMode.SINGLE_ICON)
                && !req.sizes.contains(32) && !req.sizes.contains(128)) {
            return "请至少选择一种图标尺寸";
        }
        if (batch.isEmpty()) {
            return "所选命名空间没有可导出的内容";
        }
        try {
            output = config.outputPath();
            Files.createDirectories(output);
        } catch (IOException | java.nio.file.InvalidPathException e) {
            return "无法创建输出目录：" + e.getMessage();
        }
        targets = batch;
        batchSize = batch.size();
        iconNames = new IconNames(batch);
        variantFilter = new ItemVariantFilter(batch, req);
        request = req;
        embedIcons = req.mode == ExportMode.JSON_ONLY || config.embedIcons;
        webpAnimated = config.webpAnimated();
        effectNeutral = config.effectNeutral;
        cancelled = false;
        cancelRequested = false;
        index = 0;
        failures.clear();
        noVisualTargets.clear();
        suspectTargets.clear();
        error = "";
        lastResult = "";
        startedAt = System.currentTimeMillis();
        currentLabel = "";
        log.clear();
        animReport.clear();
        iconStore = new BatchIconStore(output, 16 * 1024 * 1024);
        if (config.resume) {
            int reused;
            try {
                reused = resumeExisting(targets);
            } catch (java.io.UncheckedIOException e) {
                release();
                return "无法缓存续跑图标：" + e.getMessage();
            }
            if (reused > 0) {
                log.add("断点续跑：复用 " + reused + " 个条目的已有图标");
                JsonObject detail = new JsonObject();
                detail.addProperty("reusedTargets", reused);
                detail.addProperty("total", targets.size());
                AutoExport.event(output, "resume", detail);
            }
        }
        running = true;
        log.add("开始导出 " + targets.size() + " 条 → " + output);
        return null;
    }

    /** HUD 被隐藏时也能结束任务并还原捕获环境。 */
    public void tick() {
        // 维度切换沿用同一连接。断开或换世界后不要把旧任务带入新存档。
        if (running && (cancelRequested || connection != null && Minecraft.getInstance().getConnection() != connection)) {
            finishCancelled();
        }
    }

    private void finishCancelled() {
        cancelRequested = false;
        cancelled = true;
        fail("导出已中断（已完成 " + index + "/" + targets.size() + "）");
    }

    public boolean cancelled() {
        return cancelled;
    }

    public void onHudRender(PoseStack graphics) {
        if (!running || request == null || targetDone()) {
            return;
        }
        if (cancelRequested) {
            finishCancelled();
            return;
        }
        Target target = targets.get(index);
        currentLabel = displayName(target);
        // 实体图标走异步虚空生成渲染：还没出结果就跳过本帧，不推进下一条
        if (target.kind == Target.Kind.ENTITY
                && request.entityRenderMode == EntityRenderMode.CAPTURE) {
            EntityCapture.Backend cap = EntityCapture.get();
            if (cap != null && cap.isPending()) {
                return;
            }
        }
        try {
            for (int size : ALL_ICON_SIZES) {
                if (!request.needsIcon(size) || target.hasPng(size) || target.hasAnimation(size)) continue;
                if (target.kind == Target.Kind.FLUID) {
                    exportFluidSize(target, size);
                    continue;
                }
                BufferedImage image;
                if (target.kind == Target.Kind.ENTITY) {
                    EntityCapture.Backend cap = EntityCapture.get();
                    if (request.entityRenderMode == EntityRenderMode.OFFSCREEN || cap == null) {
                        image = EntityIconRenderer.render(target.entityType, size);
                    } else {
                        image = cap.poll(target.entityType, size);
                        if (image == null) {
                            if (!cap.isFailed(target.entityType)) {
                                // 虚空生成渲染还在进行：本帧什么都不写，下一帧再来
                                return;
                            }
                            image = EntityIconRenderer.render(target.entityType, size);
                        }
                    }
                } else if (target.kind == Target.Kind.ITEM) {
                    image = probeItem(target, size);
                    if (target.hasAnimation(size)) continue;
                    if (image == null) image = ItemIconRenderer.render(target.stack, size, request.itemRenderMode);
                } else {
                    image = switch (target.kind) {
                        case EFFECT -> EffectIconRenderer.render(target.id, size);
                        default -> null;
                    };
                }
                if (image != null && !ImageUtil.blank(image)) {
                    boolean written = writePng(target, size, image);
                    if (written && target.kind == Target.Kind.ITEM && !variantFilter.candidate(target)) {
                        cleanupIconFiles(target, size, false, "png");
                    }
                }
            }
            if (target.kind == Target.Kind.EFFECT && request.needsIcon(128)) {
                int expected = EffectIconRenderer.sourceColorCount(target.id);
                target.expectedColorCount = expected;
                int actual = target.largeColorCount();
                if (expected > 0 && actual != expected) {
                    target.suspect = true;
                    target.suspectReason = "sprite-upscale-blur";
                }
                if (target.suspect) {
                    suspectTargets.put(target.id.toString(), target.suspectReason);
                }
            }
            if (target.kind == Target.Kind.ENTITY) {
                int checkSize = request.needsIcon(128) ? 128 : 32;
                if (!target.hasPng(checkSize)) {
                    BufferedImage retry = EntityIconRenderer.render(target.entityType, checkSize);
                    if (retry != null && !ImageUtil.blank(retry)) {
                        writePng(target, checkSize, retry);
                    }
                }
                if (!target.hasPng(checkSize)) {
                    target.noVisual = true;
                    noVisualTargets.put(target.id.toString(), "离屏渲染为空");
                } else if (checkSize == 128) {
                    int colors = target.largeColorCount();
                    if (colors <= 2) {
                        target.suspect = true;
                        target.suspectReason = "flat-color";
                        suspectTargets.put(target.id.toString(), target.suspectReason);
                    }
                }
            }
            if (!target.hasIcon() && target.kind == Target.Kind.FLUID) {
                target.noVisual = true;
                noVisualTargets.put(target.id.toString(), "无桶物品且无静止贴图");
            }
            if (!target.hasIcon() && target.kind == Target.Kind.ITEM && !failures.containsKey(target.id.toString())) {
                failures.put(target.id.toString(), "渲染为空");
                log.add("渲染为空：" + target.id);
                ExporterLog.LOG.warn("渲染为空：{}", target.id);
            }
        } catch (java.io.UncheckedIOException e) {
            fail("写图标缓存失败：" + e.getMessage());
            return;
        } catch (OutOfMemoryError oom) {
            fail("渲染内存不足，已停止导出：" + target.id + " (" + oom.getMessage() + ")");
            return;
        } catch (Throwable t) {
            recordTargetError(target, "render", t);
        }
        finalizeTarget(target);
    }

    private void finalizeTarget(Target target) {
        try {
            if (!variantFilter.accept(target)) {
                target.forgetStoredIcons();
            } else if (variantFilter.candidate(target)) {
                // 比较完所有请求尺寸再写文件，避免同图候选留下多余的 PNG 或动图。
                for (int size : ALL_ICON_SIZES) {
                    if (!request.writesIcon(size)) continue;
                    byte[] icon = target.iconBytes(size);
                    boolean animated = target.hasAnimation(size);
                    String ext = animated ? ImageUtil.animatedFormatName(icon) : "png";
                    ExportFiles.writeBytes(iconFile(target, size, ext), icon);
                    cleanupIconFiles(target, size, animated, ext);
                }
            }
        } catch (java.io.UncheckedIOException ex) {
            fail("读取变体图标失败：" + ex.getMessage());
            return;
        } catch (IOException ex) {
            recordTargetError(target, "write_variant", ex);
        }
        index++;
        if (request.mode == ExportMode.ICONS_ONLY) target.forgetStoredIcons();
        if (targetDone()) {
            String message;
            if (request.mode == ExportMode.SINGLE_ICON) {
                message = (!target.hasAnimation(128) && !target.hasAnimation(32) ? "单个图标导出完成（PNG）" : "单个图标导出完成（动图）");
            } else if (request.mode == ExportMode.ICONS_ONLY) {
                message = "图标导出完成";
            } else if (request.mode == ExportMode.JSON_ONLY) {
                message = "仅 JSON 导出完成";
            } else {
                message = "导出完成";
            }
            try {
                finish(message);
            } catch (Throwable t) {
                fail("导出收尾失败：" + t);
            }
        }
    }

    /** 单个条目异常只记失败并写 target_error，不中断整个导出。 */
    private void recordTargetError(Target target, String phase, Throwable t) {
        String id = target.id.toString();
        String reason = phase + "：" + t;
        failures.putIfAbsent(id, reason);
        log.add("条目失败 " + id + "：" + reason);
        ExporterLog.LOG.warn("条目导出失败: {} ({})", id, phase, t);
        JsonObject detail = new JsonObject();
        detail.addProperty("kind", target.kind.name().toLowerCase(Locale.ROOT));
        detail.addProperty("namespace", target.namespace());
        detail.addProperty("id", id);
        detail.addProperty("phase", phase);
        detail.addProperty("error", t.toString());
        AutoExport.event(output, "target_error", detail);
    }

    /** 断点续跑：从 outputDir 读回已有图标，缺失的尺寸仍会重新渲染。 */
    private int resumeExisting(List<Target> targets) {
        int reused = 0;
        for (Target target : targets) {
            if (target.kind == Target.Kind.FLUID || variantFilter.compares(target) || target.itemSource == Target.ItemSource.DATAPACK
                    || iconNames.ambiguous(target)) {
                // 流体、临时编号和旧版同名文件无法确定原图归属。
                continue;
            }
            boolean any = false;
            for (int size : ALL_ICON_SIZES) {
                if (!request.needsIcon(size)) continue;
                byte[] animated = target.kind == Target.Kind.ITEM ? readAnimatedBytes(target, size) : null;
                if (animated != null) {
                    target.rememberAnimation(size, iconStore.keep(animated));
                    any = true;
                    continue;
                }
                if (reusePng(target, size)) any = true;
            }
            if (any) {
                reused++;
            }
        }
        return reused;
    }

    private boolean reusePng(Target target, int size) {
        Path file = iconFile(target, size, "png");
        if (!Files.isRegularFile(file)) return false;
        try {
            byte[] bytes = Files.readAllBytes(file);
            if (bytes.length < 24 || java.nio.ByteBuffer.wrap(bytes).getLong() != 0x89504E470D0A1A0AL) return false;
            BufferedImage image = ImageIO.read(new java.io.ByteArrayInputStream(bytes));
            if (image == null || image.getWidth() != size || image.getHeight() != size || ImageUtil.blank(image)) {
                return false;
            }
            target.rememberPng(size, image, iconStore.keep(bytes));
            return true;
        } catch (IOException e) {
            ExporterLog.LOG.warn("读取缓存图标失败: {}", file, e);
            return false;
        }
    }

    private byte[] readBytes(Target target, int size, String ext) {
        Path file = iconFile(target, size, ext);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            return IconCache.matches(bytes, ext, size) ? bytes : null;
        } catch (IOException e) {
            ExporterLog.LOG.warn("读取缓存文件失败: {}", file, e);
            return null;
        }
    }

    private Path iconFile(Target target, int size, String ext) {
        return output.resolve(target.namespace()).resolve("icons")
                .resolve(iconNames.base(target) + "_" + size + "." + ext);
    }

    private boolean targetDone() {
        return running && index >= targets.size();
    }

    private BatchIconStore.Bytes retainGenerated(byte[] bytes) {
        // 仅导图时当前条目完成后即可释放，无需写入临时文件。
        if (request.mode == ExportMode.ICONS_ONLY || request.mode == ExportMode.SINGLE_ICON) {
            return () -> bytes;
        }
        return iconStore.keep(bytes);
    }

    private boolean writePng(Target target, int size, BufferedImage image) {
        byte[] bytes = ImageUtil.png(image);
        target.rememberPng(size, image, retainGenerated(bytes));
        if (variantFilter.candidate(target) || !request.writesIcon(size)) {
            return true;
        }
        try {
            Path file = iconFile(target, size, "png");
            ExportFiles.writeBytes(file, bytes);
            return true;
        } catch (IOException e) {
            recordTargetError(target, "write_png", e);
            return false;
        }
    }

    /** 动画成功时保存编码结果，静态物品返回探测帧，异常时由调用方回退。 */
    private BufferedImage probeItem(Target target, int size) {
        StringBuilder reason = new StringBuilder();
        try {
            // 立体方块物品同样逐帧尝试：渲染路径与静态 PNG 完全一致，
            // 贴图不变时会被判定为静态物品并回退静态图，不额外增加产出。
            var probe = ItemAnimationRenderer.probe(
                    target.stack, size, request.itemRenderMode, reason);
            animReport.add(target.id + " @" + size + " -> " + reason);
            var icon = probe.animation();
            if (icon == null) return probe.still();
            byte[] animated = ImageUtil.animated(icon.frames, icon.delaysMillis,
                    webpAnimated);
            if (variantFilter.candidate(target) || writeAnimated(target, size, animated)) {
                target.rememberAnimation(size, retainGenerated(animated));
                if (!variantFilter.candidate(target)) cleanupIconFiles(target, size, true, ImageUtil.animatedFormatName(animated));
                log.add("动图 " + target.id + " @" + size + "：" + icon.frames.size() + " 帧");
                return null;
            }
        } catch (java.io.UncheckedIOException | OutOfMemoryError fatal) {
            throw fatal;
        } catch (Throwable t) {
            animReport.add(target.id + " @" + size + " -> 异常：" + t);
            recordTargetError(target, "animated", t);
            ExporterLog.LOG.warn("动图导出失败: {}", target.id, t);
        }
        return null;
    }

    /** 流体统一策略：有动画时只输出动图，无动画时只输出静态 PNG，不再额外生成 _still 文件。 */
    private boolean exportFluidSize(Target target, int size) {
        if (target.hasPng(size) || target.hasAnimation(size)) {
            return false;
        }
        try {
            AnimatedIconRenderer.AnimatedIcon icon = FluidAnimator.render(target, size);
            if (icon != null) {
                byte[] animated = ImageUtil.animated(icon.frames, icon.delaysMillis,
                        webpAnimated);
                if (writeAnimated(target, size, animated)) {
                    target.rememberAnimation(size, retainGenerated(animated));
                    target.fluidIconSource = "texture";
                    cleanupIconFiles(target, size, true, ImageUtil.animatedFormatName(animated));
                    log.add("动图 " + target.id + " @" + size + "：" + icon.frames.size() + " 帧");
                    return true;
                }
            }
        } catch (java.io.UncheckedIOException | OutOfMemoryError fatal) {
            throw fatal;
        } catch (Throwable t) {
            recordTargetError(target, "fluid_animated", t);
            ExporterLog.LOG.warn("流体动图导出失败: {}", target.id, t);
        }
        try {
            BufferedImage flat = FluidIconRenderer.renderFlat(target, size);
            if (flat == null || ImageUtil.blank(flat)) {
                target.fluidIconSource = "";
                return false;
            }
            target.fluidIconSource = target.fluidStillIconSource;
            boolean written = writePng(target, size, flat);
            if (written) {
                cleanupIconFiles(target, size, false, "png");
                log.add("静态流体图标 " + target.id + " @" + size);
            }
            return written;
        } catch (java.io.UncheckedIOException | OutOfMemoryError fatal) {
            throw fatal;
        } catch (Throwable t) {
            recordTargetError(target, "fluid_static", t);
            ExporterLog.LOG.warn("流体静态图标导出失败: {}", target.id, t);
            return false;
        }
    }

    /** 每个图标只保留一种形态：有动图则删同尺寸静态图与旧 _still，否则删同尺寸动图与旧 _still。 */
    private void cleanupIconFiles(Target target, int size, boolean animated, String ext) {
        if (request == null || !request.writesIcon(size)) {
            return;
        }
        Path dir = output.resolve(target.namespace()).resolve("icons");
        String base = iconNames.base(target);
        for (String candidate : new String[]{"png", "webp", "gif"}) {
            if (animated && candidate.equalsIgnoreCase(ext)) {
                continue;
            }
            if (!animated && "png".equals(candidate)) {
                continue;
            }
            try {
                Files.deleteIfExists(dir.resolve(base + "_" + size + "." + candidate));
            } catch (IOException ignored) {
            }
        }
        if (!iconNames.canCleanStill(target)) return;
        for (String oldExt : new String[]{"png", "webp", "gif"}) {
            try {
                Files.deleteIfExists(dir.resolve(base + "_still_" + size + "." + oldExt));
            } catch (IOException ignored) {
            }
        }
    }

    private boolean writeAnimated(Target target, int size, byte[] animated) {
        if (!request.writesIcon(size)) {
            return true;
        }
        try {
            Path file = iconFile(target, size, ImageUtil.animatedFormatName(animated));
            ExportFiles.writeBytes(file, animated);
            return true;
        } catch (IOException e) {
            recordTargetError(target, "write_animated", e);
            return false;
        }
    }

    /** 断点续跑读取动图：格式随配置切换，两种扩展名都试一次。 */
    private byte[] readAnimatedBytes(Target target, int size) {
        String preferred = webpAnimated
                ? ExporterConfig.FORMAT_WEBP : ExporterConfig.FORMAT_GIF;
        String fallback = ExporterConfig.FORMAT_WEBP.equals(preferred)
                ? ExporterConfig.FORMAT_GIF : ExporterConfig.FORMAT_WEBP;
        byte[] bytes = readBytes(target, size, preferred);
        return bytes != null ? bytes : readBytes(target, size, fallback);
    }

    private void finish(String message) {
        try {
            targets = variantFilter.retained(targets);
            index = batchSize = targets.size();
            if (request.mode == ExportMode.FULL || request.mode == ExportMode.JSON_ONLY) {
                ArchiveWriter.write(output, targets, embedIcons, effectNeutral);
                PreviewWriter.write(output, targets, effectNeutral);
            }
            writeFailureReport();
            writeAnimatedReport();
            writeStatus("DONE", message);
            int processed = Math.max(0, Math.min(index, targets.size()));
            int success = Math.max(0, processed - failures.size() - noVisualTargets.size());
            lastResult = message + " · 成功 " + success + "，失败 " + failures.size()
                    + (noVisualTargets.isEmpty() ? "" : "，无可见模型 " + noVisualTargets.size())
                    + (suspectTargets.isEmpty() ? "" : "，可疑 " + suspectTargets.size());
            if (!failures.isEmpty()) {
                lastResult += "（" + sampleIds(failures)
                        + (failures.size() > 3 ? "，见 failures.txt" : "") + "）";
            }
            lastResultAt = System.currentTimeMillis();
            log.add(lastResult);
        } catch (IOException e) {
            fail("写 JSON 失败：" + e.getMessage());
            return;
        }
        release();
    }

    private void release() {
        try {
            resetCaptureBackend();
        } finally {
            running = false;
            request = null;
            connection = null;
            // 保留进度和诊断信息，结束后不再让单例持有整批贴图和动画。
            for (Target target : targets) target.forgetStoredIcons();
            if (iconStore != null) {
                try {
                    iconStore.close();
                } catch (IOException e) {
                    ExporterLog.LOG.warn("清理图标缓存失败", e);
                }
                iconStore = null;
            }
            targets = List.of();
            iconNames = null;
            variantFilter = null;
            animReport.clear();
        }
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
        lastResult = cancelled ? message : "失败：" + message;
        lastResultAt = System.currentTimeMillis();
        try {
            writeStatus("FAILED", message);
        } catch (IOException ignored) {
        } finally {
            release();
        }
        log.add(lastResult);
    }

    private void writeStatus(String state, String message) throws IOException {
        JsonObject o = new JsonObject();
        o.addProperty("state", state);
        o.addProperty("message", message);
        o.addProperty("total", targets.size());
        o.addProperty("processed", index);
        o.addProperty("cancelled", cancelled);
        JsonArray merged = new JsonArray();
        for (Target target : targets) {
            if (target.itemSource == Target.ItemSource.BOTH) {
                merged.add(target.id.toString());
            }
        }
        o.add("mergedDatapackItems", merged);
        o.addProperty("failed", failures.size());
        o.addProperty("failures", failures.size());
        o.addProperty("noVisual", noVisualTargets.size());
        o.addProperty("suspect", suspectTargets.size());
        o.add("failedEntries", entriesArray(failures));
        o.add("noVisualEntries", entriesArray(noVisualTargets));
        o.add("suspectEntries", entriesArray(suspectTargets));
        o.addProperty("failureReport", "failures.txt");
        o.addProperty("output", output.toString());
        o.addProperty("startedAt", Instant.ofEpochMilli(startedAt).toString());
        o.addProperty("updatedAt", Instant.now().toString());
        io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.stamp(o);
        ExportFiles.writeText(output.resolve("status.json"), writer -> GSON.toJson(o, writer));
    }

    /** 每个条目一行：注册名 \t 原因；分失败 / 无可见模型 / 可疑三段。 */
    private void writeFailureReport() throws IOException {
        if (failures.isEmpty() && noVisualTargets.isEmpty() && suspectTargets.isEmpty()) {
            Files.deleteIfExists(output.resolve("failures.txt"));
            return;
        }
        StringBuilder sb = new StringBuilder();
        appendSection(sb, "失败", failures);
        appendSection(sb, "无可见模型", noVisualTargets);
        appendSection(sb, "可疑", suspectTargets);
        ExportFiles.writeText(output.resolve("failures.txt"), writer -> writer.append(sb));
    }

    /** 动图判定明细：每条一行，写明成功帧数或放弃原因，便于用户侧排查。 */
    private void writeAnimatedReport() throws IOException {
        if (animReport.isEmpty()) {
            Files.deleteIfExists(output.resolve("animated-report.txt"));
            return;
        }
        ExportFiles.writeText(output.resolve("animated-report.txt"), writer -> {
            for (String line : animReport) {
                writer.write(line);
                writer.write('\n');
            }
        });
    }

    private static void appendSection(StringBuilder sb, String title, Map<String, String> entries) {
        if (entries.isEmpty()) {
            return;
        }
        sb.append("# ").append(title).append('\n');
        entries.forEach((id, reason) -> sb.append(id).append('\t').append(reason).append('\n'));
        sb.append('\n');
    }

    private static JsonArray entriesArray(Map<String, String> entries) {
        JsonArray array = new JsonArray();
        entries.forEach((id, reason) -> {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", id);
            entry.addProperty("reason", reason);
            array.add(entry);
        });
        return array;
    }

    private static String sampleIds(Map<String, String> entries) {
        List<String> ids = new ArrayList<>(entries.keySet());
        int shown = Math.min(3, ids.size());
        String sample = String.join("、", ids.subList(0, shown));
        return ids.size() > shown ? sample + " 等" : sample;
    }

    private static String displayName(Target target) {
        String name = !target.nameZh.isEmpty() ? target.nameZh : target.nameEn;
        return name.isEmpty() ? target.id.toString() : name;
    }

    public boolean isRunning() {
        return running;
    }

    /** 请求中断当前导出：下一帧收尾（写状态、还原玩家与环境）。 */
    public void cancel() {
        if (running) {
            cancelRequested = true;
        }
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

    public long lastResultAt() {
        return lastResultAt;
    }

    /** 0..1 总体进度；配方导出期间由配方阶段提供（含动画采集耗时）。 */
    public double progressFraction() {
        if (io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.active()) {
            return io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.progressFraction();
        }
        return total() <= 0 ? 0.0 : Math.min(1.0, done() / (double) total());
    }

    public int done() {
        // 配方导出期间用配方阶段自己的计数，否则进度条一直是物品导出的旧值
        if (io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.active()) {
            return io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.processed();
        }
        return index;
    }

    public int total() {
        if (io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.active()) {
            return io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport.total();
        }
        return batchSize;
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

    public String latestLog() {
        return log.peekLast();
    }

    public List<String> recentLog() {
        return new ArrayList<>(log);
    }
}
