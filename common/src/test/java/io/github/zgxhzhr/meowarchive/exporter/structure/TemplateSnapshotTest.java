package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.mixin.TemplateAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureEntityInfo;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.FileNotFoundException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class TemplateSnapshotTest {
    private static final ResourceLocation ID = new ResourceLocation("test", "assembly");

    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
    }

    // JUnit 没有加载器，用原版 filterBlocks 传出的同一份调色板模拟只读访问接口。
    static class Fixture extends StructureTemplate implements TemplateAccess {
        private List<List<StructureBlockInfo>> palettes;

        @Override
        public List<List<StructureBlockInfo>> meowarchive$palettes() {
            filterBlocks(BlockPos.ZERO, new StructurePlaceSettings() {
                @Override
                public List<StructureBlockInfo> getPalette(List<List<StructureBlockInfo>> values, BlockPos pos) {
                    palettes = values;
                    return super.getPalette(values, pos);
                }
            }, Blocks.STRUCTURE_VOID);
            return palettes;
        }

        @Override
        public List<StructureEntityInfo> meowarchive$entities() {
            return Collections.emptyList();
        }
    }

    @Test
    void vanillaShipwreckWithoutServerLevel() throws Exception {
        InputStream stream = getClass().getResourceAsStream("/data/minecraft/structures/shipwreck/with_mast.nbt");
        assertNotNull(stream);
        try {
            Fixture template = new Fixture();
            template.load(NbtIo.readCompressed(stream));
            TemplateSnapshot.Part part = TemplateSnapshot.read(ID, template,
                    new BlockPos(16384, 0, 16384), new StructurePlaceSettings(), false);
            StructureData data = compose(part);
            assertEquals(template.getSize().getX(), data.sizeX);
            assertTrue(data.nonAirCount > 100);
            assertFalse(data.blockEntities.isEmpty());
            assertArrayEquals(data.cells, compose(part).cells);
            for (net.minecraft.world.level.block.state.BlockState state : data.states) {
                assertNotSame(Blocks.STRUCTURE_BLOCK, state.getBlock());
            }
        } finally {
            stream.close();
        }
    }

    private static StructureData compose(TemplateSnapshot.Part... parts) {
        return TemplateSnapshot.compose(ID, Arrays.asList(parts), "pieces");
    }

    @Test
    void rotationAffectsCoordinatesStateJigsawAndPainting() throws Exception {
        CompoundTag chest = new CompoundTag();
        chest.putString("id", "minecraft:chest");
        chest.putInt("x", 999);
        CompoundTag joint = new CompoundTag();
        joint.putString("final_state", "minecraft:oak_stairs[facing=east]");
        CompoundTag painting = new CompoundTag();
        painting.putString("id", "minecraft:painting");
        painting.putByte("facing", (byte) Direction.NORTH.get2DDataValue());
        StructurePlaceSettings settings = new StructurePlaceSettings().setRotation(Rotation.CLOCKWISE_90);
        TemplateSnapshot.Part part = new TemplateSnapshot.Part(new BlockPos(-7, 8, 9), settings,
                new BoundingBox(-7, 8, 9, -7, 8, 10),
                Arrays.asList(new StructureBlockInfo(BlockPos.ZERO, Blocks.CHEST.defaultBlockState(), chest),
                        new StructureBlockInfo(BlockPos.ZERO.east(), Blocks.JIGSAW_BLOCK.defaultBlockState(), joint)),
                Collections.singletonList(new StructureEntityInfo(new Vec3(1.25, 0.5, 0.25),
                        BlockPos.ZERO, painting)), false);
        StructureData data = compose(part);
        assertEquals(2, data.nonAirCount);
        assertEquals(Direction.SOUTH, data.states.get(data.cells[1]).getValue(BlockStateProperties.HORIZONTAL_FACING));
        assertEquals(0, data.blockEntities.get(0).getInt("x"));
        assertEquals(999, chest.getInt("x"));
        StructureData.EntitySnap snap = data.entities.get(0);
        assertEquals(0.75, snap.x);
        assertEquals(1.25, snap.z);
        assertEquals(Direction.EAST.get2DDataValue(),
                TagParser.parseTag(snap.nbt).getByte("facing") & 0xff);
        assertFalse(painting.contains("Pos"));
    }

    @Test
    void overlayClearsOldTileOnlyWhereAirIsExplicit() {
        BoundingBox box = new BoundingBox(0, 0, 0, 1, 0, 0);
        StructurePlaceSettings settings = new StructurePlaceSettings();
        StructureBlockInfo chest = new StructureBlockInfo(BlockPos.ZERO,
                Blocks.CHEST.defaultBlockState(), new CompoundTag());
        TemplateSnapshot.Part first = new TemplateSnapshot.Part(BlockPos.ZERO, settings, box,
                Arrays.asList(chest, new StructureBlockInfo(BlockPos.ZERO.east(),
                        Blocks.WATER.defaultBlockState(), null)), Collections.<StructureEntityInfo>emptyList(), false);
        List<StructureBlockInfo> overlay = Arrays.asList(
                new StructureBlockInfo(BlockPos.ZERO, Blocks.AIR.defaultBlockState(), null),
                new StructureBlockInfo(BlockPos.ZERO.east(), Blocks.STRUCTURE_VOID.defaultBlockState(), null));
        TemplateSnapshot.Part second = new TemplateSnapshot.Part(BlockPos.ZERO, settings, box,
                overlay, Collections.<StructureEntityInfo>emptyList(), false);
        StructureData result = compose(first, second);
        assertEquals(1, result.nonAirCount);
        assertTrue(result.blockEntities.isEmpty());
        assertEquals(-1, result.cells[0]);
        assertEquals(Blocks.WATER, result.states.get(result.cells[1]).getBlock());
        TemplateSnapshot.Part legacy = new TemplateSnapshot.Part(BlockPos.ZERO, settings, box,
                overlay, Collections.<StructureEntityInfo>emptyList(), true);
        assertEquals(2, compose(first, legacy).nonAirCount);
        assertEquals(1, compose(first).blockEntities.size());
    }

    private static final ResourceManager ASSETS = new ResourceManager() {
        @Override
        public Set<String> getNamespaces() {
            return Collections.singleton("minecraft");
        }

        @Override
        public Resource getResource(ResourceLocation location) throws java.io.IOException {
            String path = "/assets/" + location.getNamespace() + "/" + location.getPath();
            final InputStream stream = TemplateSnapshotTest.class.getResourceAsStream(path);
            if (stream == null) {
                throw new FileNotFoundException(path);
            }
            return new Resource() {
                @Override
                public ResourceLocation getLocation() {
                    return location;
                }

                @Override
                public InputStream getInputStream() {
                    return stream;
                }

                @Override
                public <T> T getMetadata(net.minecraft.server.packs.metadata.MetadataSectionSerializer<T> serializer) {
                    return null;
                }

                @Override
                public String getSourceName() {
                    return "test";
                }

                @Override
                public void close() throws java.io.IOException {
                    stream.close();
                }
            };
        }

        @Override
        public boolean hasResource(ResourceLocation location) {
            return TemplateSnapshotTest.class.getResource(
                    "/assets/" + location.getNamespace() + "/" + location.getPath()) != null;
        }

        @Override
        public List<Resource> getResources(ResourceLocation location) {
            return Collections.emptyList();
        }

        @Override
        public Collection<ResourceLocation> listResources(String path, Predicate<String> filter) {
            return Collections.emptyList();
        }

        @Override
        public void add(net.minecraft.server.packs.Pack pack) {
        }
    };

    @Test
    void vanillaAssetsProduceGeometryAndStandaloneFilesWithoutClient(@TempDir Path output) throws Exception {
        List<StructureBlockInfo> blocks = new ArrayList<>();
        blocks.add(new StructureBlockInfo(BlockPos.ZERO, Blocks.NETHERRACK.defaultBlockState(), null));
        blocks.add(new StructureBlockInfo(BlockPos.ZERO.east(), Blocks.OAK_LOG.defaultBlockState(), null));
        TemplateSnapshot.Part part = new TemplateSnapshot.Part(BlockPos.ZERO, new StructurePlaceSettings(),
                new BoundingBox(0, 0, 0, 1, 0, 0), blocks, Collections.<StructureEntityInfo>emptyList(), false);
        StructureModelBuilder.Result result = StructureModelBuilder.fromResources(compose(part), ASSETS);
        assertNotNull(result);
        assertEquals(2, result.json.get("resourceModels").getAsInt());
        for (com.google.gson.JsonElement entry : result.json.getAsJsonArray("states")) {
            assertEquals(6 * 23, entry.getAsJsonObject().getAsJsonArray("q").size());
        }
        Path html = output.resolve("preview.html");
        Path json = output.resolve("preview.json");
        StructureHtmlWriter.write(html, json, result);
        assertTrue(new String(Files.readAllBytes(html), java.nio.charset.StandardCharsets.UTF_8).contains("id=\"blob\""));
        assertTrue(new String(Files.readAllBytes(json), java.nio.charset.StandardCharsets.UTF_8)
                .contains("data:image/png;base64,"));
    }

    @Test
    void heightIndependentOfWorldAndEnforcesVolumeBeforeAllocation() {
        List<StructureBlockInfo> blocks = Collections.singletonList(
                new StructureBlockInfo(new BlockPos(0, 500, 0), Blocks.STONE.defaultBlockState(), null));
        TemplateSnapshot.Part part = new TemplateSnapshot.Part(BlockPos.ZERO, new StructurePlaceSettings(),
                new BoundingBox(0, 0, 0, 0, 500, 0), blocks, Collections.<StructureEntityInfo>emptyList(), false);
        assertEquals(0, compose(part).cells[500]);
        TemplateSnapshot.Part invalid = new TemplateSnapshot.Part(BlockPos.ZERO, new StructurePlaceSettings(),
                new BoundingBox(Integer.MIN_VALUE, 0, 0, Integer.MAX_VALUE, 500, 0), blocks,
                Collections.<StructureEntityInfo>emptyList(), false);
        assertThrows(IllegalArgumentException.class, () -> compose(invalid));
    }
}
