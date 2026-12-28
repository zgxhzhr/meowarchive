package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class InjectedPartsTest {
    private static final Identifier STREETS = Identifier.parse("minecraft:village/plains/streets");
    private static final Identifier STREET = Identifier.parse("demo:street");
    private static final Identifier HOUSES = Identifier.parse("demo:houses");
    private static final Identifier HOUSE = Identifier.parse("demo:house");
    private static final InjectedParts.Injection ROOT = new InjectedParts.Injection(STREETS, STREET, 2);

    @BeforeAll
    static void bootstrap() {
        TemplateSnapshotTest.bootstrap();
    }

    @Test
    void usesActualDrawListEvenIfRawDefinitionChanges() {
        var raw = new ArrayList<Pair<StructurePoolElement, Integer>>();
        raw.add(Pair.of(StructurePoolElement.legacy(STREET.toString()).apply(StructureTemplatePool.Projection.RIGID), 2));
        var pool = new StructureTemplatePool(null, raw);
        raw.clear();
        assertEquals(Map.of(STREET, 2), InjectedParts.readLive(pool, JsonOps.INSTANCE));
    }

    @Test
    void inactiveAdditionNeverScansPackagedTemplates() {
        var packaged = InjectedParts.collect(JsonParser.parseString("""
                {"elements":[{"element":{"location":"demo:house"},"weight":1}]}
                """));
        var roots = InjectedParts.additions("demo", HOUSES, packaged, Map.of(HOUSE, 1));
        assertTrue(roots.isEmpty());
        assertTrue(LinkedParts.expand(roots, id -> fail("不应读取模板"), id -> fail("不应扫描池")).templates().isEmpty());
        var vanilla = Identifier.parse("minecraft:street");
        assertEquals(List.of(ROOT), InjectedParts.additions("demo", STREETS, Map.of(vanilla, 1),
                Map.of(vanilla, 1, STREET, 2, Identifier.parse("other:street"), 1)));
    }

    @Test
    void followsOnlyMatchingLocalJointsAndStopsAtCycles() throws Exception {
        var wrong = Identifier.parse("demo:decor");
        var upper = Identifier.parse("demo:upper");
        var templates = Map.of(
                STREET, joint("south_up", "demo:houses", "street", "door"),
                HOUSE, joint("east_up", "demo:upper_pool", "door", "stairs"),
                upper, joint("north_up", "demo:streets", "stairs", "street"),
                wrong, joint("north_up", "minecraft:empty", "window", "none"));
        var ids = LinkedParts.expand(List.of(ROOT, ROOT), id -> Optional.of(templates.get(id)),
                id -> switch (id.getPath()) {
                    case "houses" -> List.of(wrong, HOUSE, HOUSE, Identifier.parse("other:house"));
                    case "upper_pool" -> List.of(upper);
                    case "streets" -> List.of(STREET);
                    default -> fail("意外的池 " + id);
                });
        assertEquals(List.of(STREET, HOUSE, upper), ids.templates());
    }

    @Test
    void rotatesEntranceAndOnlySuppressesStreetAfterCombinedWrite() throws Exception {
        var templates = Map.of(STREET, joint("south_up", "demo:houses", "road", "door"),
                HOUSE, joint("east_up", "minecraft:empty", "door", "none"));
        var plan = LinkedParts.expand(List.of(ROOT), id -> Optional.of(templates.get(id)), id -> List.of(HOUSE, HOUSE));
        var queue = plan.queue();
        assertEquals(List.of(HOUSE, STREET), queue);
        var unrelated = Identifier.parse("demo:unrelated");
        assertEquals(List.of(unrelated), plan.standalone(List.of(STREET, unrelated, HOUSE)));
        var join = plan.joins().get(HOUSE);
        assertEquals(Rotation.COUNTERCLOCKWISE_90, join.rotation());
        assertEquals(new BlockPos(0, 0, 1), join.offset());
        var data = join.assemble(HOUSE, id -> Optional.of(templates.get(id)), BuiltInRegistries.BLOCK,
                InjectedPartsTest::read);
        assertEquals(2, data.nonAirCount);
        assertEquals(Direction.WEST, data.states.get(data.cells[data.index(0, 0, 1)]).getValue(StairBlock.FACING));
        assertEquals("linkedParts", data.templateSource.get("mode").getAsString());
        var overlap = new LinkedParts.Join(STREET, BlockPos.ZERO, Rotation.NONE);
        assertThrows(IllegalArgumentException.class,
                () -> overlap.assemble(HOUSE, id -> Optional.of(templates.get(id)), BuiltInRegistries.BLOCK,
                        InjectedPartsTest::read));
        plan.afterWrite(queue, new StructureData(HOUSE, 1, 1, 1));
        assertEquals(List.of(HOUSE, STREET), queue);
        plan.afterWrite(queue, data);
        assertEquals(List.of(HOUSE), queue);
    }

    @Test
    void sharedHouseOrBranchingStreetKeepIndependentPages() throws Exception {
        var second = Identifier.parse("demo:second");
        var other = Identifier.parse("demo:other");
        var templates = Map.of(STREET, joint("south_up", "demo:houses", "road", "door"),
                second, joint("south_up", "demo:other_pool", "road", "door"),
                HOUSE, joint("north_up", "minecraft:empty", "door", "none"),
                other, joint("north_up", "minecraft:empty", "door", "none"));
        var plan = LinkedParts.expand(List.of(ROOT, new InjectedParts.Injection(STREETS, second, 1)),
                id -> Optional.of(templates.get(id)), id -> id.equals(HOUSES) ? List.of(HOUSE) : List.of(HOUSE, other));
        assertTrue(plan.joins().isEmpty());
        assertEquals(List.of(STREET, second, HOUSE, other), plan.queue());
    }

    @Test
    void skipsVanillaPoolsMissingTemplatesAndUnregisteredPools() throws Exception {
        var road = joint("north_up", STREETS.toString(), "street", "door");
        assertEquals(List.of(STREET), LinkedParts.expand(List.of(ROOT), id -> Optional.of(road),
                id -> fail("不应展开原版村庄")).templates());
        var street = joint("south_up", HOUSES.toString(), "street", "door");
        assertEquals(List.of(STREET), LinkedParts.expand(List.of(ROOT),
                id -> Optional.ofNullable(id.equals(STREET) ? street : null), id -> List.of(HOUSE)).templates());
        assertEquals(List.of(STREET), LinkedParts.expand(List.of(ROOT), id -> Optional.of(street), id -> List.of()).templates());
    }

    private static StructureTemplate joint(String orientation, String pool, String name, String target) throws Exception {
        return StructureTemplate.load(BuiltInRegistries.BLOCK, TagParser.parseCompoundFully("""
                {size:[1,1,1],palette:[{id:"minecraft:jigsaw",properties:{orientation:"%s"}}],
                 blocks:[{pos:[0,0,0],state:0,nbt:{pool:"%s",name:"%s",target:"%s",joint:"aligned",
                    final_state:"minecraft:oak_stairs[facing=north]"}}]}
                """.formatted(orientation, pool, name, target)));
    }

    /** 26.4 的模板构造私有，测试用静态工厂加载后按与游戏相同的调色板取块。 */
    private static TemplateSnapshot.Part read(StructureTemplate template, BlockPos position,
                                              StructurePlaceSettings settings, boolean ignoreAir) {
        var blocks = new ArrayList<StructureBlockInfo>();
        for (var block : BuiltInRegistries.BLOCK) {
            blocks.addAll(template.filterBlocks(position, settings, block, false));
        }
        return new TemplateSnapshot.Part(position, settings,
                template.getBoundingBox(settings, position), blocks, List.of(), ignoreAir);
    }
}
