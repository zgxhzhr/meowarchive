package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.decoration.Painting;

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

    TextureAtlasSprite find(ResourceLocation texture, float[] uv, List<TextureAtlasSprite> preferred) {
        for (TextureAtlasSprite sprite : preferred) {
            if (texture.equals(sprite.atlas().location()) && contains(sprite, uv)) {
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
            Object texture = mc.getTextureManager().getTexture(location);
            atlas = texture instanceof TextureAtlas ? (TextureAtlas) texture : mc.getModelManager().getAtlas(location);
        } catch (RuntimeException missing) {
            // AtlasSet 对未注册的图集会抛异常。只跳过对应面，不能让整个结构失败。
            return java.util.Collections.emptyList();
        }
        if (atlas == null) {
            return java.util.Collections.emptyList();
        }
        // 加载器或资源包扩展可能用子类包装图集，先尝试无参 getter，再取映射表/字段。
        List<TextureAtlasSprite> viaMethods = new java.util.ArrayList<>();
        for (java.lang.reflect.Method method : atlas.getClass().getMethods()) {
            if (method.getParameterCount() != 0) continue;
            Class<?> returns = method.getReturnType();
            if (!Map.class.isAssignableFrom(returns) && !Iterable.class.isAssignableFrom(returns)) continue;
            try {
                method.setAccessible(true);
                Object value = method.invoke(atlas);
                if (value instanceof Map<?, ?>) {
                    for (Object element : ((Map<?, ?>) value).values()) {
                        if (element instanceof TextureAtlasSprite) viaMethods.add((TextureAtlasSprite) element);
                    }
                } else if (value instanceof Iterable<?>) {
                    for (Object element : (Iterable<?>) value) {
                        if (element instanceof TextureAtlasSprite) viaMethods.add((TextureAtlasSprite) element);
                    }
                }
            } catch (Throwable ignored) {
                // 换下一个候选方法
            }
            if (!viaMethods.isEmpty()) return viaMethods;
        }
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
