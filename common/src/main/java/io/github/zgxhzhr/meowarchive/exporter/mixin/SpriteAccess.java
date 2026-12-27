package io.github.zgxhzhr.meowarchive.exporter.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 图集拼接前实际使用的精灵像素，所有权始终属于游戏。 */
@Mixin(TextureAtlasSprite.class)
public interface SpriteAccess {
    @Accessor("mainImage")
    NativeImage[] meowarchive$images();
}
