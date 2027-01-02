package io.github.zgxhzhr.meowarchive.exporter.mixin;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** 只读纹理管理器已注册的纹理表，避免 getTexture 在缺失时主动加载并缓存占位图。 */
@Mixin(value = TextureManager.class, remap = false)
public interface TextureManagerAccess {
    @Accessor("byPath")
    Map<ResourceLocation, AbstractTexture> meowarchive$textures();
}
