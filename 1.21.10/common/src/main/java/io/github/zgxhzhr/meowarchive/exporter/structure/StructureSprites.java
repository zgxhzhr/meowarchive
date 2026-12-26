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
            ResourceLocation.withDefaultNamespace("textures/atlas/paintings.png");
    private final Map<ResourceLocation, List<TextureAtlasSprite>> byAtlas = new HashMap<>();

    static ResourceLocation textureFile(ResourceLocation atlas, ResourceLocation name) {
        // paintings.json 的 directory source 使用空前缀，精灵名里没有 painting/。
        String folder = PAINTINGS.equals(atlas) ? "textures/painting/" : "textures/";
        return name.withPath(folder + name.getPath() + ".png");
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
        TextureAtlas atlas = null;
        try {
            if (mc.getTextureManager().getTexture(location) instanceof TextureAtlas found) {
                atlas = found;
            }
        } catch (Throwable ignored) {
            // 继续尝试 AtlasManager
        }
        if (atlas == null) {
            atlas = textureAtlas(mc, location);
        }
        if (atlas == null) {
            return List.of();
        }
        // 原版没有公开精灵集合。按字段类型找 texturesByName，兼容两个加载器的映射名。
        for (Field field : TextureAtlas.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || !Map.class.isAssignableFrom(field.getType())) {
                continue;
            }
            try {
                if (field.trySetAccessible() && field.get(atlas) instanceof Map<?, ?> map) {
                    var sprites = map.values().stream().filter(TextureAtlasSprite.class::isInstance)
                            .map(TextureAtlasSprite.class::cast).toList();
                    if (!sprites.isEmpty()) {
                        return sprites;
                    }
                }
            } catch (IllegalAccessException | SecurityException ignored) {
                // 继续检查其他候选字段。
            }
        }
        return List.of();
    }

    /** 1.21.10 起图集由 AtlasManager 管理，按签名反射取出对应图集。 */
    private static TextureAtlas textureAtlas(Minecraft mc, ResourceLocation location) {
        try {
            Object manager = mc.getAtlasManager();
            if (manager != null) {
                for (Field field : manager.getClass().getDeclaredFields()) {
                    if (!Map.class.isAssignableFrom(field.getType())) {
                        continue;
                    }
                    field.setAccessible(true);
                    Object raw = field.get(manager);
                    if (!(raw instanceof Map<?, ?> map)) {
                        continue;
                    }
                    Object entry = map.get(location);
                    if (entry == null) {
                        continue;
                    }
                    if (entry instanceof TextureAtlas atlas) {
                        return atlas;
                    }
                    for (java.lang.reflect.Method method : entry.getClass().getDeclaredMethods()) {
                        if (method.getParameterCount() == 0
                                && TextureAtlas.class.isAssignableFrom(method.getReturnType())) {
                            method.setAccessible(true);
                            Object atlas = method.invoke(entry);
                            if (atlas instanceof TextureAtlas found) {
                                return found;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // 没有 AtlasManager 或图集尚未加载
        }
        return null;
    }
}
