package io.github.zgxhzhr.meowarchive.exporter.mixin;

import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 1.14.4 的 Fabric API 还没有 WorldRenderEvents，这里在世界渲染（renderLevel）末尾
 * 插入选区模式的发光框线绘制。
 */
@Mixin(GameRenderer.class)
public class WorldRenderMixin {

    @Inject(method = "renderLevel", at = @At("TAIL"))
    private void meowarchive$afterLevel(float partialTicks, long finishTimeNano, CallbackInfo ci) {
        SelectionMode.renderWorldLast();
    }
}
