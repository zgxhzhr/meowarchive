package io.github.zgxhzhr.meowarchive.exporter.mixin;

import com.mojang.datafixers.util.Either;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.feature.structures.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 单模板池元素没有公开模板位置访问器，只读读取它已解析的模板引用。 */
@Mixin(SinglePoolElement.class)
public interface SinglePoolElementAccess {
    @Accessor("template")
    Either<ResourceLocation, StructureTemplate> meowarchive$template();
}
