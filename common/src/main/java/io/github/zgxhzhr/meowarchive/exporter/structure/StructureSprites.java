package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.mojang.blaze3d.platform.NativeImage;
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
            ResourceLocation.withDefaultNamespace("textures/atlas/paintings.png");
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
                copy.setRGB(x, y, source.getPixel(left + x, top + y));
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

    /**
     * 1.21.10 起画作图集改由 AtlasManager 统一管理，原版不再公开变体到精灵的入口。
     * 返回空列表，交给 {@link #find} 按 UV 从画作图集里反查。
     */
    static List<TextureAtlasSprite> paintingSprites(Painting painting) {
        return List.of();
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
        var matches = new java.util.ArrayList<TextureAtlasSprite>();
        mc.getAtlasManager().forEach((name, atlas) -> {
            if (atlas.location().equals(location) && atlas instanceof AtlasAccess access) {
                matches.addAll(access.meowarchive$sprites().values());
            }
        });
        if (matches.isEmpty() && mc.getTextureManager().getTexture(location) instanceof TextureAtlas atlas
                && atlas instanceof AtlasAccess access) {
            matches.addAll(access.meowarchive$sprites().values());
        }
        return matches;
    }
}
