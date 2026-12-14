package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.List;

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
        if (!target.bucket.isEmpty()) {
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
        Minecraft mc = Minecraft.getInstance();
        try {
            BufferedImage source = null;
            for (ResourceLocation candidate : candidates(texture)) {
                Resource resource = firstResource(mc, candidate);
                if (resource == null) {
                    continue;
                }
                try (InputStream in = resource.getInputStream()) {
                    source = ImageIO.read(in);
                }
                if (source != null) {
                    break;
                }
            }
            if (source == null) {
                return null;
            }
            BufferedImage scaled = ImageUtil.fit(firstFrame(source), size);
            return tint == -1 ? scaled : applyTint(scaled, tint);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 1.17.1 的 ResourceManager 没有 getResource，只能从 getResources 列表里取第一个。 */
    static Resource firstResource(Minecraft mc, ResourceLocation location) {
        try {
            List<Resource> resources = mc.getResourceManager().getResources(location);
            return resources.isEmpty() ? null : resources.get(0);
        } catch (Throwable t) {
            return null;
        }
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
     * 平台返回的静止贴图通常是「纹理 id」而非资源路径
     * （如 minecraft:block/water_still），需要补 textures/ 前缀与 .png 后缀才能读到。
     */
    static ResourceLocation[] candidates(ResourceLocation texture) {
        String path = texture.getPath();
        boolean isAssetPath = path.startsWith("textures/");
        ResourceLocation withPrefix = new ResourceLocation(
                texture.getNamespace(),
                isAssetPath ? path : "textures/" + path + (path.endsWith(".png") ? "" : ".png"));
        ResourceLocation noExtension = new ResourceLocation(
                texture.getNamespace(), path.endsWith(".png") ? path.substring(0, path.length() - 4) : path);
        return new ResourceLocation[]{texture, withPrefix, noExtension};
    }

    /** 按流体着色做乘法，保留原贴图的明暗。 */
    static BufferedImage applyTint(BufferedImage image, int argb) {
        int tr = (argb >> 16) & 0xFF;
        int tg = (argb >> 8) & 0xFF;
        int tb = argb & 0xFF;
        int ta = (argb >>> 24) & 0xFF;
        BufferedImage out = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int p = image.getRGB(x, y);
                int a = ((p >>> 24) & 0xFF) * ta / 255;
                int r = ((p >> 16) & 0xFF) * tr / 255;
                int g = ((p >> 8) & 0xFF) * tg / 255;
                int b = (p & 0xFF) * tb / 255;
                out.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return out;
    }
}
