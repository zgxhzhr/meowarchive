package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.block.Block;
import net.minecraft.block.BlockPane;
import net.minecraft.block.BlockStainedGlassPane;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.item.EnumDyeColor;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class StructurePaneConnectionsTest {
    /** 测试用铁栏杆式玻璃板：不依赖 Forge 启动环境，连接规则与 BlockPane 完全一致。 */
    private static final class TestPane extends BlockPane {
        TestPane() {
            super(Material.iron, true);
        }
    }

    private static IBlockState[] resolve(IBlockState[] palette, int sx, int sy, int sz,
                                         int[] positions, int[] states) {
        List<Integer> posList = new ArrayList<>();
        List<Integer> stateList = new ArrayList<>();
        for (int i = 0; i < states.length; i++) {
            posList.add(positions[i * 3]);
            posList.add(positions[i * 3 + 1]);
            posList.add(positions[i * 3 + 2]);
            stateList.add(states[i]);
        }
        return StructureCapture.resolveTemplateStates(Arrays.asList(palette), posList, stateList, sx, sy, sz);
    }

    @Test
    public void templateConnectionsUseFinalNeighboursAndKeepOtherProperties() {
        BlockStainedGlassPane panes = new BlockStainedGlassPane();
        Block stone = new Block(Material.rock);
        IBlockState red = panes.getDefaultState().withProperty(BlockStainedGlassPane.COLOR, EnumDyeColor.RED);
        IBlockState blue = panes.getDefaultState().withProperty(BlockStainedGlassPane.COLOR, EnumDyeColor.BLUE);
        IBlockState[] palette = {red, stone.getDefaultState(), blue};
        // 3x1x3：中心 (1,0,1)，东侧石头 (2,0,1)，北侧红 (1,0,0)，南侧蓝 (1,0,2)
        int[] positions = {
                1, 0, 1,
                2, 0, 1,
                1, 0, 0,
                1, 0, 2
        };
        int[] states = {0, 1, 0, 2};
        IBlockState[] placed = resolve(palette, 3, 1, 3, positions, states);

        IBlockState center = placed[0];
        assertTrue(center.getBlock() instanceof BlockPane);
        assertEquals(EnumDyeColor.RED, center.getValue(BlockStainedGlassPane.COLOR));
        assertEquals(Boolean.TRUE, center.getValue(BlockPane.NORTH));
        assertEquals(Boolean.TRUE, center.getValue(BlockPane.EAST));
        assertEquals(Boolean.TRUE, center.getValue(BlockPane.SOUTH));
        assertEquals(Boolean.FALSE, center.getValue(BlockPane.WEST));

        assertEquals(stone.getDefaultState(), placed[1]);

        IBlockState north = placed[2];
        assertEquals(EnumDyeColor.RED, north.getValue(BlockStainedGlassPane.COLOR));
        assertEquals(Boolean.TRUE, north.getValue(BlockPane.SOUTH));
        assertEquals(Boolean.FALSE, north.getValue(BlockPane.NORTH));
        assertEquals(Boolean.FALSE, north.getValue(BlockPane.WEST));

        IBlockState south = placed[3];
        assertEquals(EnumDyeColor.BLUE, south.getValue(BlockStainedGlassPane.COLOR));
        assertEquals(Boolean.TRUE, south.getValue(BlockPane.NORTH));
        assertEquals(Boolean.FALSE, south.getValue(BlockPane.SOUTH));
        assertEquals(Boolean.FALSE, south.getValue(BlockPane.EAST));
    }

    @Test
    public void templateClearsStaleConnectionsAndTreatsOutsideAsAir() {
        TestPane pane = new TestPane();
        Block stone = new Block(Material.rock);
        IBlockState stale = pane.getDefaultState()
                .withProperty(BlockPane.NORTH, Boolean.TRUE)
                .withProperty(BlockPane.EAST, Boolean.TRUE)
                .withProperty(BlockPane.SOUTH, Boolean.TRUE)
                .withProperty(BlockPane.WEST, Boolean.TRUE);
        IBlockState[] palette = {stale, stone.getDefaultState()};
        // 4x1x1：x0 与石头之间隔一格空气，x2 东侧紧邻石头
        int[] positions = {
                0, 0, 0,
                2, 0, 0,
                3, 0, 0
        };
        int[] states = {0, 0, 1};
        IBlockState[] placed = resolve(palette, 4, 1, 1, positions, states);

        IBlockState isolated = placed[0];
        assertEquals(Boolean.FALSE, isolated.getValue(BlockPane.NORTH));
        assertEquals(Boolean.FALSE, isolated.getValue(BlockPane.EAST));
        assertEquals(Boolean.FALSE, isolated.getValue(BlockPane.SOUTH));
        assertEquals(Boolean.FALSE, isolated.getValue(BlockPane.WEST));

        IBlockState attached = placed[1];
        assertEquals(Boolean.TRUE, attached.getValue(BlockPane.EAST));
        assertEquals(Boolean.FALSE, attached.getValue(BlockPane.NORTH));
        assertEquals(Boolean.FALSE, attached.getValue(BlockPane.SOUTH));
        assertEquals(Boolean.FALSE, attached.getValue(BlockPane.WEST));

        assertEquals(stone.getDefaultState(), placed[2]);
    }
}
