package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.mixin.AtlasAccess;
import io.github.zgxhzhr.meowarchive.exporter.mixin.SpriteAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.decoration.Painting;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 一次模型构建内反查动态图集。资源包重载后不能继续使用旧的精灵或 UV。 */
final class StructureSprites {
    private static final ResourceLocation PAINTINGS =
            new ResourceLocation("textures/atlas/paintings.png");
    private final Map<ResourceLocation, List<TextureAtlasSprite>> byAtlas = new HashMap<>();

    /** 直接复制游戏使用的帧，支持动态合成、裁切、换色以及没有对应 PNG 文件的精灵。 */
    static BufferedImage firstFrame(TextureAtlasSprite sprite) {
        if (sprite == null) {
            return null;
        }
        NativeImage[] images = null;
        if (sprite instanceof SpriteAccess) {
            images = ((SpriteAccess) sprite).meowarchive$images();
        }
        // Forge 没有 Mixin，SpriteAccess 不会注入；沿类继承链反射主帧字段。
        if (images == null || images.length == 0 || images[0] == null) {
            images = reflectedImages(sprite);
        }
        if (images == null || images.length == 0 || images[0] == null) {
            return null;
        }
        int width = sprite.getWidth();
        int height = sprite.getHeight();
        if (width <= 0 || height <= 0) {
            return null;
        }
        return copyFrame(images[0], width, height, 0);
    }

    static NativeImage[] reflectedImages(TextureAtlasSprite sprite) {
        try {
            Object value = StructureReflection.readField(sprite, "mainImage");
            if (value instanceof NativeImage[]) {
                return (NativeImage[]) value;
            }
        } catch (Throwable failure) {
            ExporterLog.LOG.debug("无法反射读取精灵主帧 {}", sprite.getName(), failure);
        }
        return null;
    }

    static BufferedImage copyFrame(NativeImage source, int w, int h, int frame) {
        if (w <= 0 || h <= 0 || frame < 0 || w > source.getWidth() || h > source.getHeight()) {
            return null;
        }
        int columns = source.getWidth() / w;
        if (columns <= 0 || frame / columns >= source.getHeight() / h) {
            return null;
        }
        int left = frame % columns * w;
        int top = frame / columns * h;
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
        return new ResourceLocation(name.getNamespace(), folder + name.getPath() + ".png");
    }

    /** 先通过变体直接取得正面和框背，避免依赖加载器是否公开画的图集。 */
    static List<TextureAtlasSprite> paintingSprites(Painting painting) {
        net.minecraft.client.resources.PaintingTextureManager textures = Minecraft.getInstance().getPaintingTextures();
        return java.util.Arrays.asList(textures.get(painting.motive), textures.getBackSprite());
    }

    /** 1.14.4 的精灵不暴露所属图集，用画的图集映射表反查，其余按方块图集处理。 */
    static ResourceLocation atlasOf(TextureAtlasSprite sprite) {
        try {
            Object holder = Minecraft.getInstance().getPaintingTextures();
            for (Class<?> type = holder.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) continue;
                    if (!TextureAtlas.class.isAssignableFrom(field.getType())) continue;
                    field.setAccessible(true);
                    Object atlas = field.get(holder);
                    if (atlas == null) continue;
                    Object map = StructureReflection.readField(atlas, "texturesByName");
                    if (map instanceof Map<?, ?> && ((Map<?, ?>) map).containsValue(sprite)) {
                        return PAINTINGS;
                    }
                }
            }
        } catch (Throwable ignored) {
            // 拿不到画的图集时按方块图集拼贴图路径
        }
        return TextureAtlas.LOCATION_BLOCKS;
    }

    TextureAtlasSprite find(ResourceLocation texture, float[] uv, List<TextureAtlasSprite> preferred) {
        for (TextureAtlasSprite sprite : preferred) {
            if (texture.equals(atlasOf(sprite)) && contains(sprite, uv)) {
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
        TextureAtlas atlas;
        try {
            // 1.14.4 的 TextureManager 只暴露 TextureObject，没有 ModelManager#getAtlas
            Object texture = mc.getTextureManager().getTexture(location);
            if (texture instanceof TextureAtlas) {
                atlas = (TextureAtlas) texture;
            } else if (TextureAtlas.LOCATION_BLOCKS.equals(location)) {
                atlas = mc.getTextureAtlas();
            } else {
                atlas = null;
            }
        } catch (RuntimeException missing) {
            // AtlasSet 对未注册的图集会抛异常。只跳过对应面，不能让整个结构失败。
            return java.util.Collections.emptyList();
        }
        if (atlas == null) {
            return java.util.Collections.emptyList();
        }
        if (atlas instanceof AtlasAccess) {
            return new java.util.ArrayList<>(((AtlasAccess) atlas).meowarchive$sprites().values());
        }
        // 加载器或资源包扩展可能用子类包装图集，优先取映射表，再尝试精灵列表。
        List<TextureAtlasSprite> fallback = java.util.Collections.emptyList();
        for (Class<?> type = atlas.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                boolean map = Map.class.isAssignableFrom(field.getType());
                if (!map && !Iterable.class.isAssignableFrom(field.getType())) continue;
                try {
                    field.setAccessible(true);
                    Object value = field.get(atlas);
                    if (value instanceof Map<?, ?>) value = ((Map<?, ?>) value).values();
                    if (!(value instanceof Iterable<?>)) continue;
                    List<TextureAtlasSprite> sprites = new java.util.ArrayList<>();
                    for (Object element : (Iterable<?>) value) {
                        if (element instanceof TextureAtlasSprite) sprites.add((TextureAtlasSprite) element);
                    }
                    if (map && !sprites.isEmpty()) return sprites;
                    if (sprites.size() > fallback.size()) fallback = sprites;
                } catch (IllegalAccessException | RuntimeException ignored) {
                    // 继续检查其他候选字段。
                }
            }
        }
        return fallback;
    }
}
