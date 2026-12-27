package io.github.zgxhzhr.meowarchive.exporter.mixin;

import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureEntityInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** 只读访问游戏已经解析、升级过的模板，避免为大结构重新生成整棵 NBT。 */
@Mixin(StructureTemplate.class)
public interface TemplateAccess {
    @Accessor("palettes")
    List<StructureTemplate.Palette> meowarchive$palettes();

    @Accessor("entityInfoList")
    List<StructureEntityInfo> meowarchive$entities();
}
