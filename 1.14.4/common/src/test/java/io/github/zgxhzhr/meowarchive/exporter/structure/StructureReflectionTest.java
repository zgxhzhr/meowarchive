package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class StructureReflectionTest {
    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
    }

    /** 模拟 Forge 生产环境：官方名字段不存在，只有 SRG 编号；字段声明在父类上。 */
    static class SrgBase {
        @SuppressWarnings("unused")
        private final String field_204769_a = "palettes";
        @SuppressWarnings("unused")
        private final String field_186271_b = "entityInfoList";
        @SuppressWarnings("unused")
        private final String field_186176_a = "template";
        @SuppressWarnings("unused")
        private final String field_186178_c = "templatePosition";
        @SuppressWarnings("unused")
        private final String field_186177_b = "placeSettings";
        @SuppressWarnings("unused")
        private final String field_214861_a = "location";
        @SuppressWarnings("unused")
        private final String field_214867_a = "elements";
        @SuppressWarnings("unused")
        private final String field_94252_e = "texturesByName";
        @SuppressWarnings("unused")
        private final String field_195670_c = "mainImage";
    }

    static final class SrgSub extends SrgBase {
    }

    /** 开发环境：官方名字段存在，应优先使用官方名。 */
    static final class DevNames {
        @SuppressWarnings("unused")
        private final String palettes = "dev-palettes";
        @SuppressWarnings("unused")
        private final String field_204769_a = "srg-palettes";
    }

    @Test
    void resolvesProductionSrgAliasesThroughSuperclass() {
        Object target = new SrgSub();
        assertEquals("palettes", StructureReflection.readField(target, "palettes"));
        assertEquals("entityInfoList", StructureReflection.readField(target, "entityInfoList"));
        assertEquals("template", StructureReflection.readField(target, "template"));
        assertEquals("templatePosition", StructureReflection.readField(target, "templatePosition"));
        assertEquals("placeSettings", StructureReflection.readField(target, "placeSettings"));
        assertEquals("location", StructureReflection.readField(target, "location"));
        assertEquals("elements", StructureReflection.readField(target, "elements"));
        assertEquals("texturesByName", StructureReflection.readField(target, "texturesByName"));
        assertEquals("mainImage", StructureReflection.readField(target, "mainImage"));
    }

    @Test
    void prefersOfficialFieldNameInDevelopment() {
        assertEquals("dev-palettes", StructureReflection.readField(new DevNames(), "palettes"));
    }

    @Test
    void actualTemplateAndPieceFieldsAreFound() {
        assertNotNull(StructureReflection.findField(StructureTemplate.class, "palettes"));
        assertNotNull(StructureReflection.findField(StructureTemplate.class, "entityInfoList"));
        assertNotNull(StructureReflection.findField(TemplateStructurePiece.class, "template"));
        assertNotNull(StructureReflection.findField(TemplateStructurePiece.class, "templatePosition"));
        assertNotNull(StructureReflection.findField(TemplateStructurePiece.class, "placeSettings"));
        assertNull(StructureReflection.findField(TemplateStructurePiece.class, "templateName"));
    }
}
