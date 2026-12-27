package io.github.zgxhzhr.meowarchive.exporter.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** 动态方块实体和画作的渲染数据只有图集位置和 UV，需要按范围找回对应精灵。 */
@Mixin(TextureAtlas.class)
public interface AtlasAccess {
    @Accessor("texturesByName")
    Map<ResourceLocation, TextureAtlasSprite> meowarchive$sprites();
}
