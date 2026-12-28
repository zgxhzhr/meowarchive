package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class MissingTemplateBlocksTest {
    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
    }

    @Test
    void unknownBlocksAreOnlyPickableWhereTemplateLeftAir() throws Exception {
        StructureData data = new StructureData(new ResourceLocation("demo", "cabin"), 3, 1, 1);
        data.templateSource = new JsonObject();
        data.cells[2] = 0;
        CompoundTag raw = TagParser.parseTag("{size:[3,1,1],"
                + "palette:[{Name:\"minecraft:air\"},{Name:\"no_mod:cabinet\",Properties:{facing:\"south\"}}],"
                + "blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1},{pos:[2,0,0],state:1},{pos:[3,0,0],state:1}]}");
        MissingTemplateBlocks.collect(raw, data);
        JsonObject missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertEquals(1, missing.size());
        assertEquals("no_mod:cabinet[facing=south]", missing.get("1").getAsString());
        // 只做拾取补充，不改动实际方块。
        assertArrayEquals(new int[]{-1, -1, 0}, data.cells);
    }

    @Test
    void sortsPropertiesAndIgnoresRegisteredBlocks() throws Exception {
        StructureData data = new StructureData(new ResourceLocation("demo", "sorted"), 4, 1, 1);
        data.templateSource = new JsonObject();
        CompoundTag raw = TagParser.parseTag("{size:[4,1,1],"
                + "palette:[{Name:\"no_mod:cabinet\",Properties:{open:\"false\",facing:\"south\",waterlogged:\"true\"}},"
                + "{Name:\"minecraft:stone\"}],"
                + "blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1},{pos:[2,0,0],state:0}]}");
        MissingTemplateBlocks.collect(raw, data);
        JsonObject missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertEquals(2, missing.size());
        assertEquals("no_mod:cabinet[facing=south, open=false, waterlogged=true]",
                missing.get("0").getAsString());
        assertEquals("no_mod:cabinet[facing=south, open=false, waterlogged=true]",
                missing.get("2").getAsString());
        assertFalse(missing.has("1"));
    }

    @Test
    void sizeMismatchAndOutOfRangeAreIgnored() throws Exception {
        StructureData data = new StructureData(new ResourceLocation("demo", "size"), 2, 1, 1);
        data.templateSource = new JsonObject();
        CompoundTag mismatch = TagParser.parseTag("{size:[3,1,1],palette:[{Name:\"no_mod:x\"}],"
                + "blocks:[{pos:[0,0,0],state:0}]}");
        MissingTemplateBlocks.collect(mismatch, data);
        assertFalse(data.templateSource.has("missingBlocks"));

        CompoundTag outOfRange = TagParser.parseTag("{size:[2,1,1],palette:[{Name:\"no_mod:x\"}],"
                + "blocks:[{pos:[2,0,0],state:0},{pos:[0,5,0],state:0},{pos:[0,0,0],state:0}]}");
        MissingTemplateBlocks.collect(outOfRange, data);
        JsonObject missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertEquals(1, missing.size());
        assertEquals("no_mod:x", missing.get("0").getAsString());
    }

    @Test
    void annotateReadsRawTemplateWithinBudget() throws Exception {
        CompoundTag raw = TagParser.parseTag("{size:[2,1,1],"
                + "palette:[{Name:\"minecraft:air\"},{Name:\"no_mod:cabinet\"}],"
                + "blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1}]}");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        NbtIo.writeCompressed(raw, bytes);
        final byte[] payload = bytes.toByteArray();
        final ResourceLocation expected = new ResourceLocation("demo", "structures/cabin.nbt");
        ResourceManager resources = new ResourceManager() {
            @Override
            public Set<String> getNamespaces() {
                return Collections.singleton("demo");
            }

            @Override
            public Resource getResource(ResourceLocation location) throws IOException {
                if (!expected.equals(location)) {
                    throw new IOException("missing " + location);
                }
                return new Resource() {
                    @Override
                    public ResourceLocation getLocation() {
                        return expected;
                    }

                    @Override
                    public InputStream getInputStream() {
                        return new ByteArrayInputStream(payload);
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
                    public void close() {
                    }
                };
            }

            @Override
            public boolean hasResource(ResourceLocation location) {
                return expected.equals(location);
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
        StructureData data = new StructureData(new ResourceLocation("demo", "cabin"), 2, 1, 1);
        data.templateSource = new JsonObject();
        MissingTemplateBlocks.annotate(resources, new ResourceLocation("demo", "cabin"), data);
        JsonObject missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertNotNull(missing);
        assertEquals("no_mod:cabinet", missing.get("1").getAsString());
        // 找不到原始模板时继续原导出。
        StructureData other = new StructureData(new ResourceLocation("demo", "other"), 2, 1, 1);
        other.templateSource = new JsonObject();
        MissingTemplateBlocks.annotate(resources, new ResourceLocation("demo", "other"), other);
        assertFalse(other.templateSource.has("missingBlocks"));
    }
}
