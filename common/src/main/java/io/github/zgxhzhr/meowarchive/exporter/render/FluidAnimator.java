package io.github.zgxhzhr.meowarchive.exporter.render;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 流体动画图标。主图标按流动贴图（缺失时退回静止贴图）的动画帧逐帧输出，
 * 单面静止贴图（IconStill / IconStillSmall）走同一套帧合并逻辑。
 */
public final class FluidAnimator {

    private FluidAnimator() {
    }

    /** 主图标的动画帧：与静止贴图同源（保证大图标与小图标样式一致）；帧数不足 2 时返回 null。 */
    public static AnimatedIconRenderer.AnimatedIcon render(Target target, int size) {
        return renderFlat(target, size);
    }

    /** 单面静止贴图的动画帧（IconStill / IconStillSmall）；帧数不足 2 时返回 null。 */
    public static AnimatedIconRenderer.AnimatedIcon renderFlat(Target target, int size) {
        try {
            Layer layer = load(target.stillTexture, target.effectiveFluidColor(), size);
            return layer == null ? null : FluidFrames.assemble(layer.frames, layer.times);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("流体静止动画图标异常: {}", target.id, t);
            return null;
        }
    }

    /** 合并相邻的相同帧并换算成每帧毫秒数；不足 2 帧时返回 null。 */
    private static Layer load(ResourceLocation texture, int tint, int size) {
        if (texture == null || size <= 0) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        try {
            Resolved resolved = resolve(mc, texture);
            if (resolved == null) {
                return null;
            }
            BufferedImage sheet;
            try (Resource opened = resolved.resource; InputStream in = opened.getInputStream()) {
                sheet = ImageIO.read(in);
            }
            if (sheet == null) {
                return null;
            }
            JsonObject animation = readAnimation(mc, resolved.mcmeta);
            if (animation == null) {
                return single(sheet, tint, size);
            }

            // 与原版 AnimationMetadataSection 的帧尺寸推导一致
            int frameW = animation.has("width") ? animation.get("width").getAsInt() : -1;
            int frameH = animation.has("height") ? animation.get("height").getAsInt() : -1;
            int frameTime = animation.has("frametime") ? Math.max(1, animation.get("frametime").getAsInt()) : 1;
            if (frameW <= 0 && frameH <= 0) {
                int square = Math.min(sheet.getWidth(), sheet.getHeight());
                frameW = square;
                frameH = square;
            } else if (frameW <= 0) {
                frameW = sheet.getWidth();
            } else if (frameH <= 0) {
                frameH = sheet.getHeight();
            }
            if (frameW <= 0 || frameH <= 0 || frameW > sheet.getWidth() || frameH > sheet.getHeight()) {
                return single(sheet, tint, size);
            }
            int cols = sheet.getWidth() / frameW;
            int rows = sheet.getHeight() / frameH;
            int frameCount = cols * rows;
            if (frameCount <= 1) {
                return single(sheet, tint, size);
            }

            List<Integer> indices = new ArrayList<>();
            List<Integer> times = new ArrayList<>();
            if (animation.has("frames") && animation.get("frames").isJsonArray()) {
                for (JsonElement element : animation.getAsJsonArray("frames")) {
                    int index;
                    int time = frameTime;
                    if (element.isJsonObject()) {
                        JsonObject frame = element.getAsJsonObject();
                        if (!frame.has("index")) {
                            return single(sheet, tint, size);
                        }
                        index = frame.get("index").getAsInt();
                        if (frame.has("time")) {
                            time = Math.max(1, frame.get("time").getAsInt());
                        }
                    } else {
                        index = element.getAsInt();
                    }
                    if (index < 0 || index >= frameCount) {
                        return single(sheet, tint, size);
                    }
                    indices.add(index);
                    times.add(time);
                }
            }
            if (indices.isEmpty()) {
                for (int i = 0; i < frameCount; i++) {
                    indices.add(i);
                    times.add(frameTime);
                }
            }

            List<BufferedImage> frames = new ArrayList<>();
            for (int index : indices) {
                int sx = (index % cols) * frameW;
                int sy = (index / cols) * frameH;
                BufferedImage part = sheet.getSubimage(sx, sy, frameW, frameH);
                frames.add(color(ImageUtil.fit(part, size), tint));
            }
            return new Layer(frames, times);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("流体贴图动画读取失败 {}: {}", texture.toString(), t.toString());
            return null;
        }
    }

    private static Layer single(BufferedImage sheet, int tint, int size) {
        BufferedImage frame = ImageUtil.fit(FluidIconRenderer.firstFrame(sheet), size);
        List<BufferedImage> frames = new ArrayList<>();
        frames.add(color(frame, tint));
        List<Integer> times = new ArrayList<>();
        times.add(1);
        return new Layer(frames, times);
    }

    private static BufferedImage color(BufferedImage image, int tint) {
        return tint == -1 ? image : FluidIconRenderer.applyTint(image, tint);
    }

    /** 依次尝试候选路径，返回第一个存在的资源及其 .mcmeta 位置。 */
    private static Resolved resolve(Minecraft mc, ResourceLocation texture) {
        for (ResourceLocation candidate : FluidIconRenderer.candidates(texture)) {
            try {
                Resource resource = mc.getResourceManager().getResource(candidate);
                if (resource != null) {
                    ResourceLocation mcmeta = new ResourceLocation(
                            candidate.getNamespace(), candidate.getPath() + ".mcmeta");
                    return new Resolved(resource, mcmeta);
                }
            } catch (java.io.IOException ignored) {
                // 该候选不可读，继续尝试下一个
            }
        }
        return null;
    }

    private static JsonObject readAnimation(Minecraft mc, ResourceLocation location) {
        try {
            Resource resource = mc.getResourceManager().getResource(location);
            if (resource == null) {
                return null;
            }
            String text;
            try (Resource opened = resource; InputStream in = opened.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
            JsonElement root = new JsonParser().parse(text);
            if (!root.isJsonObject()) {
                return null;
            }
            JsonElement animation = root.getAsJsonObject().get("animation");
            return animation != null && animation.isJsonObject() ? animation.getAsJsonObject() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class Resolved {
        final Resource resource;
        final ResourceLocation mcmeta;

        Resolved(Resource resource, ResourceLocation mcmeta) {
            this.resource = resource;
            this.mcmeta = mcmeta;
        }
    }

    /** 已缩放着色的帧序列 + 每帧持续 tick 数。 */
    private static final class Layer {
        final List<BufferedImage> frames;
        final List<Integer> times;

        Layer(List<BufferedImage> frames, List<Integer> times) {
            this.frames = frames;
            this.times = times;
        }
    }
}
