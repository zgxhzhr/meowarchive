package io.github.zgxhzhr.meowarchive.exporter.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 旧版模板结构件只有受保护字段，没有公开访问器。 */
@Mixin(TemplateStructurePiece.class)
public interface TemplatePieceAccess {
    @Accessor("template")
    StructureTemplate meowarchive$template();

    @Accessor("templatePosition")
    BlockPos meowarchive$templatePosition();

    @Accessor("placeSettings")
    StructurePlaceSettings meowarchive$placeSettings();
}
