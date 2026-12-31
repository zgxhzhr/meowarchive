package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.mixin.TemplateAccess;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureEntityInfo;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class TemplateSnapshotTest {
    private static final ResourceLocation ID = ResourceLocation.parse("test:assembly");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    // JUnit 没有加载器，用原版 filterBlocks 传出的同一份调色板模拟只读访问接口。
    static class Fixture extends StructureTemplate implements TemplateAccess {
        private List<Palette> palettes;
        @Override public List<Palette> meowarchive$palettes() {
            filterBlocks(BlockPos.ZERO, new StructurePlaceSettings() {
                @Override public Palette getRandomPalette(List<Palette> values, BlockPos pos) {
                    palettes = values;
                    return super.getRandomPalette(values, pos);
                }
            }, Blocks.STRUCTURE_VOID);
            return palettes;
        }
        @Override public List<StructureEntityInfo> meowarchive$entities() { return List.of(); }
    }

    @Test
    void vanillaShipwreckWithoutServerLevel() throws Exception {
        try (var stream = getClass().getResourceAsStream("/data/minecraft/structure/shipwreck/with_mast.nbt")) {
            assertNotNull(stream);
            Fixture template = new Fixture();
            template.load(BuiltInRegistries.BLOCK.asLookup(), NbtIo.readCompressed(stream, NbtAccounter.unlimitedHeap()));
            var part = TemplateSnapshot.read(template, new BlockPos(16384, 0, 16384), new StructurePlaceSettings(), false);
            var data = compose(part);
            assertEquals(template.getSize().getX(), data.sizeX);
            assertTrue(data.nonAirCount > 100);
            assertFalse(data.blockEntities.isEmpty());
            assertArrayEquals(data.cells, compose(part).cells);
            assertTrue(data.states.stream().noneMatch(s -> s.is(Blocks.STRUCTURE_BLOCK)));
        }
    }

    private static StructureData compose(TemplateSnapshot.Part... parts) {
        return TemplateSnapshot.compose(ID, List.of(parts), BuiltInRegistries.BLOCK.asLookup(), "pieces");
    }

    private static PoolElementStructurePiece markerPiece(String name) {
        var element = StructurePoolElement.single(name).apply(StructureTemplatePool.Projection.RIGID);
        return new PoolElementStructurePiece(null, element, BlockPos.ZERO, 0, Rotation.NONE,
                new BoundingBox(0, 0, 0, 0, 0, 0), LiquidSettings.APPLY_WATERLOGGING);
    }

    @Test
    void resolvesOnlyAnIsolatedMarkerWithALargerMatchingTemplate() throws Exception {
        var marker = new StructureData(ID, 1, 1, 1);
        marker.states.add(Blocks.CHEST.defaultBlockState());
        marker.cells[0] = 0;
        marker.nonAirCount = 1;
        var piece = markerPiece("test:assembly_marker");
        var lookup = BuiltInRegistries.BLOCK.asLookup();
        ResourceProvider resources = key -> Optional.empty();
        var template = new Fixture();
        try (var in = getClass().getResourceAsStream("/data/minecraft/structure/shipwreck/with_mast.nbt")) {
            assertNotNull(in);
            template.load(lookup, NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap()));
        }
        var full = StructureCapture.resolveMarker(marker, List.of(piece), key -> {
            assertEquals(ID, key);
            return Optional.of(template);
        }, lookup, resources);
        assertTrue(full.nonAirCount > 100);
        assertEquals(ID, full.id);
        assertEquals("deferredMarker", full.templateSource.get("mode").getAsString());
        assertEquals("test:assembly_marker", full.templateSource.get("marker").getAsString());
        assertNull(full.generation);
        assertEquals(1, marker.nonAirCount);
        assertSame(marker, StructureCapture.resolveMarker(marker, List.of(piece), key -> Optional.empty(), lookup, resources));
        assertSame(marker, StructureCapture.resolveMarker(marker, List.of(piece), key -> Optional.of(new Fixture()), lookup, resources));
        for (String name : List.of("other:assembly_marker", "test:unrelated_marker", "test:assembly")) {
            assertSame(marker, StructureCapture.resolveMarker(marker, List.of(markerPiece(name)),
                    key -> fail("unexpected template lookup"), lookup, resources));
        }
        assertSame(marker, StructureCapture.resolveMarker(marker, List.of(piece, piece),
                key -> fail("multiple pieces"), lookup, resources));
        var existing = new StructureData(ID, 2, 1, 1);
        existing.nonAirCount = 1;
        existing.states.add(Blocks.CHEST.defaultBlockState());
        existing.cells[0] = 0;
        assertSame(existing, StructureCapture.resolveMarker(existing, List.of(piece),
                key -> fail("already larger than one cell"), lookup, resources));
        marker.entities.add(new StructureData.EntitySnap(ResourceLocation.parse("minecraft:pig"), 0, 0, 0, "{}"));
        assertSame(marker, StructureCapture.resolveMarker(marker, List.of(piece),
                key -> fail("has an entity"), lookup, resources));
        marker.entities.clear();
        marker.states.set(0, Blocks.STONE.defaultBlockState());
        assertSame(marker, StructureCapture.resolveMarker(marker, List.of(piece),
                key -> fail("not a block entity"), lookup, resources));
    }

    @Test
    void rotationAffectsCoordinatesStateJigsawAndPainting() throws Exception {
        var chest = new CompoundTag();
        chest.putString("id", "minecraft:chest");
        chest.putInt("x", 999);
        var joint = new CompoundTag();
        joint.putString("final_state", "minecraft:oak_stairs[facing=east]");
        var painting = new CompoundTag();
        painting.putString("id", "minecraft:painting");
        painting.putByte("facing", (byte) Direction.NORTH.get2DDataValue());
        var settings = new StructurePlaceSettings().setRotation(Rotation.CLOCKWISE_90);
        var part = new TemplateSnapshot.Part(new BlockPos(-7, 8, 9), settings,
                new BoundingBox(-7, 8, 9, -7, 8, 10),
                List.of(new StructureBlockInfo(BlockPos.ZERO, Blocks.CHEST.defaultBlockState(), chest),
                        new StructureBlockInfo(BlockPos.ZERO.east(), Blocks.JIGSAW.defaultBlockState(), joint)),
                List.of(new StructureEntityInfo(new Vec3(1.25, 0.5, 0.25), BlockPos.ZERO, painting)), false);
        var data = compose(part);
        assertEquals(2, data.nonAirCount);
        assertEquals(Direction.SOUTH, data.states.get(data.cells[1]).getValue(BlockStateProperties.HORIZONTAL_FACING));
        assertEquals(0, data.blockEntities.get(0).getInt("x"));
        assertEquals(999, chest.getInt("x"));
        var snap = data.entities.get(0);
        assertEquals(0.75, snap.x);
        assertEquals(1.25, snap.z);
        assertEquals(Direction.EAST.get2DDataValue(),
                TagParser.parseTag(snap.nbt).getByte("facing") & 0xff);
        assertFalse(painting.contains("Pos"));
    }

    @Test
    void overlayClearsOldTileOnlyWhereAirIsExplicit() {
        var box = new BoundingBox(0, 0, 0, 1, 0, 0);
        var settings = new StructurePlaceSettings();
        var chest = new StructureBlockInfo(BlockPos.ZERO, Blocks.CHEST.defaultBlockState(), new CompoundTag());
        var first = new TemplateSnapshot.Part(BlockPos.ZERO, settings, box, List.of(chest,
                new StructureBlockInfo(BlockPos.ZERO.east(), Blocks.WATER.defaultBlockState(), null)), List.of(), false);
        var overlay = List.of(new StructureBlockInfo(BlockPos.ZERO, Blocks.AIR.defaultBlockState(), null),
                new StructureBlockInfo(BlockPos.ZERO.east(), Blocks.STRUCTURE_VOID.defaultBlockState(), null));
        var second = new TemplateSnapshot.Part(BlockPos.ZERO, settings, box, overlay, List.of(), false);
        var result = compose(first, second);
        assertEquals(1, result.nonAirCount);
        assertTrue(result.blockEntities.isEmpty());
        assertEquals(-1, result.cells[0]);
        assertTrue(result.states.get(result.cells[1]).is(Blocks.WATER));
        var legacy = new TemplateSnapshot.Part(BlockPos.ZERO, settings, box, overlay, List.of(), true);
        assertEquals(2, compose(first, legacy).nonAirCount);
        assertEquals(1, compose(first).blockEntities.size());
    }

    static final ResourceProvider ASSETS = id -> {
        String path = "/assets/" + id.getNamespace() + "/" + id.getPath();
        return TemplateSnapshotTest.class.getResource(path) == null ? Optional.empty()
                : Optional.of(new Resource(null, () -> TemplateSnapshotTest.class.getResourceAsStream(path)));
    };

    @Test
    void vanillaAssetsProduceGeometryAndStandaloneFilesWithoutClient(@TempDir Path output) throws Exception {
        var blocks = List.of(new StructureBlockInfo(BlockPos.ZERO, Blocks.NETHERRACK.defaultBlockState(), null),
                new StructureBlockInfo(BlockPos.ZERO.east(), Blocks.OAK_LOG.defaultBlockState(), null));
        var part = new TemplateSnapshot.Part(BlockPos.ZERO, new StructurePlaceSettings(),
                new BoundingBox(0, 0, 0, 1, 0, 0), blocks, List.of(), false);
        var result = StructureModelBuilder.fromResources(compose(part), ASSETS);
        assertNotNull(result);
        assertEquals(2, result.json.get("resourceModels").getAsInt());
        for (var entry : result.json.getAsJsonArray("states")) {
            assertEquals(6 * 23, entry.getAsJsonObject().getAsJsonArray("q").size());
        }
        var html = output.resolve("preview.html");
        var json = output.resolve("preview.json");
        StructureHtmlWriter.write(html, json, result);
        assertTrue(Files.readString(html).contains("id=\"blob\""));
        assertTrue(Files.readString(json).contains("data:image/png;base64,"));
    }

    @Test
    void heightIndependentOfWorldAndEnforcesVolumeBeforeAllocation() {
        var blocks = List.of(new StructureBlockInfo(new BlockPos(0, 500, 0), Blocks.STONE.defaultBlockState(), null));
        var part = new TemplateSnapshot.Part(BlockPos.ZERO, new StructurePlaceSettings(),
                new BoundingBox(0, 0, 0, 0, 500, 0), blocks, List.of(), false);
        assertEquals(0, compose(part).cells[500]);
        var invalid = new TemplateSnapshot.Part(BlockPos.ZERO, new StructurePlaceSettings(),
                new BoundingBox(Integer.MIN_VALUE, 0, 0, Integer.MAX_VALUE, 500, 0), blocks, List.of(), false);
        assertThrows(IllegalArgumentException.class, () -> compose(invalid));
    }
}
