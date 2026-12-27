package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform;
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
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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
    private int total;
    private IconNames iconNames;
    private ItemVariantFilter variantFilter;
    private boolean webpAnimated;
    private String effectNeutral;
    private final Map<String, String> failures = new LinkedHashMap<>();
    private final Map<String, String> noVisualTargets = new LinkedHashMap<>();
    private final Map<String, String> suspectTargets = new LinkedHashMap<>();
    private String error = "";
    private String currentLabel = "";
    private String lastResult = "";
    private long lastResultAt;
    private final Deque<String> log = new ArrayDeque<>();
    /** 动图判定明细：每条一行，写明成功帧数或放弃原因。 */
    private final List<String> animReport = new ArrayList<>();
    private Path output;
    private BatchIconStore iconStore;
    private long startedAt;
    private volatile boolean cancelRequested;

    /** 强制原版纹理：导出期间临时停用所有资源包，结束后恢复。 */
    private static List<String> savedPacks;
    private static List<String> savedIncompatible;
    private static int forceVanillaDelay;
    private static boolean forceVanillaApplied;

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
        if (mc.world == null || mc.player == null) {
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
        total = targets.size();
        iconNames = new IconNames(targets);
        webpAnimated = ExporterConfig.get().webpAnimated();
        effectNeutral = ExporterConfig.get().effectNeutral;
        request = req;
        variantFilter = new ItemVariantFilter(targets, req);
        running = true;
        index = 0;
        cancelRequested = false;
        animReport.clear();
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
            releaseBatch();
            return "无法创建输出目录：" + e.getMessage();
        }
        iconStore = new BatchIconStore(output, 16 * 1024 * 1024);
        if (ExporterConfig.get().resume) {
            int reused;
            try {
                reused = resumeExisting(targets);
            } catch (UncheckedIOException e) {
                releaseBatch();
                return "无法缓存续跑图标：" + e.getMessage();
            }
            if (reused > 0) {
                log.add("断点续跑：复用 " + reused + " 个条目的已有图标");
                JsonObject detail = new JsonObject();
                detail.addProperty("reusedTargets", reused);
                detail.addProperty("total", targets.size());
                AutoExport.event("resume", detail);
            }
        }
        log.add("开始导出 " + targets.size() + " 条 → " + output);
        // 导出前模组检查：结果写进日志，界面状态行会显示这一条
        warnExtraMods(req.namespaces);
        // 强制原版纹理：先切到只有内置原版的资源包，重载完成后再开始渲染
        applyForceVanilla();
        return null;
    }

    /**
     * 用调用方给出的 Target 列表直接开始导出（数据包物品等无法通过注册表扫描得到的条目）。
     *
     * @param explicit 已经构建好的条目
     * @param namespace 输出目录使用的命名空间
     */
    public synchronized String startWithTargets(List<Target> explicit, String namespace) {
        if (running) {
            return "已有导出任务在运行";
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.player == null) {
            return "请先进入一个世界";
        }
        targets = explicit == null ? new ArrayList<>() : new ArrayList<>(explicit);
        if (targets.isEmpty()) {
            return "所选命名空间没有可导出的内容";
        }
        total = targets.size();
        iconNames = new IconNames(targets);
        webpAnimated = ExporterConfig.get().webpAnimated();
        effectNeutral = ExporterConfig.get().effectNeutral;
        ExportRequest req = new ExportRequest(ExportMode.FULL);
        req.entityRenderMode = EntityRenderMode.CAPTURE;
        req.itemRenderMode = ItemRenderMode.VANILLA;
        request = req;
        variantFilter = new ItemVariantFilter(targets, req);
        running = true;
        index = 0;
        cancelRequested = false;
        animReport.clear();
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
            releaseBatch();
            return "无法创建输出目录：" + e.getMessage();
        }
        iconStore = new BatchIconStore(output, 16 * 1024 * 1024);
        if (ExporterConfig.get().resume) {
            int reused;
            try {
                reused = resumeExisting(targets);
            } catch (UncheckedIOException e) {
                releaseBatch();
                return "无法缓存续跑图标：" + e.getMessage();
            }
            if (reused > 0) {
                log.add("断点续跑：复用 " + reused + " 个条目的已有图标");
            }
        }
        log.add("数据包导出 " + targets.size() + " 条 → " + output);
        Set<String> nsSet = new HashSet<>();
        if (namespace != null) {
            nsSet.add(namespace);
        }
        warnExtraMods(nsSet);
        applyForceVanilla();
        return null;
    }

    /** 每帧驱动数据包物品队列。 */
    public void tick() {
        DatapackItemExport.tickPending();
        if (running && (cancelRequested || Minecraft.getMinecraft().world == null)) {
            finishCancelled();
        }
    }

    public void onHudRender() {
        if (!running || request == null) {
            return;
        }
        if (cancelRequested) {
            finishCancelled();
            return;
        }
        if (targetDone()) {
            return;
        }
        if (forceVanillaDelay > 0) {
            // 等资源重载完成再渲染：否则会读到旧图集里的模组替换纹理
            forceVanillaDelay--;
            return;
        }
        Target target = targets.get(index);
        currentLabel = displayName(target);
        boolean pending;
        try {
            pending = renderTarget(target);
        } catch (Throwable t) {
            recordTargetError(target, "render", t);
            pending = false;
        }
        if (pending) {
            return;
        }
        try {
            if (!variantFilter.accept(target)) {
                target.forgetStoredIcons();
            } else if (variantFilter.candidate(target)) {
                // 比较完所有请求尺寸再写文件，避免同图候选留下多余的 PNG 或动图。
                for (int size : ALL_ICON_SIZES) {
                    if (!writesIcon(size)) continue;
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
        if (request.mode == ExportMode.ICONS_ONLY) {
            target.forgetStoredIcons();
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
            try {
                finish(message);
            } catch (Throwable t) {
                fail("导出收尾失败：" + t);
            }
        }
    }

    /** 处理单个条目；返回 true 表示本帧需要等待（虚空生成渲染未就绪），不推进下一条。 */
    private boolean renderTarget(Target target) {
        try {
            // 断点续跑时已有图标也算成功，避免全部复用后被判定为渲染为空
            boolean any = target.hasIcon();
            int baseSize = 128;
            BufferedImage base = null;
            EntityCapture.Backend capture = EntityCapture.get();
            boolean voidEntity = target.kind == Target.Kind.ENTITY
                    && request.entityRenderMode == EntityRenderMode.CAPTURE
                    && capture != null;
            if (voidEntity && capture.isPending()) {
                // 相机还在等实体同步/机位稳定：本帧不推进，下一帧继续轮询
                return true;
            }
            if (target.kind == Target.Kind.ENTITY && !voidEntity && !target.hasPng(baseSize)) {
                // 只在最大尺寸上离屏渲染一次，其余尺寸由它缩放而来：同一目标在多个尺寸之间
                // 连续离屏渲染时，上一尺寸的几何体会串进下一张纹理（表现为图标角落的缩小副本）。
                base = EntityIconRenderer.render(target.entityClass, baseSize);
                if (base != null && !ImageUtil.blank(base)) {
                    writePng(target, baseSize, base);
                    any = true;
                } else {
                    base = null;
                }
            }
            if (target.kind == Target.Kind.ITEM && request.needsIcon(baseSize)
                    && !target.hasPng(baseSize) && !target.hasAnimation(baseSize)) {
                // 先探测 128：动图直接输出，静态首帧留作缩放基准
                BufferedImage still = probeItem(target, baseSize);
                if (target.hasAnimation(baseSize)) {
                    any = true;
                } else if (still != null && !ImageUtil.blank(still)) {
                    base = still;
                    writePng(target, baseSize, base);
                    any = true;
                }
            }
            for (int size : ALL_ICON_SIZES) {
                if (!request.needsIcon(size) || target.hasPng(size) || target.hasAnimation(size)) continue;
                if (target.kind == Target.Kind.ITEM) {
                    if (size == baseSize) {
                        // 128 已在上面探测：有静帧则已写入，无静帧则无更多结果
                        continue;
                    }
                    BufferedImage still = probeItem(target, size);
                    if (target.hasAnimation(size)) {
                        any = true;
                        continue;
                    }
                    BufferedImage image = base != null ? ImageUtil.fit(base, size) : still;
                    if (image != null && !ImageUtil.blank(image)) {
                        writePng(target, size, image);
                        any = true;
                    }
                    continue;
                }
                if (target.kind == Target.Kind.FLUID) {
                    any = exportFluidSize(target, size) || any;
                    continue;
                }
                BufferedImage image;
                if (target.kind == Target.Kind.ENTITY) {
                    BufferedImage captured = null;
                    if (voidEntity) {
                        captured = capture.poll(target, size);
                        if (captured == null) {
                            if (capture.isPending() || !capture.isFailed(target)) {
                                // 仍在捕获：本帧不落盘也不推进
                                return true;
                            }
                            // 虚空生成渲染失败/空图：回退离屏渲染
                            if (base == null) {
                                base = EntityIconRenderer.render(target.entityClass, baseSize);
                            }
                        }
                    } else if (base == null && target.hasPng(baseSize)) {
                        // 续跑已有 128 字节时不解码像素，只为缺失的小尺寸重新渲染一次基准图
                        base = EntityIconRenderer.render(target.entityClass, baseSize);
                        if (base == null || ImageUtil.blank(base)) {
                            base = null;
                        }
                    } else if (base == null) {
                        base = EntityIconRenderer.render(target.entityClass, baseSize);
                    }
                    image = captured != null ? captured
                            : (base == null ? null : ImageUtil.fit(base, size));
                } else if (target.kind == Target.Kind.EFFECT) {
                    image = EffectIconRenderer.render(target.effect, size);
                } else {
                    continue;
                }
                if (image != null && !ImageUtil.blank(image)) {
                    writePng(target, size, image);
                    any = true;
                }
            }
            if (target.kind == Target.Kind.EFFECT) {
                int expected = EffectIconRenderer.sourceColorCount(target.effect);
                target.expectedColorCount = expected;
                int actual = target.largeColorCount();
                if (expected > 0 && actual != expected) {
                    target.suspect = true;
                    target.suspectReason = "sprite-upscale-blur";
                }
                if (target.suspect) {
                    suspectTargets.put(target.uid(), target.suspectReason);
                }
            }
            if (target.kind == Target.Kind.ENTITY) {
                if (!target.hasPng(128)) {
                    BufferedImage retry = EntityIconRenderer.render(target.entityClass, 128);
                    if (retry != null && !ImageUtil.blank(retry)) {
                        writePng(target, 128, retry);
                        any = true;
                    }
                }
                if (!target.hasPng(128)) {
                    target.noVisual = true;
                    noVisualTargets.put(target.uid(), "离屏渲染为空");
                } else {
                    int colors = target.largeColorCount();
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
            return false;
        } catch (UncheckedIOException e) {
            fail("写图标缓存失败：" + e.getMessage());
            return true;
        } catch (OutOfMemoryError oom) {
            fail("渲染内存不足，已停止导出：" + target.uid() + " (" + oom.getMessage() + ")");
            return true;
        }
    }

    /** 单个条目异常只记失败并写 target_error，不中断整个导出。 */
    private void recordTargetError(Target target, String phase, Throwable t) {
        String id = target.uid();
        String reason = phase + "：" + t;
        failures.putIfAbsent(id, reason);
        log.add("条目失败 " + id + "：" + reason);
        ExporterLog.LOG.warn("条目导出失败: {} ({})", id, phase, t);
        JsonObject detail = new JsonObject();
        detail.addProperty("kind", target.kind.name().toLowerCase(java.util.Locale.ROOT));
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
            if (target.kind == Target.Kind.FLUID || variantFilter.compares(target) || iconNames.ambiguous(target)) {
                // 同名缓存无法确认归属。流体每次按统一规则重新生成，避免复用历史重复图标
                continue;
            }
            boolean any = false;
            for (int size : ALL_ICON_SIZES) {
                if (!request.needsIcon(size)) continue;
                byte[] animated = target.kind == Target.Kind.ITEM ? readAnimatedBytes(target, size, "") : null;
                if (animated != null) {
                    target.rememberAnimation(size, iconStore.keep(animated));
                    any = true;
                    continue;
                }
                if (reusePng(target, size, "")) {
                    any = true;
                }
            }
            if (any) {
                reused++;
            }
        }
        return reused;
    }

    private boolean reusePng(Target target, int size, String extraSuffix) {
        Path file = iconFile(target, size, extraSuffix, "png");
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            if (bytes.length < 24
                    || java.nio.ByteBuffer.wrap(bytes).getLong() != 0x89504E470D0A1A0AL) {
                return false;
            }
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

    private byte[] readBytes(Target target, int size, String extraSuffix, String ext) {
        Path file = iconFile(target, size, extraSuffix, ext);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            byte[] data = Files.readAllBytes(file);
            return IconCache.matches(data, ext, size) ? data : null;
        } catch (IOException e) {
            ExporterLog.LOG.warn("读取缓存文件失败: {}", file, e);
            return null;
        }
    }

    private Path iconFile(Target target, int size, String extraSuffix, String ext) {
        return output.resolve(target.namespace()).resolve("icons")
                .resolve(iconNames.base(target) + (extraSuffix == null ? "" : extraSuffix) + "_" + size + "." + ext);
    }

    private BatchIconStore.Bytes retainGenerated(byte[] bytes) {
        // 仅导图/单图时当前条目完成后即可释放，无需写入临时文件。
        if (request.mode == ExportMode.ICONS_ONLY || request.mode == ExportMode.SINGLE_ICON) {
            return () -> bytes;
        }
        return iconStore.keep(bytes);
    }

    private boolean writePng(Target target, int size, BufferedImage image) {
        byte[] bytes = ImageUtil.png(image);
        target.rememberPng(size, image, retainGenerated(bytes));
        if (variantFilter.candidate(target) || !writesIcon(size)) return true;
        try {
            ExportFiles.writeBytes(iconFile(target, size, "", "png"), bytes);
            if (target.kind == Target.Kind.ITEM && !variantFilter.candidate(target)) cleanupIconFiles(target, size, false, "png");
            return true;
        } catch (IOException e) {
            recordTargetError(target, "write_png", e);
            return false;
        }
    }

    private boolean writesIcon(int size) {
        return request.mode != ExportMode.JSON_ONLY && request.sizes.contains(size);
    }

    /** 平面动画物品：探测动图并编码保存，静态物品返回首帧供 PNG 直接复用。 */
    private BufferedImage probeItem(Target target, int size) {
        StringBuilder reason = new StringBuilder();
        try {
            ItemAnimationRenderer.Probe probe = ItemAnimationRenderer.probe(
                    target.stack, size, request.itemRenderMode, reason);
            AnimatedIconRenderer.AnimatedIcon icon = probe.animation();
            if (icon == null) {
                animReport.add(target.uid() + " @" + size + "：未生成动图"
                        + (reason.length() == 0 ? "" : "（" + reason + "）"));
                return probe.still();
            }
            byte[] animated = ImageUtil.animated(icon.frames, icon.delaysMillis, webpAnimated);
            if (variantFilter.candidate(target) || writeAnimated(target, size, animated)) {
                target.rememberAnimation(size, retainGenerated(animated));
                if (!variantFilter.candidate(target)) cleanupIconFiles(target, size, true, ImageUtil.animatedFormatName(animated));
                animReport.add(target.uid() + " @" + size + "：动图 " + icon.frames.size() + " 帧");
                log.add("动图 " + target.uid() + " @" + size + "：" + icon.frames.size() + " 帧");
                return null;
            }
        } catch (UncheckedIOException e) {
            throw e;
        } catch (OutOfMemoryError oom) {
            throw oom;
        } catch (Throwable t) {
            animReport.add(target.uid() + " @" + size + "：异常：" + t);
            recordTargetError(target, "animated", t);
            ExporterLog.LOG.warn("动图导出失败: " + target.uid(), t);
        }
        return null;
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
                    ExporterConfig.get().webpAnimated());
            if (writeAnimated(target, size, animated, "")) {
                target.rememberAnimation(size, retainGenerated(animated));
                log.add("动图 " + target.id + " @" + size + "：" + icon.frames.size() + " 帧");
            }
        } catch (Throwable t) {
            recordTargetError(target, "fluid_animated", t);
            ExporterLog.LOG.warn("流体动图导出失败: " + target.id, t);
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
                    ExporterConfig.get().webpAnimated());
            if (writeAnimated(target, size, animated, "_still")) {
                target.stillAnimatedGifs.put(size, animated);
                log.add("动图 " + target.id + " @still" + size + "：" + icon.frames.size() + " 帧");
            }
        } catch (Throwable t) {
            recordTargetError(target, "fluid_still_animated", t);
            ExporterLog.LOG.warn("流体静止动图导出失败: " + target.id, t);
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
        } catch (UncheckedIOException e) {
            throw e;
        } catch (OutOfMemoryError oom) {
            throw oom;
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
        } catch (UncheckedIOException e) {
            throw e;
        } catch (OutOfMemoryError oom) {
            throw oom;
        } catch (Throwable t) {
            recordTargetError(target, "fluid_static", t);
            ExporterLog.LOG.warn("流体静态图标导出失败: {}", target.id, t);
            return false;
        }
    }

    /** 每个图标只保留一种形态：有动图则删同尺寸静态图与旧 _still，否则删同尺寸动图与旧 _still。 */
    private void cleanupIconFiles(Target target, int size, boolean animated, String ext) {
        if (request == null || request.mode == ExportMode.JSON_ONLY || !request.sizes.contains(size)) {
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
        return writeAnimated(target, size, animated, "");
    }

    /** 动图落盘：扩展名按实际编码结果决定（WebP 不可用时会自动变成 GIF）。 */
    private boolean writeAnimated(Target target, int size, byte[] animated, String suffixPart) {
        if (!writesIcon(size)) return true;
        try {
            String ext = ImageUtil.animatedFormatName(animated);
            ExportFiles.writeBytes(iconFile(target, size, suffixPart == null ? "" : suffixPart, ext), animated);
            return true;
        } catch (IOException e) {
            recordTargetError(target, "write_animated", e);
            return false;
        }
    }

    /** 断点续跑读取动图：格式随配置切换，两种扩展名都试一次。 */
    private byte[] readAnimatedBytes(Target target, int size, String extraSuffix) {
        String preferred = webpAnimated
                ? ExporterConfig.FORMAT_WEBP : ExporterConfig.FORMAT_GIF;
        String fallback = ExporterConfig.FORMAT_WEBP.equals(preferred)
                ? ExporterConfig.FORMAT_GIF : ExporterConfig.FORMAT_WEBP;
        byte[] bytes = readBytes(target, size, extraSuffix, preferred);
        return bytes != null ? bytes : readBytes(target, size, extraSuffix, fallback);
    }

    private void releaseBatch() {
        running = false;
        request = null;
        iconNames = null;
        variantFilter = null;
        // 保留进度和诊断信息，结束后不再让单例持有整批图标编码。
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
        targets = Collections.emptyList();
        currentLabel = "";
        animReport.clear();
    }

    private void finishCancelled() {
        cancelRequested = true;
        fail("导出已中断（已完成 " + index + "/" + total + "）");
    }

    private void finish(String message) {
        // 先还原现场（玩家/虚空场景）再写盘，取消时能立刻让玩家回到原世界
        try {
            resetCaptureBackend();
            // 被图标筛选拒绝的搜索候选不进入 JSON、预览、索引与统计。
            targets = variantFilter.retained(targets);
            index = targets.size();
            total = targets.size();
            pruneRejectedEntries();
            if (request.mode == ExportMode.FULL || request.mode == ExportMode.JSON_ONLY) {
                ArchiveWriter.write(output, targets, true, effectNeutral);
                PreviewWriter.write(output, targets);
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
        releaseBatch();
        restorePacks();
    }

    /** 移除被拒候选在失败/无图/可疑统计里的残留条目。 */
    private void pruneRejectedEntries() {
        Set<String> kept = new HashSet<>();
        for (Target target : targets) {
            kept.add(target.uid());
        }
        failures.keySet().retainAll(kept);
        noVisualTargets.keySet().retainAll(kept);
        suspectTargets.keySet().retainAll(kept);
    }

    private void fail(String message) {
        resetCaptureBackend();
        error = message;
        lastResult = "失败：" + message;
        lastResultAt = System.currentTimeMillis();
        try {
            try {
                writeStatus("FAILED", message);
            } catch (IOException ignored) {
            }
        } finally {
            log.add("失败：" + message);
            try {
                releaseBatch();
            } finally {
                restorePacks();
            }
        }
    }

    private void writeStatus(String state, String message) throws IOException {
        JsonObject o = new JsonObject();
        o.addProperty("state", state);
        o.addProperty("message", message);
        o.addProperty("total", targets.size());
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

    /** 请求中断当前导出：下一帧收尾并还原虚空生成渲染现场。 */
    public void cancel() {
        if (running) {
            cancelRequested = true;
        }
    }

    private void resetCaptureBackend() {
        EntityCapture.Backend capture = EntityCapture.get();
        if (capture == null) {
            return;
        }
        try {
            capture.reset();
        } catch (Throwable t) {
            ExporterLog.LOG.warn("重置实体捕获后端失败: {}", t.toString());
        }
    }

    /** 停用所有资源包（含模组提供的替换原版纹理的包），只留内置原版。 */
    private void applyForceVanilla() {
        // 可用 -Dmeowarchive.forceVanilla=false 关闭，用于排查贴图异常的来源
        if (!Boolean.parseBoolean(System.getProperty("meowarchive.forceVanilla", "true"))) {
            return;
        }
        if (forceVanillaApplied) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        savedPacks = new ArrayList<>(mc.gameSettings.resourcePacks);
        savedIncompatible = new ArrayList<>(mc.gameSettings.incompatibleResourcePacks);
        if (savedPacks.isEmpty() && savedIncompatible.isEmpty()) {
            return;   // 本来就只有原版
        }
        mc.gameSettings.resourcePacks.clear();
        mc.gameSettings.incompatibleResourcePacks.clear();
        mc.refreshResources();
        forceVanillaApplied = true;
        forceVanillaDelay = 60;   // 约 3 秒等资源重载完成，再开始导出
    }

    /** 导出结束后恢复用户原来的资源包选择。 */
    private void restorePacks() {
        if (!forceVanillaApplied) {
            return;
        }
        forceVanillaApplied = false;
        forceVanillaDelay = 0;
        Minecraft mc = Minecraft.getMinecraft();
        if (savedPacks != null) {
            mc.gameSettings.resourcePacks.clear();
            mc.gameSettings.resourcePacks.addAll(savedPacks);
        }
        if (savedIncompatible != null) {
            mc.gameSettings.incompatibleResourcePacks.clear();
            mc.gameSettings.incompatibleResourcePacks.addAll(savedIncompatible);
        }
        mc.refreshResources();
    }

    /** 导出前模组检查：本体/MC/加载器与目标命名空间之外已安装的模组只记日志提示，不阻断。 */
    private void warnExtraMods(Set<String> namespaces) {
        Set<String> allowed = new HashSet<>();
        allowed.add("meowarchive");
        allowed.add("minecraft");
        allowed.add("forge");
        allowed.add("fml");
        allowed.add("mcp");
        if (namespaces != null) {
            for (String ns : namespaces) {
                if (ns != null) {
                    allowed.add(ns.toLowerCase(Locale.ROOT));
                }
            }
        }
        List<String> extra = new ArrayList<>();
        for (String id : ClientPlatform.loadedModIds()) {
            if (id != null && !allowed.contains(id.toLowerCase(Locale.ROOT))) {
                extra.add(id);
            }
        }
        if (extra.isEmpty()) {
            return;
        }
        Collections.sort(extra);
        String list = String.join(", ", extra);
        ExporterLog.LOG.warn("检测到目标之外已安装的模组：{}（只提示，导出继续）", list);
        log.add("模组检查：" + list);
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

    public int done() {
        return index;
    }

    /** 0..1 总体进度，界面用它画精确比例的进度条与百分比。 */
    public double progressFraction() {
        return total <= 0 ? 0.0 : Math.min(1.0, done() / (double) total);
    }

    public int total() {
        return total;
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
}
