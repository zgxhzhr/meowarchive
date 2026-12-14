package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;

/**
 * 流体图标。主图标是单面流动纹理（流动贴图优先，缺失时退回静止贴图，再退回桶物品）；
 * 另外保留一份平面静止图（静止贴图优先，缺失时退回桶物品）。
 */
public final class FluidIconRenderer {
    private FluidIconRenderer() {
    }

    /** 单面流动图标：流动贴图优先，缺失/全透明时返回 null（由调用方退回平面图）。 */
    public static BufferedImage renderFlowing(Target target, int size) {
        BufferedImage flowing = loadTexture(
                target.flowingTexture != null ? target.flowingTexture : target.stillTexture,
                target.fluidColor, size);
        if (flowing != null && !ImageUtil.blank(flowing)) {
            target.fluidIconSource = "flowing";
            return flowing;
        }
        target.fluidIconSource = "";
        return null;
    }

    /** 平面图标：静止贴图优先，缺失/全透明时退回对应桶物品。 */
    public static BufferedImage renderFlat(Target target, int size) {
        BufferedImage still = loadTexture(target.stillTexture, target.fluidColor, size);
        if (still != null && !ImageUtil.blank(still)) {
            target.fluidStillIconSource = "texture";
            return still;
        }
        if (target.bucket != null && target.bucket.getItem() != null) {
            BufferedImage bucket = ItemIconRenderer.render(target.bucket, size);
            if (bucket != null && !ImageUtil.blank(bucket)) {
                target.fluidStillIconSource = "bucket";
                return bucket;
            }
        }
        target.fluidStillIconSource = "";
        return null;
    }

    /** 读取贴图：补全资源路径 → 取动画首帧 → 缩放到目标尺寸 → 着色。 */
    private static BufferedImage loadTexture(ResourceLocation texture, int tint, int size) {
        if (texture == null) {
            return null;
        }
        try {
            BufferedImage source = read(texture);
            if (source == null) {
                return null;
            }
            BufferedImage scaled = ImageUtil.fit(firstFrame(source), size);
            return tint == -1 ? scaled : applyTint(scaled, tint);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 依次尝试候选路径，返回第一个能读到的贴图。 */
    static BufferedImage read(ResourceLocation texture) {
        Minecraft mc = Minecraft.getMinecraft();
        IResourceManager manager = mc.getResourceManager();
        for (ResourceLocation candidate : candidates(texture)) {
            IResource resource;
            try {
                resource = manager.getResource(candidate);
            } catch (Throwable e) {
                continue;
            }
            if (resource == null) {
                continue;
            }
            InputStream in = null;
            try {
                in = resource.getInputStream();
                BufferedImage image = ImageIO.read(in);
                if (image != null) {
                    return image;
                }
            } catch (Throwable ignored) {
                // 该候选读不到，继续试下一个
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    /**
     * 流体静止贴图多为动画长条（如 16x6400 = 400 帧，或横向 interlace），
     * 直接缩放会把所有帧压成条纹，这里只取第一帧。
     */
    static BufferedImage firstFrame(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (h > w && h % w == 0) {
            return src.getSubimage(0, 0, w, w);
        }
        if (w > h && w % h == 0) {
            return src.getSubimage(0, 0, h, h);
        }
        return src;
    }

    /**
     * 流体静止贴图可能是「纹理 id」（如 tinker:liquid_gold，缺 textures/ 与 blocks/ 前缀），
     * 也可能是已带前缀的资源路径（如 tinker:textures/blocks/liquid_gold.png）。
     * 先归一化去掉扩展名与 textures/ 前缀，再穷举 textures/、textures/blocks/、textures/items/
     * 等常见落点，取第一个能读到的——避免把已有 textures/ 再拼一次导致 blocks/ 候选永远落空。
     */
    static ResourceLocation[] candidates(ResourceLocation texture) {
        String domain = texture.getResourceDomain();
        String raw = texture.getResourcePath();
        String base = raw;
        if (base.endsWith(".png")) {
            base = base.substring(0, base.length() - 4);
        }
        if (base.startsWith("textures/")) {
            base = base.substring("textures/".length());
        }
        java.util.LinkedHashSet<ResourceLocation> out = new java.util.LinkedHashSet<>();
        out.add(texture);
        if (!raw.isEmpty()) {
            out.add(new ResourceLocation(domain, raw));
        }
        if (!base.isEmpty()) {
            out.add(new ResourceLocation(domain, "textures/" + base + ".png"));
            out.add(new ResourceLocation(domain, "textures/blocks/" + base + ".png"));
            out.add(new ResourceLocation(domain, "textures/items/" + base + ".png"));
            out.add(new ResourceLocation(domain, base + ".png"));
            out.add(new ResourceLocation(domain, "textures/" + base));
            out.add(new ResourceLocation(domain, base));
        }
        return out.toArray(new ResourceLocation[0]);
    }

    /** 按流体着色做乘法，保留原贴图的明暗。 */
    static BufferedImage applyTint(BufferedImage image, int argb) {
        int tr = (argb >> 16) & 0xFF;
        int tg = (argb >> 8) & 0xFF;
        int tb = argb & 0xFF;
        BufferedImage out = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int p = image.getRGB(x, y);
                int a = (p >>> 24) & 0xFF;
                int r = ((p >> 16) & 0xFF) * tr / 255;
                int g = ((p >> 8) & 0xFF) * tg / 255;
                int b = (p & 0xFF) * tb / 255;
                out.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return out;
    }
}
