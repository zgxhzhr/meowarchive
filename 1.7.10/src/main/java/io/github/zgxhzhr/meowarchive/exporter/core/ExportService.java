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

import java.awt.image.BufferedImage;
import java.io.IOException;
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
    private long lastResultAt;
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
        if (ExporterConfig.get().resume) {
            int reused = resumeExisting(targets);
            if (reused > 0) {
                log.add("断点续跑：复用 " + reused + " 个条目的已有图标");
                JsonObject detail = new JsonObject();
                detail.addProperty("reusedTargets", reused);
                detail.addProperty("total", targets.size());
                AutoExport.event("resume", detail);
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
    public synchronized String startWithTargets(List<Target> explicit, String namespace) {
        if (running) {
            return "已有导出任务在运行";
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) {
            return "请先进入一个世界";
        }
        targets = explicit == null ? new ArrayList<Target>() : new ArrayList<Target>(explicit);
        if (targets.isEmpty()) {
            return "所选命名空间没有可导出的内容";
        }
        ExportRequest req = new ExportRequest(ExportMode.FULL);
        req.entityRenderMode = EntityRenderMode.VOID;
        req.itemRenderMode = ItemRenderMode.VANILLA;
        request = req;
        running = true;
        index = 0;
        cancelRequested = false;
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
        if (ExporterConfig.get().resume) {
            int reused = resumeExisting(targets);
            if (reused > 0) {
                log.add("断点续跑：复用 " + reused + " 个条目的已有图标");
            }
        }
        log.add("数据包导出 " + targets.size() + " 条 → " + output);
        return null;
    }

    /** 每帧驱动数据包物品队列。 */
    public void tick() {
        DatapackItemExport.tickPending();
    }

    public void onHudRender() {
        if (!running || request == null) {
            return;
        }
        // 取消优先于 targetDone / 虚空生成 pending：等待实体同步时也必须能中断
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
        // 虚空生成渲染是异步的：还没出结果就跳过本帧，不推进下一条
        if (target.kind == Target.Kind.ENTITY
                && request.entityRenderMode == EntityRenderMode.VOID) {
            EntityCapture.Backend cap = EntityCapture.get();
            if (cap != null && cap.isPending()) {
                return true;
            }
        }
        // 断点续跑时已有图标也算成功，避免全部复用后被判定为渲染为空
        boolean any = !target.icons.isEmpty();
        int baseSize = 128;
        BufferedImage base = null;
        if (target.kind == Target.Kind.ENTITY) {
            // 只在最大尺寸上离屏渲染一次，其余尺寸由它缩放而来：同一目标在多个尺寸之间
            // 连续离屏渲染时，上一尺寸的几何体会串进下一张纹理（表现为图标角落的缩小副本）。
            base = target.icons.get(baseSize);
            if (base == null) {
                if (request.entityRenderMode == EntityRenderMode.VOID) {
                    EntityCapture.Backend cap = EntityCapture.get();
                    if (cap != null) {
                        base = cap.poll(target.entityClass, baseSize);
                        if (base == null) {
                            if (!cap.isFailed(target.entityClass)) {
                                // 虚空生成渲染还在进行：本帧什么都不写，下一帧再来
                                return true;
                            }
                            base = EntityIconRenderer.render(target.entityClass, baseSize);
                        }
                    } else {
                        base = EntityIconRenderer.render(target.entityClass, baseSize);
                    }
                } else {
                    // OFFSCREEN 分支绝不触碰虚空生成渲染后端，只走离屏渲染
                    base = EntityIconRenderer.render(target.entityClass, baseSize);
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
                // 有动图的物品只出动图，不再生成静态图；动图导出失败时才回退静态图标
                if (exportAnimated(target, size)) {
                    any = true;
                    continue;
                }
            }
            if (target.kind == Target.Kind.FLUID) {
                any = exportFluidSize(target, size) || any;
                continue;
            }
            if (target.icons.containsKey(size)) {
                continue;
            }
            BufferedImage image;
            if (target.kind == Target.Kind.ITEM) {
                // 静态物品沿用“最大尺寸只渲染一次再缩放”，避免多尺寸连续离屏渲染串图
                if (base == null) {
                    base = ItemIconRenderer.render(target.stack, baseSize, request.itemRenderMode);
                    if (base != null && !ImageUtil.blank(base)) {
                        target.icons.put(baseSize, base);
                        writePng(target, baseSize, base);
                        any = true;
                    } else {
                        base = null;
                    }
                }
                if (base == null) {
                    continue;
                }
                image = ImageUtil.fit(base, size);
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
                if (target.kind == Target.Kind.ITEM) {
                    cleanupIconFiles(target, size, false, "png");
                }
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
        return false;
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
            if (target.kind == Target.Kind.FLUID) {
                // 流体每次按统一规则重新生成，避免复用历史重复图标
                continue;
            }
            boolean any = false;
            for (int size : ALL_ICON_SIZES) {
                byte[] animated = readAnimatedBytes(target, size, "");
                if (animated != null) {
                    target.animatedGifs.put(size, animated);
                    cleanupIconFiles(target, size, true, ImageUtil.animatedFormatName(animated));
                    any = true;
                    continue;
                }
                BufferedImage image = readPng(target, size, "");
                if (image != null) {
                    target.icons.put(size, image);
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

    private BufferedImage readPng(Target target, int size, String extraSuffix) {
        Path file = iconFile(target, size, extraSuffix, "png");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            BufferedImage image = ImageIO.read(file.toFile());
            if (image == null || ImageUtil.blank(image)) {
                return null;
            }
            return image;
        } catch (IOException e) {
            ExporterLog.LOG.warn("读取缓存图标失败: {}", file, e);
            return null;
        }
    }

    private byte[] readBytes(Target target, int size, String extraSuffix, String ext) {
        Path file = iconFile(target, size, extraSuffix, ext);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            ExporterLog.LOG.warn("读取缓存文件失败: {}", file, e);
            return null;
        }
    }

    private Path iconFile(Target target, int size, String extraSuffix, String ext) {
        String suffix = target.kind == Target.Kind.ITEM && target.stack.getItemDamage() != 0
                ? "_" + target.stack.getItemDamage()
                : "";
        suffix += extraSuffix;
        return output.resolve(target.namespace()).resolve("icons")
                .resolve(fileBase(target) + suffix + "_" + size + "." + ext);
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
            recordTargetError(target, "write_png", e);
            return false;
        }
    }

    /** 平面动画物品：合成动图落盘并缓存字节，供 JSON / 预览页直接内嵌。返回是否已产出动图。 */
    private boolean exportAnimated(Target target, int size) {
        if (target.animatedGifs.containsKey(size)) {
            return true;
        }
        try {
            AnimatedIconRenderer.AnimatedIcon icon = ItemAnimationRenderer.render(
                    target.stack, size, request.itemRenderMode, new StringBuilder());
            if (icon == null) {
                return false;
            }
            byte[] animated = ImageUtil.animated(icon.frames, icon.delaysMillis,
                    ExporterConfig.get().webpAnimated());
            if (writeAnimated(target, size, animated)) {
                target.animatedGifs.put(size, animated);
                cleanupIconFiles(target, size, true, ImageUtil.animatedFormatName(animated));
                log.add("动图 " + target.uid() + " @" + size + "：" + icon.frames.size() + " 帧");
                return true;
            }
        } catch (Throwable t) {
            recordTargetError(target, "animated", t);
            ExporterLog.LOG.warn("动图导出失败: " + target.uid(), t);
        }
        return false;
    }

    /** 动画流体：静止贴图逐帧合成大图标动图（仅 128，32 由 IconStillSmall 承担）。 */
    private void exportFluidAnimated(Target target, int size) {
        if (size != 128) {
            return;
        }
        if (target.animatedGifs.containsKey(size)) {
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
                target.animatedGifs.put(size, animated);
                log.add("动图 " + target.uid() + " @" + size + "：" + icon.frames.size() + " 帧");
            }
        } catch (Throwable t) {
            recordTargetError(target, "fluid_animated", t);
            ExporterLog.LOG.warn("流体动图导出失败: " + target.uid(), t);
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
                log.add("动图 " + target.uid() + " @still" + size + "：" + icon.frames.size() + " 帧");
            }
        } catch (Throwable t) {
            recordTargetError(target, "fluid_still_animated", t);
            ExporterLog.LOG.warn("流体静止动图导出失败: " + target.uid(), t);
        }
    }


    /** 流体统一策略：有动画时只输出动图，无动画时只输出静态 PNG，不再额外生成 _still 文件。 */
    private boolean exportFluidSize(Target target, int size) {
        if (target.icons.containsKey(size) || target.animatedGifs.containsKey(size)) {
            return false;
        }
        try {
            AnimatedIconRenderer.AnimatedIcon icon = FluidAnimator.render(target, size);
            if (icon != null) {
                byte[] animated = ImageUtil.animated(icon.frames, icon.delaysMillis,
                        ExporterConfig.get().webpAnimated());
                if (writeAnimated(target, size, animated)) {
                    target.animatedGifs.put(size, animated);
                    target.fluidIconSource = "texture";
                    cleanupIconFiles(target, size, true, ImageUtil.animatedFormatName(animated));
                    log.add("动图 " + target.id + " @" + size + "：" + icon.frames.size() + " 帧");
                    return true;
                }
            }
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
            target.icons.put(size, flat);
            target.fluidIconSource = target.fluidStillIconSource;
            boolean written = writePng(target, size, flat, "");
            cleanupIconFiles(target, size, false, "png");
            if (written) {
                log.add("静态流体图标 " + target.id + " @" + size);
            }
            return written;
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
        String base = fileBase(target);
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
    private boolean writeAnimated(Target target, int size, byte[] animated, String extraSuffix) {

        if (request.mode == ExportMode.JSON_ONLY) {
            return true;
        }
        // 与 PNG 一致：尺寸勾选只控制动图文件是否落地。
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
            String ext = ImageUtil.animatedFormatName(animated);
            Files.write(dir.resolve(fileBase(target) + suffix + "_" + size + "." + ext), animated);
            return true;
        } catch (IOException e) {
            recordTargetError(target, "write_animated", e);
            return false;
        }
    }

    /** 断点续跑读取动图：格式随配置切换，两种扩展名都试一次。 */
    private byte[] readAnimatedBytes(Target target, int size, String extraSuffix) {
        String preferred = ExporterConfig.get().webpAnimated()
                ? ExporterConfig.FORMAT_WEBP : ExporterConfig.FORMAT_GIF;
        String fallback = ExporterConfig.FORMAT_WEBP.equals(preferred)
                ? ExporterConfig.FORMAT_GIF : ExporterConfig.FORMAT_WEBP;
        byte[] bytes = readBytes(target, size, extraSuffix, preferred);
        return bytes != null ? bytes : readBytes(target, size, extraSuffix, fallback);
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
        lastResultAt = System.currentTimeMillis();
        try {
            writeStatus("FAILED", message);
        } catch (IOException ignored) {
        }
        log.add("失败：" + message);
        resetCaptureBackend();
        running = false;
        request = null;
    }

    /** 仅中断当前导出，不影响自动流程（超时收尾用）。 */
    public void cancel() {
        if (running) {
            cancelRequested = true;
        }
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

    public long lastResultAt() {
        return lastResultAt;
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
