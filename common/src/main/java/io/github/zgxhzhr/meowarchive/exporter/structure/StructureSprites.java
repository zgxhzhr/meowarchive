package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.mixin.AtlasAccess;
import io.github.zgxhzhr.meowarchive.exporter.mixin.SpriteAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.decoration.Painting;

import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 一次模型构建内反查动态图集。资源包重载后不能继续使用旧的精灵或 UV。 */
final class StructureSprites {
    private static final ResourceLocation PAINTINGS =
            new ResourceLocation("textures/atlas/paintings.png");
    private final Map<ResourceLocation, List<TextureAtlasSprite>> byAtlas = new HashMap<>();

    /** 直接复制游戏使用的帧，支持动态合成、裁切、换色以及没有对应 PNG 文件的精灵。 */
    static BufferedImage firstFrame(SpriteContents sprite) {
        if (!(sprite instanceof SpriteAccess access)) return null;
        NativeImage image = access.meowarchive$image();
        if (image == null) return null;
        int frame = image.getWidth() > sprite.width() || image.getHeight() > sprite.height()
                ? sprite.getUniqueFrames().findFirst().orElse(0) : 0;
        return copyFrame(image, sprite.width(), sprite.height(), frame);
    }

    static BufferedImage copyFrame(NativeImage source, int w, int h, int frame) {
        if (w <= 0 || h <= 0 || frame < 0 || w > source.getWidth() || h > source.getHeight()) return null;
        int columns = source.getWidth() / w;
        if (frame / columns >= source.getHeight() / h) return null;
        int left = frame % columns * w, top = frame / columns * h;
        BufferedImage copy = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int abgr = source.getPixelRGBA(left + x, top + y);
                int argb = (abgr & 0xFF00FF00) | ((abgr & 0xFF) << 16) | ((abgr >>> 16) & 0xFF);
                copy.setRGB(x, y, argb);
            }
        }
        return copy;
    }

    static ResourceLocation textureFile(ResourceLocation atlas, ResourceLocation name) {
        // paintings.json 的 directory source 使用空前缀，精灵名里没有 painting/。
        String folder = PAINTINGS.equals(atlas) ? "textures/painting/" : "textures/";
        String path = name.getPath();
        if (!path.startsWith("textures/")) path = folder + path;
        return name.withPath(path.endsWith(".png") ? path : path + ".png");
    }

    /** 先通过变体直接取得正面和框背，避免依赖加载器是否公开画的图集。 */
    static List<TextureAtlasSprite> paintingSprites(Painting painting) {
        var textures = Minecraft.getInstance().getPaintingTextures();
        return List.of(textures.get(painting.getVariant().value()), textures.getBackSprite());
    }

    TextureAtlasSprite find(ResourceLocation texture, float[] uv, List<TextureAtlasSprite> preferred) {
        for (TextureAtlasSprite sprite : preferred) {
            if (texture.equals(sprite.atlasLocation()) && contains(sprite, uv)) {
                return sprite;
            }
        }
        for (TextureAtlasSprite sprite : byAtlas.computeIfAbsent(texture, StructureSprites::loadSprites)) {
            if (contains(sprite, uv)) {
                return sprite;
            }
        }
        return null;
    }

    private static boolean contains(TextureAtlasSprite sprite, float[] uv) {
        for (int i = 0; i < 8; i += 2) {
            if (uv[i] < sprite.getU0() - 1e-6F || uv[i] > sprite.getU1() + 1e-6F
                    || uv[i + 1] < sprite.getV0() - 1e-6F || uv[i + 1] > sprite.getV1() + 1e-6F) {
                return false;
            }
        }
        return true;
    }

    private static List<TextureAtlasSprite> loadSprites(ResourceLocation location) {
        Minecraft mc = Minecraft.getInstance();
        try {
            TextureAtlas atlas = mc.getTextureManager().getTexture(location) instanceof TextureAtlas found
                    ? found : mc.getModelManager().getAtlas(location);
            if (atlas instanceof AtlasAccess access) {
                return List.copyOf(access.meowarchive$sprites().values());
            }
        } catch (RuntimeException | LinkageError missing) {
            // 可选 Mixin 注入失败时 instanceof 仍可能成立。缓存本次空结果，保留其他图集和方块。
            ExporterLog.LOG.debug("结构图集 {} 不可读，跳过相关面片", location, missing);
        }
        return List.of();
    }
}
