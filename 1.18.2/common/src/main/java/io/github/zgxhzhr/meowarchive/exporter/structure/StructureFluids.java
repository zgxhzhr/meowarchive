package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

/** 流体与方块模型的分工。含水楼梯、植物等需要同时保留自身模型。 */
final class StructureFluids {
    private StructureFluids() {
    }

    static boolean fluidOnly(BlockState state) {
        return state.getBlock() instanceof LiquidBlock || state.getBlock() instanceof BubbleColumnBlock;
    }

    static boolean waterOverlay(BlockState neighbor) {
        return neighbor.getBlock() instanceof HalfTransparentBlock || neighbor.getBlock() instanceof LeavesBlock;
    }

    static boolean waterTexture(ResourceLocation id) {
        if (!id.getNamespace().equals("minecraft")) return false;
        return switch (id.getPath()) {
            case "block/water_still", "block/water_flow", "block/water_overlay" -> true;
            default -> false;
        };
    }

    static int tint(Fluid fluid, int argb) {
        // 带不透明 alpha 的 ARGB 通常也是负数，不能用符号判断平台有没有返回水色。
        if ((argb & 0xFFFFFF) != 0xFFFFFF) {
            return (argb >>> 24) == 0 ? argb | 0xFF000000 : argb;
        }
        return fluid.isSame(Fluids.WATER) ? 0xFF3F76E4 : -1;
    }

    static ResourceLocation stillTexture(Fluid fluid) {
        // 原版流动水和岩浆没有 flowing_water_still / flowing_lava_still 资源。
        if (fluid.isSame(Fluids.WATER)) {
            return new ResourceLocation("block/water_still");
        }
        if (fluid.isSame(Fluids.LAVA)) {
            return new ResourceLocation("block/lava_still");
        }
        ResourceLocation key = Registry.FLUID.getKey(fluid);
        return new ResourceLocation(key.getNamespace(), "block/" + key.getPath() + "_still");
    }
}
