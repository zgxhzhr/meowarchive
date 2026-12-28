package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.levelgen.feature.structures.StructurePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class InjectedPartsTest {
    private static final ResourceLocation STREETS = new ResourceLocation("minecraft", "village/plains/streets");
    private static final ResourceLocation STREET = new ResourceLocation("demo", "street");
    private static final ResourceLocation HOUSES = new ResourceLocation("demo", "houses");
    private static final ResourceLocation HOUSE = new ResourceLocation("demo", "house");
    private static final InjectedParts.Injection ROOT = new InjectedParts.Injection(STREETS, STREET, 2);

    @BeforeAll
    static void bootstrap() {
        TemplateSnapshotTest.bootstrap();
    }

    @Test
    void usesActualDrawListEvenIfRawDefinitionChanges() {
        List<Pair<StructurePoolElement, Integer>> raw = new ArrayList<>();
        raw.add(Pair.of(StructurePoolElement.legacy(STREET.toString())
                .apply(StructureTemplatePool.Projection.RIGID), 2));
        StructureTemplatePool pool = new StructureTemplatePool(STREETS, STREETS, raw);
        raw.clear();
        assertEquals(Map.of(STREET, 2), InjectedParts.readLive(pool, JsonOps.INSTANCE));
    }

    @Test
    void inactiveAdditionNeverScansPackagedTemplates() {
        Map<ResourceLocation, Integer> packaged = InjectedParts.collect(new JsonParser().parse(
                "{\"elements\":[{\"element\":{\"location\":\"demo:house\"},\"weight\":1}]}"));
        List<InjectedParts.Injection> roots = InjectedParts.additions("demo", HOUSES, packaged, Map.of(HOUSE, 1));
        assertTrue(roots.isEmpty());
        assertTrue(LinkedParts.expand(roots, id -> fail("不应读取模板"), id -> fail("不应扫描池"))
                .templates().isEmpty());
        ResourceLocation vanilla = new ResourceLocation("minecraft", "street");
        assertEquals(List.of(ROOT), InjectedParts.additions("demo", STREETS, Map.of(vanilla, 1),
                Map.of(vanilla, 1, STREET, 2, new ResourceLocation("other", "street"), 1)));
    }

    @Test
    void followsOnlyMatchingLocalJointsAndStopsAtCycles() throws Exception {
        ResourceLocation wrong = new ResourceLocation("demo", "decor");
        ResourceLocation upper = new ResourceLocation("demo", "upper");
        Map<ResourceLocation, StructureTemplate> templates = Map.of(
                STREET, joint("south_up", "demo:houses", "street", "door"),
                HOUSE, joint("east_up", "demo:upper_pool", "door", "stairs"),
                upper, joint("north_up", "demo:streets", "stairs", "street"),
                wrong, joint("north_up", "minecraft:empty", "window", "none"));
        LinkedParts.Plan ids = LinkedParts.expand(List.of(ROOT, ROOT), id -> Optional.of(templates.get(id)),
                id -> switch (id.getPath()) {
                    case "houses" -> List.of(wrong, HOUSE, HOUSE, new ResourceLocation("other", "house"));
                    case "upper_pool" -> List.of(upper);
                    case "streets" -> List.of(STREET);
                    default -> fail("意外的池 " + id);
                });
        assertEquals(List.of(STREET, HOUSE, upper), ids.templates());
    }

    @Test
    void rotatesEntranceAndOnlySuppressesStreetAfterCombinedWrite() throws Exception {
        Map<ResourceLocation, StructureTemplate> templates = Map.of(
                STREET, joint("south_up", "demo:houses", "road", "door"),
                HOUSE, joint("east_up", "minecraft:empty", "door", "none"));
        LinkedParts.Plan plan = LinkedParts.expand(List.of(ROOT), id -> Optional.of(templates.get(id)),
                id -> List.of(HOUSE, HOUSE));
        List<ResourceLocation> queue = plan.queue();
        assertEquals(List.of(HOUSE, STREET), queue);
        ResourceLocation unrelated = new ResourceLocation("demo", "unrelated");
        assertEquals(List.of(unrelated), plan.standalone(List.of(STREET, unrelated, HOUSE)));
        LinkedParts.Join join = plan.joins().get(HOUSE);
        assertEquals(Rotation.COUNTERCLOCKWISE_90, join.rotation());
        assertEquals(new BlockPos(0, 0, 1), join.offset());
        StructureData data = join.assemble(HOUSE, id -> Optional.of(templates.get(id)), Registry.BLOCK);
        assertEquals(2, data.nonAirCount);
        assertEquals(Direction.WEST, data.states.get(data.cells[data.index(0, 0, 1)])
                .getValue(StairBlock.FACING));
        assertEquals("linkedParts", data.templateSource.get("mode").getAsString());
        LinkedParts.Join overlap = new LinkedParts.Join(STREET, BlockPos.ZERO, Rotation.NONE);
        assertThrows(IllegalArgumentException.class,
                () -> overlap.assemble(HOUSE, id -> Optional.of(templates.get(id)), Registry.BLOCK));
        plan.afterWrite(queue, new StructureData(HOUSE, 1, 1, 1));
        assertEquals(List.of(HOUSE, STREET), queue);
        plan.afterWrite(queue, data);
        assertEquals(List.of(HOUSE), queue);
    }

    @Test
    void sharedHouseOrBranchingStreetKeepIndependentPages() throws Exception {
        ResourceLocation second = new ResourceLocation("demo", "second");
        ResourceLocation other = new ResourceLocation("demo", "other");
        Map<ResourceLocation, StructureTemplate> templates = Map.of(
                STREET, joint("south_up", "demo:houses", "road", "door"),
                second, joint("south_up", "demo:other_pool", "road", "door"),
                HOUSE, joint("north_up", "minecraft:empty", "door", "none"),
                other, joint("north_up", "minecraft:empty", "door", "none"));
        LinkedParts.Plan plan = LinkedParts.expand(
                List.of(ROOT, new InjectedParts.Injection(STREETS, second, 1)),
                id -> Optional.of(templates.get(id)),
                id -> id.equals(HOUSES) ? List.of(HOUSE) : List.of(HOUSE, other));
        assertTrue(plan.joins().isEmpty());
        assertEquals(List.of(STREET, second, HOUSE, other), plan.queue());
    }

    @Test
    void skipsVanillaPoolsMissingTemplatesAndUnregisteredPools() throws Exception {
        StructureTemplate road = joint("north_up", STREETS.toString(), "street", "door");
        assertEquals(List.of(STREET), LinkedParts.expand(List.of(ROOT), id -> Optional.of(road),
                id -> fail("不应展开原版村庄")).templates());
        StructureTemplate street = joint("south_up", HOUSES.toString(), "street", "door");
        assertEquals(List.of(STREET), LinkedParts.expand(List.of(ROOT),
                id -> Optional.ofNullable(id.equals(STREET) ? street : null),
                id -> List.of(HOUSE)).templates());
        assertEquals(List.of(STREET), LinkedParts.expand(List.of(ROOT),
                id -> Optional.of(street), id -> List.of()).templates());
    }

    @SuppressWarnings("unchecked")
    private static StructureTemplate joint(String orientation, String pool, String name, String target) throws Exception {
        TemplateSnapshotTest.Fixture template = new TemplateSnapshotTest.Fixture();
        template.load(TagParser.parseTag("{size:[1,1,1],palette:[{Name:\"minecraft:jigsaw\","
                + "Properties:{orientation:\"" + orientation + "\"}}],"
                + "blocks:[{pos:[0,0,0],state:0,nbt:{pool:\"" + pool + "\",name:\"" + name + "\","
                + "target:\"" + target + "\",joint:\"aligned\","
                + "final_state:\"minecraft:oak_stairs[facing=north]\"}}]}"));
        return template;
    }
}
