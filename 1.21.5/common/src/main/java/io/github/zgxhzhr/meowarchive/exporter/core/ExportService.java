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
import net.minecraft.client.gui.GuiGraphics;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import javax.imageio.ImageIO;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.HashSet;
import java.util.function.Consumer;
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
    private boolean capturing;
    private long captureGen;
    private int captureFrames;
    private int captureSize;
    private final Set<String> retried = new HashSet<>();
    /** 已确认渲染为空的「条目#尺寸」，避免同一尺寸无限重试。 */
    private final Set<String> skippedSizes = new HashSet<>();
    private ExportRequest request;
    private List<Target> targets = new ArrayList<>();
    private int batchSize;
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
    private BatchIconStore iconStore;
    private Path output;
    private long startedAt;
    private boolean cancelled;
    private boolean embedIcons;
    private boolean webpAnimated;
    private String effectNeutral = "BUFF";
    /** 本批次所有种类共享 icons 目录时的名称冲突分配。 */
    private IconNames iconNames = new IconNames(List.of());
    private ItemVariantFilter variantFilter;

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
            } catch (Throwable t) {
                ExporterLog.LOG.error("扫描注册表失败", t);
                return "扫描失败：" + t.getMessage();
            }
        }
        return startBatch(req, batch, ExporterConfig.get());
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
        batchSize = targets.size();
        iconNames = new IconNames(batch);
        variantFilter = new ItemVariantFilter(batch, req);
        request = req;
        embedIcons = req.mode == ExportMode.JSON_ONLY || config.embedIcons;
        webpAnimated = config.webpAnimated();
        effectNeutral = config.effectNeutral;
        running = true;
        cancelled = false;
        cancelRequested = false;
        index = 0;
        failures.clear();
        retried.clear();
        skippedSizes.clear();
        noVisualTargets.clear();
        suspectTargets.clear();
        error = "";
        lastResult = "";
        currentLabel = "";
        startedAt = System.currentTimeMillis();
        log.clear();
        animReport.clear();
        iconStore = new BatchIconStore(output, 16 * 1024 * 1024);
        if (config.resume) {
            int reused;
            try {
                reused = resumeExisting(targets);
            } catch (UncheckedIOException e) {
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
        log.add("开始导出 " + targets.size() + " 条 → " + output);
        return null;
    }

    /**
     * 用调用方给出的 Target 列表直接开始导出（数据包物品等无法通过注册表扫描得到的条目）。
     *
     * @param explicit 已经构建好的条目
     * @param namespace 输出目录使用的命名空间
     */
    public synchronized String startWithTargets(java.util.List<Target> explicit, String namespace) {
        if (running) {
            return "已有导出任务在运行";
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return "请先进入一个世界";
        }
        ExportRequest req = new ExportRequest(ExportMode.FULL);
        req.namespaces.add(namespace);
        req.kinds.add(Target.Kind.ITEM);
        req.sizes.add(32);
        req.sizes.add(128);
        return startBatch(req, new ArrayList<>(explicit), ExporterConfig.get());
    }

    public void tick() {
        if (running && cancelRequested) {
            finishCancelled();
        }
    }

    private void finishCancelled() {
        cancelRequested = false;
        cancelled = true;
        capturing = false;
        captureGen++;
        ItemAnimationRenderer.cancel();
        fail("导出已中断（已完成 " + index + "/" + targets.size() + "）");
    }

    public boolean cancelled() {
        return cancelled;
    }

    public void onHudRender(GuiGraphics graphics) {
        if (!running || request == null || targetDone()) {
            return;
        }
        try {
            onHudRenderFrame(graphics);
        } catch (OutOfMemoryError oom) {
            Target target = index < targets.size() ? targets.get(index) : null;
            fail("渲染内存不足，已停止导出：" + (target == null ? currentLabel : target.id)
                    + " (" + oom.getMessage() + ")");
        } catch (UncheckedIOException e) {
            fail("写图标缓存失败：" + e.getMessage());
        }
    }

    private void onHudRenderFrame(GuiGraphics graphics) {
        if (cancelRequested) {
            finishCancelled();
            return;
        }
        if (capturing) {
            // 回读回调依赖后续帧提交命令；窗口最小化等情况下可能永远等不到，超时后放弃该尺寸
            int limit = ItemAnimationRenderer.isRunning() ? 2400 : 600;
            if (++captureFrames > limit) {
                ExporterLog.LOG.warn("捕获超时，放弃 {} size={}", currentLabel, captureSize);
                captureGen++;
                capturing = false;
                ItemAnimationRenderer.cancel();
                advanceSafely(targets.get(index));
            }
            return;
        }
        Target target = targets.get(index);
        currentLabel = displayName(target);
        int pendingSize = -1;
        for (int size : ALL_ICON_SIZES) {
            if (!request.needsIcon(size) || skippedSizes.contains(target.id + "#" + size)) {
                continue;
            }
            if (target.hasPng(size) || target.hasAnimation(size)) {
                continue;
            }
            pendingSize = size;
            break;
        }
        if (pendingSize < 0) {
            advanceSafely(target);
            return;
        }
        final int size = pendingSize;
        if (target.kind == Target.Kind.FLUID) {
            if (!exportFluidSize(target, size)) {
                skippedSizes.add(target.id + "#" + size);
            }
            return;
        }
        final long gen = ++captureGen;
        captureSize = size;
        captureFrames = 0;
        capturing = true;
        Consumer<BufferedImage> done = image -> {
            try {
                if (gen != captureGen) {
                    return;
                }
                if (image != null && !ImageUtil.blank(image)) {
                    writePng(target, size, image);
                    if (target.kind == Target.Kind.ITEM && !variantFilter.candidate(target)) {
                        cleanupIconFiles(target, size, false, "png");
                    }
                } else {
                    skippedSizes.add(target.id + "#" + size);
                }
                capturing = false;
            } catch (OutOfMemoryError oom) {
                captureGen++;
                capturing = false;
                fail("渲染内存不足，已停止导出：" + target.id + " (" + oom.getMessage() + ")");
            } catch (UncheckedIOException e) {
                captureGen++;
                capturing = false;
                fail("写图标缓存失败：" + e.getMessage());
            } catch (Throwable t) {
                captureGen++;
                capturing = false;
                ItemAnimationRenderer.cancel();
                recordTargetError(target, "capture", t);
                finalizeTarget(target);
            }
        };
        try {
            if (target.kind == Target.Kind.ITEM) {
                // 有动图的物品只出动图，不再生成静态图；动图导出失败时才回退静态图标
                startItemAnimation(target, size, gen, () ->
                        ItemIconRenderer.renderAsync(target.stack, size, request.itemRenderMode, done));
            } else {
                renderTarget(target, size, done);
            }
        } catch (OutOfMemoryError oom) {
            captureGen++;
            capturing = false;
            fail("渲染内存不足，已停止导出：" + target.id + " (" + oom.getMessage() + ")");
        } catch (UncheckedIOException e) {
            captureGen++;
            capturing = false;
            fail("写图标缓存失败：" + e.getMessage());
        } catch (Throwable t) {
            captureGen++;
            capturing = false;
            recordTargetError(target, "render", t);
            finalizeTarget(target);
        }
    }

    private void renderTarget(Target target, int size, Consumer<BufferedImage> done) {
        switch (target.kind) {
            case ENTITY -> {
                EntityCapture.Backend cap = EntityCapture.get();
                if (request.entityRenderMode == EntityRenderMode.OFFSCREEN || cap == null) {
                    EntityIconRenderer.renderAsync(target.entityType, size, done);
                } else {
                    BufferedImage image = cap.poll(target.entityType, size);
                    if (image != null) {
                        done.accept(image);
                    } else if (cap.isFailed(target.entityType)) {
                        // 虚空生成渲染判定失败：回退离屏渲染
                        EntityIconRenderer.renderAsync(target.entityType, size, done);
                    } else {
                        // 还在拍照：本帧跳过，下一帧继续轮询；不推进捕获帧计数
                        capturing = false;
                    }
                }
            }
            case EFFECT -> done.accept(EffectIconRenderer.render(target.id, size));
            case FLUID -> done.accept(null);
        }
    }

    private void advanceSafely(Target target) {
        try {
            advance(target);
        } catch (OutOfMemoryError oom) {
            fail("渲染内存不足，已停止导出：" + target.id + " (" + oom.getMessage() + ")");
        } catch (UncheckedIOException e) {
            fail("写图标缓存失败：" + e.getMessage());
        } catch (Throwable t) {
            recordTargetError(target, "advance", t);
            finalizeTarget(target);
        }
    }

    /** 一个条目的所有尺寸都处理完：做校验、必要时重试，然后进入下一个条目。 */
    private void advance(Target target) {
        if (target.kind == Target.Kind.ENTITY) {
            int checkSize = request.needsIcon(128) ? 128 : 32;
            if (!target.hasPng(checkSize) && retried.add(target.id.toString())) {
                capturing = true;
                EntityIconRenderer.renderAsync(target.entityType, checkSize, retry -> {
                    try {
                        capturing = false;
                        if (retry != null && !ImageUtil.blank(retry)) {
                            writePng(target, checkSize, retry);
                        }
                    } catch (OutOfMemoryError oom) {
                        fail("渲染内存不足，已停止导出：" + target.id + " (" + oom.getMessage() + ")");
                        return;
                    } catch (UncheckedIOException e) {
                        fail("写图标缓存失败：" + e.getMessage());
                        return;
                    } catch (Throwable t) {
                        recordTargetError(target, "retry", t);
                    }
                    finalizeTarget(target);
                });
                return;
            }
        }
        finalizeTarget(target);
    }

    private void finalizeTarget(Target target) {
        boolean accepted = true;
        try {
            accepted = variantFilter.accept(target);
        } catch (RuntimeException t) {
            // 单个条目判定异常只记失败，不中断整批导出；无法判定的搜索候选直接放弃。
            recordTargetError(target, "variant", t);
            accepted = !variantFilter.candidate(target);
        }
        try {
            if (!accepted) {
                target.forgetStoredIcons();
            } else if (variantFilter.candidate(target)) {
                // 比较完所有请求尺寸再写文件，避免同图候选留下多余的 PNG 或动图。
                for (int size : ALL_ICON_SIZES) {
                    if (!request.writesIcon(size)) continue;
                    byte[] icon = target.iconBytes(size);
                    boolean animated = target.hasAnimation(size);
                    String ext = animated ? ImageUtil.animatedFormatName(icon) : "png";
                    ExportFiles.writeBytes(iconFile(target, size, "", ext), icon);
                    cleanupIconFiles(target, size, animated, ext);
                }
            }
        } catch (UncheckedIOException ex) {
            fail("读取变体图标失败：" + ex.getMessage());
            return;
        } catch (IOException ex) {
            recordTargetError(target, "write_variant", ex);
        }
        if (accepted) {
            try {
                finalizeTargetDetails(target);
            } catch (Throwable t) {
                recordTargetError(target, "finalize", t);
            }
        }
        index++;
        if (request.mode == ExportMode.ICONS_ONLY) {
            target.forgetStoredIcons();
        }
        if (targetDone()) {
            String message;
            if (request.mode == ExportMode.SINGLE_ICON) {
                message = (!target.hasAnimation(128) && !target.hasAnimation(32)
                        ? "单个图标导出完成（PNG）" : "单个图标导出完成（动图）");
            } else if (request.mode == ExportMode.ICONS_ONLY) {
                message = "图标导出完成";
            } else if (request.mode == ExportMode.JSON_ONLY) {
                message = "仅 JSON 导出完成";
            } else {
                message = "导出完成";
            }
            try {
                finish(message);
            } catch (UncheckedIOException e) {
                fail("写图标缓存失败：" + e.getMessage());
            } catch (Throwable t) {
                fail("导出收尾失败：" + t);
            }
        }
    }

    private void finalizeTargetDetails(Target target) {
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
        if (!target.hasIcon()
                && target.kind == Target.Kind.ITEM
                && !failures.containsKey(target.id.toString())) {
            failures.put(target.id.toString(), "渲染为空");
            log.add("渲染为空：" + target.id);
            ExporterLog.LOG.warn("渲染为空：{}", target.id);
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
        AutoExport.event("target_error", detail);
    }

    private boolean targetDone() {
        return running && index >= targets.size();
    }

    /** 断点续跑：从 outputDir 读回已有图标，缺失的尺寸仍会重新渲染。 */
    private int resumeExisting(List<Target> targets) {
        int reused = 0;
        for (Target target : targets) {
            if (target.kind == Target.Kind.FLUID || variantFilter.compares(target)
                    || target.itemSource == Target.ItemSource.DATAPACK
                    || iconNames.ambiguous(target)) {
                // 流体每次重新生成；数据包独有条目和图标重名条目不复用旧文件
                continue;
            }
            boolean any = false;
            for (int size : ALL_ICON_SIZES) {
                if (!request.needsIcon(size)) {
                    continue;
                }
                byte[] animated = readAnimatedBytes(target, size, "");
                if (animated != null) {
                    target.rememberAnimation(size, iconStore.keep(animated));
                    cleanupIconFiles(target, size, true, ImageUtil.animatedFormatName(animated));
                    any = true;
                    continue;
                }
                if (reusePng(target, size, "")) {
                    cleanupIconFiles(target, size, false, "png");
                    any = true;
                }
            }
            if (any) {
                reused++;
            }
        }
        return reused;
    }

    private boolean reusePng(Target target, int size, String suffix) {
        Path file = iconFile(target, size, suffix, "png");
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            if (bytes.length < 24 || java.nio.ByteBuffer.wrap(bytes).getLong() != 0x89504E470D0A1A0AL) {
                return false;
            }
            BufferedImage image = ImageIO.read(new java.io.ByteArrayInputStream(bytes));
            if (image == null || ImageUtil.blank(image)
                    || image.getWidth() != size || image.getHeight() != size) {
                return false;
            }
            target.rememberPng(size, image, iconStore.keep(bytes));
            return true;
        } catch (IOException e) {
            ExporterLog.LOG.warn("读取缓存图标失败: {}", file, e);
            return false;
        }
    }

    private byte[] readBytes(Target target, int size, String suffix, String ext) {
        Path file = iconFile(target, size, suffix, ext);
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

    private Path iconFile(Target target, int size, String suffix, String ext) {
        return output.resolve(target.namespace()).resolve("icons")
                .resolve(iconNames.base(target) + suffix + "_" + size + "." + ext);
    }

    private BatchIconStore.Bytes retainGenerated(byte[] bytes) {
        // 仅导图时当前条目完成后即可释放，无需写入临时文件。
        if (request.mode == ExportMode.ICONS_ONLY || request.mode == ExportMode.SINGLE_ICON) {
            return () -> bytes;
        }
        return iconStore.keep(bytes);
    }

    private boolean writePng(Target target, int size, BufferedImage image) {
        return writePng(target, size, image, "");
    }

    private boolean writePng(Target target, int size, BufferedImage image, String suffix) {
        byte[] bytes = ImageUtil.png(image);
        if (suffix.isEmpty()) {
            target.rememberPng(size, image, retainGenerated(bytes));
        }
        // 尺寸勾选只控制文件是否落地，图标仍会渲染供 JSON 内嵌。
        if (variantFilter.candidate(target) || !request.writesIcon(size)) {
            return true;
        }
        try {
            Path file = iconFile(target, size, suffix, "png");
            ExportFiles.writeBytes(file, bytes);
            return true;
        } catch (Exception e) {
            recordTargetError(target, "write_png", e);
            return false;
        }
    }

    /** 平面动画物品：逐帧走原版渲染路径采集，完成后写动图并缓存字节；没采到动图时回退静态图标。 */
    private void startItemAnimation(Target target, int size, long gen, Runnable fallback) {
        StringBuilder reason = new StringBuilder();
        ItemAnimationRenderer.probeAsync(target.stack, size, request.itemRenderMode, reason,
                probe -> {
                    try {
                        if (gen != captureGen) {
                            capturing = false;
                            return;
                        }
                        animReport.add(target.id + " @" + size + " -> " + reason);
                        if (probe.animation() != null) {
                            var icon = probe.animation();
                            byte[] animated = ImageUtil.animated(icon.frames, icon.delaysMillis,
                                    webpAnimated);
                            if (variantFilter.candidate(target) || writeAnimated(target, size, animated)) {
                                target.rememberAnimation(size, retainGenerated(animated));
                                if (!variantFilter.candidate(target)) {
                                    cleanupIconFiles(target, size, true, ImageUtil.animatedFormatName(animated));
                                }
                                log.add("动图 " + target.id + " @" + size + "：" + icon.frames.size() + " 帧");
                            }
                        } else if (probe.still() != null && !ImageUtil.blank(probe.still())) {
                            // 探测帧直接作为静态图，避免再渲染、读回一次
                            writePng(target, size, probe.still());
                            if (target.kind == Target.Kind.ITEM && !variantFilter.candidate(target)) {
                                cleanupIconFiles(target, size, false, "png");
                            }
                        }
                    } catch (OutOfMemoryError oom) {
                        captureGen++;
                        capturing = false;
                        fail("渲染内存不足，已停止导出：" + target.id + " (" + oom.getMessage() + ")");
                        return;
                    } catch (UncheckedIOException e) {
                        captureGen++;
                        capturing = false;
                        fail("写图标缓存失败：" + e.getMessage());
                        return;
                    } catch (Throwable t) {
                        animReport.add(target.id + " @" + size + " -> 异常：" + t);
                        recordTargetError(target, "animated", t);
                        ExporterLog.LOG.warn("动图导出失败: {}", target.id, t);
                    }
                    if (target.hasAnimation(size) || target.hasPng(size)) {
                        // 有动图或已复用探测静态帧就不再生成另一份
                        capturing = false;
                        return;
                    }
                    try {
                        fallback.run();
                    } catch (OutOfMemoryError oom) {
                        captureGen++;
                        capturing = false;
                        fail("渲染内存不足，已停止导出：" + target.id + " (" + oom.getMessage() + ")");
                    } catch (UncheckedIOException e) {
                        captureGen++;
                        capturing = false;
                        fail("写图标缓存失败：" + e.getMessage());
                    } catch (Throwable t) {
                        captureGen++;
                        capturing = false;
                        recordTargetError(target, "render", t);
                        finalizeTarget(target);
                    }
                });
    }

    /** 动画流体：静止贴图逐帧合成大图标动图（仅 128，32 由 IconStillSmall 承担）。 */
    private void exportFluidAnimated(Target target, int size) {
        if (size != 128) {
            return;
        }
        if (target.hasAnimation(size)) {
            return;
        }
        try {
            AnimatedIconRenderer.AnimatedIcon icon = FluidAnimator.render(target, size);
            if (icon == null) {
                return;
            }
            byte[] animated = ImageUtil.animated(icon.frames, icon.delaysMillis,
                    webpAnimated);
            if (writeAnimated(target, size, animated)) {
                target.rememberAnimation(size, retainGenerated(animated));
                log.add("动图 " + target.id + " @" + size + "：" + icon.frames.size() + " 帧");
            }
        } catch (Throwable t) {
            recordTargetError(target, "fluid_animated", t);
            ExporterLog.LOG.warn("流体动图导出失败: {}", target.id, t);
        }
    }

    /** 动画流体单面静止贴图：只取静止贴图逐帧合成动图，供小图标内嵌。 */
    private void exportFluidStillAnimated(Target target, int size) {
        if (target.stillAnimatedGifs.containsKey(size)) {
            return;
        }
        try {
            AnimatedIconRenderer.AnimatedIcon icon = FluidAnimator.renderFlat(target, size);
            if (icon == null) {
                return;
            }
            byte[] animated = ImageUtil.animated(icon.frames, icon.delaysMillis,
                    webpAnimated);
            if (writeAnimated(target, size, animated, "_still")) {
                target.stillAnimatedGifs.put(size, animated);
                log.add("动图 " + target.id + " @still" + size + "：" + icon.frames.size() + " 帧");
            }
        } catch (Throwable t) {
            recordTargetError(target, "fluid_still_animated", t);
            ExporterLog.LOG.warn("流体静止动图导出失败: {}", target.id, t);
        }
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
        } catch (UncheckedIOException | OutOfMemoryError fatal) {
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
            boolean written = writePng(target, size, flat, "");
            cleanupIconFiles(target, size, false, "png");
            if (written) {
                log.add("静态流体图标 " + target.id + " @" + size);
            }
            return written;
        } catch (UncheckedIOException | OutOfMemoryError fatal) {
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
        if (!iconNames.canCleanStill(target)) {
            return;
        }
        for (String oldExt : new String[]{"png", "webp", "gif"}) {
            try {
                Files.deleteIfExists(dir.resolve(base + "_still_" + size + "." + oldExt));
            } catch (IOException ignored) {
            }
        }
    }

    private boolean writeAnimated(Target target, int size, byte[] animated) {
        return writeAnimated(target, size, animated, "");
    }

    /** 动图落盘：扩展名按实际编码结果决定（WebP 不可用时会自动变成 GIF）。 */
    private boolean writeAnimated(Target target, int size, byte[] animated, String suffix) {

        // 与 PNG 一致：尺寸勾选只控制动图文件是否落地；候选先只保留字节，比对后再落盘。
        if (variantFilter.candidate(target) || !request.writesIcon(size)) {
            return true;
        }
        try {
            String ext = ImageUtil.animatedFormatName(animated);
            Path file = iconFile(target, size, suffix, ext);
            ExportFiles.writeBytes(file, animated);
            return true;
        } catch (Exception e) {
            recordTargetError(target, "write_animated", e);
            return false;
        }
    }

    /** 断点续跑读取动图：格式随配置切换，两种扩展名都试一次。 */
    private byte[] readAnimatedBytes(Target target, int size, String suffix) {
        String preferred = webpAnimated
                ? ExporterConfig.FORMAT_WEBP : ExporterConfig.FORMAT_GIF;
        String fallback = ExporterConfig.FORMAT_WEBP.equals(preferred)
                ? ExporterConfig.FORMAT_GIF : ExporterConfig.FORMAT_WEBP;
        byte[] bytes = readBytes(target, size, suffix, preferred);
        return bytes != null ? bytes : readBytes(target, size, suffix, fallback);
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
            // 中断时只统计真正处理过的条目，不能用总数减失败数（否则会显示成功 1504）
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
            ItemAnimationRenderer.cancel();
        } finally {
            capturing = false;
            captureGen++;
            running = false;
            request = null;
            // 保留进度和诊断信息，结束后不再让单例持有整批贴图和动画。
            for (Target target : targets) {
                target.forgetStoredIcons();
            }
            if (iconStore != null) {
                try {
                    iconStore.close();
                } catch (IOException e) {
                    ExporterLog.LOG.warn("清理图标缓存失败", e);
                }
                iconStore = null;
            }
            targets = new ArrayList<>();
            iconNames = new IconNames(List.of());
            variantFilter = null;
            animReport.clear();
        }
    }

    private void fail(String message) {
        error = message;
        lastResult = cancelled ? message : "失败：" + message;
        capturing = false;
        captureGen++;
        resetCaptureBackend();
        ItemAnimationRenderer.cancel();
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
            return;
        }
        ExportFiles.writeText(output.resolve("animated-report.txt"),
                writer -> writer.append(String.join("\n", animReport) + "\n"));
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

    /** 中止当前导出：下一帧 HUD 阶段收尾并清场。 */
    public void cancel() {
        if (running) {
            cancelRequested = true;
        }
    }

    private static void resetCaptureBackend() {
        EntityCapture.Backend cap = EntityCapture.get();
        if (cap != null) {
            try {
                cap.reset();
            } catch (Throwable t) {
                ExporterLog.LOG.warn("reset capture backend failed: {}", t.toString());
            }
        }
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

    public List<String> recentLog() {
        return new ArrayList<>(log);
    }

    /** 最新一条日志文本，供录制脚本等无界面场景轮询导出进度。 */
    public String latestLog() {
        String last = log.peekLast();
        return last == null ? "" : last;
    }

    /** 注册名可能带子目录（如 dust/brick_dust），落盘前统一压平成安全文件名。 */
    private static String fileBase(Target target) {
        return target.path().replace('/', '_');
    }
}
