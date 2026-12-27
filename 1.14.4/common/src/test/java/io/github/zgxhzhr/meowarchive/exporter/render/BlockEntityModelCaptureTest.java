package io.github.zgxhzhr.meowarchive.exporter.render;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockEntityModelCaptureTest {
    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
    }

    /**
     * 模拟 Forge 在 BlockState 上注入的按状态钩子。Fabric 的 BlockState 没有这两个方法，
     * 因此用同名公有方法让反射入口沿继承链找到它们。
     */
    static final class FakeState extends BlockState {
        private final boolean hasEntity;
        private final Object entity;
        private final boolean throwOnCreate;

        FakeState(Block block, boolean hasEntity, Object entity, boolean throwOnCreate) {
            super(block, block.defaultBlockState().getValues());
            this.hasEntity = hasEntity;
            this.entity = entity;
            this.throwOnCreate = throwOnCreate;
        }

        public boolean hasTileEntity() {
            return hasEntity;
        }

        public Object createTileEntity(Object world) {
            if (throwOnCreate) {
                throw new IllegalStateException("factory failure");
            }
            return entity;
        }
    }

    private static CompoundTag recordedEntityTag() {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "minecraft:chest");
        return tag;
    }

    @Test
    void vertexCaptureStaysUnavailableInThisVersion() {
        assertEquals(Collections.emptyList(), BlockEntityModelCapture.capture(Blocks.CHEST.defaultBlockState(), null));
        assertEquals(Collections.emptyList(), BlockEntityModelCapture.capture((net.minecraft.world.level.block.entity.BlockEntity) null));
    }

    @Test
    void noStateHookKeepsExistingFallbackForChestAndOrdinaryBlocks() {
        // Fabric / 原版 1.14.4 只有不带方块状态的工厂，不能把“没有 NBT”误判为明确为空。
        assertTrue(BlockEntityModelCapture.capturePart(Blocks.CHEST.defaultBlockState(), null).isPresent());
        assertTrue(BlockEntityModelCapture.capturePart(Blocks.CHEST.defaultBlockState(), new CompoundTag()).isPresent());
        assertTrue(BlockEntityModelCapture.capturePart(Blocks.STONE.defaultBlockState(), null).isPresent());
        assertTrue(BlockEntityModelCapture.capturePart(null, null).isPresent());
    }

    @Test
    void stateHookThatDeclinesEntitySkipsProjectionAndParticleFallback() {
        // 与多格雕像副格等价：注册类型仍是箱子类方块，但该状态明确不创建实体。
        FakeState subState = new FakeState(Blocks.CHEST, false, null, false);
        assertFalse(BlockEntityModelCapture.capturePart(subState, null, new Object()).isPresent());
        assertFalse(BlockEntityModelCapture.capturePart(subState, new CompoundTag(), new Object()).isPresent());
        // 带实体 ID 的记录仍允许按注册类型恢复。
        assertTrue(BlockEntityModelCapture.capturePart(subState, recordedEntityTag(), new Object()).isPresent());
        // 普通方块没有实体钩子时仍保留原有粒子/模型回退。
        FakeState stone = new FakeState(Blocks.STONE, false, null, false);
        assertTrue(BlockEntityModelCapture.capturePart(stone, null, new Object()).isPresent());
    }

    @Test
    void stateFactoryReturningNullIsExplicitEmptyUnlessEntityRecordExists() {
        FakeState state = new FakeState(Blocks.CHEST, true, null, false);
        assertFalse(BlockEntityModelCapture.capturePart(state, null, new Object()).isPresent());
        assertFalse(BlockEntityModelCapture.capturePart(state, new CompoundTag(), new Object()).isPresent());
        assertTrue(BlockEntityModelCapture.capturePart(state, recordedEntityTag(), new Object()).isPresent());
    }

    @Test
    void stateFactoryThatCreatesEntityOrThrowsStillAllowsFallback() {
        FakeState created = new FakeState(Blocks.CHEST, true, new ChestBlockEntity(), false);
        assertTrue(BlockEntityModelCapture.capturePart(created, null, new Object()).isPresent());
        // 没有客户端世界时无法调用工厂，也不能把它当成明确为空。
        assertTrue(BlockEntityModelCapture.capturePart(created, null, null).isPresent());

        FakeState failed = new FakeState(Blocks.CHEST, true, null, true);
        assertTrue(BlockEntityModelCapture.capturePart(failed, null, new Object()).isPresent());
    }
}
