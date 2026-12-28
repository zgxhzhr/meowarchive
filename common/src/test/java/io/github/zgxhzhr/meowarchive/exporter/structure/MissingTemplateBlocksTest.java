package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class MissingTemplateBlocksTest {
    @Test
    void unknownBlocksAreOnlyPickableWhereTemplateLeftAir() throws Exception {
        TemplateSnapshotTest.bootstrap();
        StructureData data = new StructureData(new ResourceLocation("demo", "cabin"), 3, 1, 1);
        data.templateSource = new JsonObject();
        data.cells[2] = 0;
        CompoundTag raw = TagParser.parseTag("{size:[3,1,1],palette:[{Name:\"minecraft:air\"},"
                + "{Name:\"no_mod:cabinet\",Properties:{facing:\"south\"}}],"
                + "blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1},{pos:[2,0,0],state:1},"
                + "{pos:[3,0,0],state:1}]}");
        MissingTemplateBlocks.collect(raw, data);
        JsonObject missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertNotNull(missing);
        assertEquals(1, missing.size());
        assertEquals("no_mod:cabinet[facing=south]", missing.get("1").getAsString());
        assertArrayEquals(new int[]{-1, -1, 0}, data.cells);
    }

    @Test
    void annotateReadsRawTemplateFromStructuresDirectory() throws Exception {
        TemplateSnapshotTest.bootstrap();
        final CompoundTag raw = TagParser.parseTag("{size:[3,1,1],palette:[{Name:\"minecraft:air\"},"
                + "{Name:\"no_mod:cabinet\",Properties:{facing:\"south\"}}],"
                + "blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1},{pos:[2,0,0],state:1},"
                + "{pos:[3,0,0],state:1}]}");
        ByteArrayOutputStream gzip = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(gzip);
             DataOutputStream dataOut = new DataOutputStream(out)) {
            NbtIo.write(raw, dataOut);
        }
        final byte[] bytes = gzip.toByteArray();
        final List<ResourceLocation> requested = new ArrayList<ResourceLocation>();
        // 1.16.5 的模板目录是 structures/（复数），和本版 StructureManager 读取路径一致；
        // 目录写错会静默读不到原始 NBT，missingBlocks 永远不会写入。
        ResourceManager resources = new ResourceManager() {
            @Override
            public Resource getResource(ResourceLocation id) {
                requested.add(id);
                if (!"demo".equals(id.getNamespace()) || !"structures/cabin.nbt".equals(id.getPath())) {
                    return null;
                }
                return new Resource() {
                    @Override
                    public ResourceLocation getLocation() {
                        return id;
                    }

                    @Override
                    public InputStream getInputStream() {
                        return new ByteArrayInputStream(bytes);
                    }

                    @Override
                    public <T> T getMetadata(
                            net.minecraft.server.packs.metadata.MetadataSectionSerializer<T> serializer) {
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
            public Set<String> getNamespaces() {
                return Collections.emptySet();
            }

            @Override
            public boolean hasResource(ResourceLocation id) {
                return false;
            }

            @Override
            public List<Resource> getResources(ResourceLocation id) {
                return Collections.emptyList();
            }

            @Override
            public Collection<ResourceLocation> listResources(String path, Predicate<String> filter) {
                return Collections.emptyList();
            }

            @Override
            public Stream<net.minecraft.server.packs.PackResources> listPacks() {
                return Stream.empty();
            }
        };
        StructureData data = new StructureData(new ResourceLocation("demo", "cabin"), 3, 1, 1);
        data.templateSource = new JsonObject();
        data.cells[2] = 0;
        MissingTemplateBlocks.annotate(resources, new ResourceLocation("demo", "cabin"), data);
        assertEquals(Collections.singletonList(new ResourceLocation("demo", "structures/cabin.nbt")), requested);
        JsonObject missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertNotNull(missing);
        assertEquals(1, missing.size());
        assertEquals("no_mod:cabinet[facing=south]", missing.get("1").getAsString());
    }
}
