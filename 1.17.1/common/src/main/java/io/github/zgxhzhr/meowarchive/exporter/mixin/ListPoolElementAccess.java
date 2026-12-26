package io.github.zgxhzhr.meowarchive.exporter.mixin;

import net.minecraft.world.level.levelgen.feature.structures.ListPoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructurePoolElement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** 列表池元素没有公开子元素访问器，只读读取已解析的子元素。 */
@Mixin(ListPoolElement.class)
public interface ListPoolElementAccess {
    @Accessor("elements")
    List<StructurePoolElement> meowarchive$elements();
}
