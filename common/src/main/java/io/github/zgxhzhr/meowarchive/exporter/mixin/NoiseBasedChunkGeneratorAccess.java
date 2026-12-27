package io.github.zgxhzhr.meowarchive.exporter.mixin;

import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 读取 1.18.2 生成器内部持有的噪声设置，用于内存地形的同等重建。 */
@Mixin(NoiseBasedChunkGenerator.class)
public interface NoiseBasedChunkGeneratorAccess {
    @Accessor("settings")
    Holder<NoiseGeneratorSettings> meowarchive$settings();
}
