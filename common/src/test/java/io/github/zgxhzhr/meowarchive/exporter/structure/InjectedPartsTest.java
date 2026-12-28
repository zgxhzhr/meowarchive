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
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /** 1.16.5 目标 Java 8，测试也不用 Java 9+ 的 Map.of/List.of。 */
    private static Map<ResourceLocation, Integer> counts(Object... pairs) {
        Map<ResourceLocation, Integer> map = new LinkedHashMap<ResourceLocation, Integer>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((ResourceLocation) pairs[i], (Integer) pairs[i + 1]);
        }
        return map;
    }

    private static Map<ResourceLocation, StructureTemplate> templates(Object... pairs) {
        Map<ResourceLocation, StructureTemplate> map = new HashMap<ResourceLocation, StructureTemplate>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((ResourceLocation) pairs[i], (StructureTemplate) pairs[i + 1]);
        }
        return map;
    }

    @Test
    void usesActualDrawListEvenIfRawDefinitionChanges() {
        List<Pair<StructurePoolElement, Integer>> raw = new ArrayList<Pair<StructurePoolElement, Integer>>();
        raw.add(Pair.of(StructurePoolElement.legacy(STREET.toString())
                .apply(StructureTemplatePool.Projection.RIGID), 2));
        StructureTemplatePool pool = new StructureTemplatePool(STREETS, STREETS, raw);
        raw.clear();
        assertEquals(counts(STREET, 2), InjectedParts.readLive(pool, JsonOps.INSTANCE));
    }

    @Test
    void inactiveAdditionNeverScansPackagedTemplates() {
        Map<ResourceLocation, Integer> packaged = InjectedParts.collect(new JsonParser().parse(
                "{\"elements\":[{\"element\":{\"location\":\"demo:house\"},\"weight\":1}]}"));
        List<InjectedParts.Injection> roots = InjectedParts.additions("demo", HOUSES, packaged,
                counts(HOUSE, 1));
        assertTrue(roots.isEmpty());
        assertTrue(LinkedParts.expand(roots, id -> fail("不应读取模板"), id -> fail("不应扫描池"))
                .templates().isEmpty());
        ResourceLocation vanilla = new ResourceLocation("minecraft", "street");
        // 池属于 minecraft、模板属于 demo：保留；模板不属于命名空间的（other:street）跳过。
        assertEquals(Arrays.asList(ROOT), InjectedParts.additions("demo", STREETS, counts(vanilla, 1),
                counts(vanilla, 1, STREET, 2, new ResourceLocation("other", "street"), 1)));
    }

    @Test
    void followsOnlyMatchingLocalJointsAndStopsAtCycles() throws Exception {
        ResourceLocation wrong = new ResourceLocation("demo", "decor");
        ResourceLocation upper = new ResourceLocation("demo", "upper");
        Map<ResourceLocation, StructureTemplate> templates = templates(
                STREET, joint("south_up", "demo:houses", "street", "door"),
                HOUSE, joint("east_up", "demo:upper_pool", "door", "stairs"),
                upper, joint("north_up", "demo:streets", "stairs", "street"),
                wrong, joint("north_up", "minecraft:empty", "window", "none"));
        LinkedParts.Plan ids = LinkedParts.expand(Arrays.asList(ROOT, ROOT), id -> templates.get(id),
                id -> {
                    if ("houses".equals(id.getPath())) {
                        return Arrays.asList(wrong, HOUSE, HOUSE, new ResourceLocation("other", "house"));
                    }
                    if ("upper_pool".equals(id.getPath())) {
                        return Arrays.asList(upper);
                    }
                    if ("streets".equals(id.getPath())) {
                        return Arrays.asList(STREET);
                    }
                    return fail("意外的池 " + id);
                });
        assertEquals(Arrays.asList(STREET, HOUSE, upper), ids.templates());
    }

    @Test
    void rotatesEntranceAndOnlySuppressesStreetAfterCombinedWrite() throws Exception {
        Map<ResourceLocation, StructureTemplate> templates = templates(
                STREET, joint("south_up", "demo:houses", "road", "door"),
                HOUSE, joint("east_up", "minecraft:empty", "door", "none"));
        LinkedParts.Plan plan = LinkedParts.expand(Arrays.asList(ROOT), id -> templates.get(id),
                id -> Arrays.asList(HOUSE, HOUSE));
        List<ResourceLocation> queue = plan.queue();
        assertEquals(Arrays.asList(HOUSE, STREET), queue);
        ResourceLocation unrelated = new ResourceLocation("demo", "unrelated");
        assertEquals(Arrays.asList(unrelated), plan.standalone(Arrays.asList(STREET, unrelated, HOUSE)));
        LinkedParts.Join join = plan.joins().get(HOUSE);
        assertEquals(Rotation.COUNTERCLOCKWISE_90, join.rotation());
        assertEquals(new BlockPos(0, 0, 1), join.offset());
        StructureData data = join.assemble(HOUSE, id -> templates.get(id));
        assertEquals(2, data.nonAirCount);
        assertEquals(Direction.WEST, data.states.get(data.cells[data.index(0, 0, 1)])
                .getValue(StairBlock.FACING));
        assertEquals("linkedParts", data.templateSource.get("mode").getAsString());
        assertEquals(2, data.templateSource.get("templates").getAsInt());
        assertEquals(STREET.toString(), data.templateSource.get("street").getAsString());
        LinkedParts.Join overlap = new LinkedParts.Join(STREET, BlockPos.ZERO, Rotation.NONE);
        assertThrows(IllegalArgumentException.class,
                () -> overlap.assemble(HOUSE, id -> templates.get(id)));
        plan.afterWrite(queue, new StructureData(HOUSE, 1, 1, 1));
        assertEquals(Arrays.asList(HOUSE, STREET), queue);
        plan.afterWrite(queue, data);
        assertEquals(Arrays.asList(HOUSE), queue);
    }

    @Test
    void sharedHouseOrBranchingStreetKeepIndependentPages() throws Exception {
        ResourceLocation second = new ResourceLocation("demo", "second");
        ResourceLocation other = new ResourceLocation("demo", "other");
        Map<ResourceLocation, StructureTemplate> templates = templates(
                STREET, joint("south_up", "demo:houses", "road", "door"),
                second, joint("south_up", "demo:other_pool", "road", "door"),
                HOUSE, joint("north_up", "minecraft:empty", "door", "none"),
                other, joint("north_up", "minecraft:empty", "door", "none"));
        LinkedParts.Plan plan = LinkedParts.expand(
                Arrays.asList(ROOT, new InjectedParts.Injection(STREETS, second, 1)),
                id -> templates.get(id),
                id -> id.equals(HOUSES) ? Arrays.asList(HOUSE) : Arrays.asList(HOUSE, other));
        assertTrue(plan.joins().isEmpty());
        assertEquals(Arrays.asList(STREET, second, HOUSE, other), plan.queue());
    }

    @Test
    void skipsVanillaPoolsMissingTemplatesAndUnregisteredPools() throws Exception {
        StructureTemplate road = joint("north_up", STREETS.toString(), "street", "door");
        assertEquals(Arrays.asList(STREET), LinkedParts.expand(Arrays.asList(ROOT), id -> road,
                id -> fail("不应展开原版村庄")).templates());
        StructureTemplate street = joint("south_up", HOUSES.toString(), "street", "door");
        assertEquals(Arrays.asList(STREET), LinkedParts.expand(Arrays.asList(ROOT),
                id -> id.equals(STREET) ? street : null,
                id -> Arrays.asList(HOUSE)).templates());
        assertEquals(Arrays.asList(STREET), LinkedParts.expand(Arrays.asList(ROOT),
                id -> street, id -> Arrays.<ResourceLocation>asList()).templates());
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
