package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;
import com.google.gson.JsonParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class InjectedPartsTest {
    private static final ResourceLocation STREETS = ResourceLocation.parse("minecraft:village/plains/streets");
    private static final ResourceLocation STREET = ResourceLocation.parse("demo:street");
    private static final ResourceLocation HOUSES = ResourceLocation.parse("demo:houses");
    private static final ResourceLocation HOUSE = ResourceLocation.parse("demo:house");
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
        assertTrue(LinkedParts.expand(roots, id -> fail("不应读取模板"), id -> fail("不应扫描池")).isEmpty());
        var vanilla = ResourceLocation.parse("minecraft:street");
        assertEquals(List.of(ROOT), InjectedParts.additions("demo", STREETS, Map.of(vanilla, 1),
                Map.of(vanilla, 1, STREET, 2, ResourceLocation.parse("other:street"), 1)));
    }

    @Test
    void followsOnlyMatchingLocalJointsAndStopsAtCycles() throws Exception {
        var wrong = ResourceLocation.parse("demo:decor");
        var upper = ResourceLocation.parse("demo:upper");
        var templates = Map.of(
                STREET, joint("south_up", "demo:houses", "street", "door"),
                HOUSE, joint("east_up", "demo:upper_pool", "door", "stairs"),
                upper, joint("north_up", "demo:streets", "stairs", "street"),
                wrong, joint("north_up", "minecraft:empty", "window", "none"));
        var ids = LinkedParts.expand(List.of(ROOT, ROOT), id -> Optional.of(templates.get(id)),
                id -> switch (id.getPath()) {
                    case "houses" -> List.of(wrong, HOUSE, HOUSE, ResourceLocation.parse("other:house"));
                    case "upper_pool" -> List.of(upper);
                    case "streets" -> List.of(STREET);
                    default -> fail("意外的池 " + id);
                });
        assertEquals(List.of(STREET, HOUSE, upper), ids);
    }

    @Test
    void skipsVanillaPoolsMissingTemplatesAndUnregisteredPools() throws Exception {
        var road = joint("north_up", STREETS.toString(), "street", "door");
        assertEquals(List.of(STREET), LinkedParts.expand(List.of(ROOT), id -> Optional.of(road),
                id -> fail("不应展开原版村庄")));
        var street = joint("south_up", HOUSES.toString(), "street", "door");
        assertEquals(List.of(STREET), LinkedParts.expand(List.of(ROOT),
                id -> Optional.ofNullable(id.equals(STREET) ? street : null), id -> List.of(HOUSE)));
        assertEquals(List.of(STREET), LinkedParts.expand(List.of(ROOT), id -> Optional.of(street), id -> List.of()));
    }

    private static StructureTemplate joint(String orientation, String pool, String name, String target) throws Exception {
        var template = new StructureTemplate();
        template.load(BuiltInRegistries.BLOCK.asLookup(), TagParser.parseTag("""
                {size:[1,1,1],palette:[{Name:"minecraft:jigsaw",Properties:{orientation:"%s"}}],
                 blocks:[{pos:[0,0,0],state:0,nbt:{pool:"%s",name:"%s",target:"%s",joint:"aligned"}}]}
                """.formatted(orientation, pool, name, target)));
        return template;
    }
}
