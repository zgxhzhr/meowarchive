package io.github.zgxhzhr.meowarchive.exporter.mixin;

import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureEntityInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(StructureTemplate.class)
public interface TemplateAccess {
    @Accessor("palettes")
    List<List<StructureBlockInfo>> meowarchive$palettes();

    @Accessor("entityInfoList")
    List<StructureEntityInfo> meowarchive$entities();
}
