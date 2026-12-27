package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BlockEntityModelCaptureTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void registryMatchDoesNotOverrideAnEmptyPart() {
        // 与多格雕像的副格相同，注册类型匹配，但方块工厂明确不在这个状态创建实体。
        var state = Blocks.MOVING_PISTON.defaultBlockState();
        assertTrue(BlockEntityType.PISTON.isValid(state));
        assertTrue(BlockEntityModelCapture.capturePart(state, null).isEmpty());
        assertTrue(BlockEntityModelCapture.capturePart(state, new CompoundTag()).isEmpty());
        // capture 委托 capturePart：明确无实体时返回空表。
        assertTrue(BlockEntityModelCapture.capture(state, null).isEmpty());
    }

    @Test
    void recordedEntityAndUnrenderedBlocksStillAllowFallback() {
        var tag = new CompoundTag();
        tag.putString("id", "minecraft:piston");
        assertTrue(BlockEntityModelCapture.capturePart(Blocks.MOVING_PISTON.defaultBlockState(), tag).isPresent());
        assertTrue(BlockEntityModelCapture.capturePart(Blocks.CHEST.defaultBlockState(), null).isPresent());
        assertTrue(BlockEntityModelCapture.capturePart(Blocks.STONE.defaultBlockState(), null).isPresent());
        // 普通方块没有实体记录时返回空表但可回退，不扫描实体注册表。
        assertTrue(BlockEntityModelCapture.capture(Blocks.STONE.defaultBlockState(), null).isEmpty());
    }
}
