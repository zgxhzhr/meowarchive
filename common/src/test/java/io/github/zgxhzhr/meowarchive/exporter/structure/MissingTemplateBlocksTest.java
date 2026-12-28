package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MissingTemplateBlocksTest {
    @Test
    void unknownBlocksAreOnlyPickableWhereTemplateLeftAir() throws Exception {
        TemplateSnapshotTest.bootstrap();
        StructureData data = new StructureData(new ResourceLocation("demo", "cabin"), 3, 1, 1);
        data.templateSource = new JsonObject();
        data.cells[2] = 0;
        var raw = TagParser.parseTag("{size:[3,1,1],palette:[{Name:\"minecraft:air\"},"
                + "{Name:\"no_mod:cabinet\",Properties:{facing:\"south\"}}],"
                + "blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1},{pos:[2,0,0],state:1},"
                + "{pos:[3,0,0],state:1}]}");
        MissingTemplateBlocks.collect(raw, data);
        var missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertEquals(1, missing.size());
        assertEquals("no_mod:cabinet[facing=south]", missing.get("1").getAsString());
        assertArrayEquals(new int[]{-1, -1, 0}, data.cells);
    }

    @Test
    void annotateReadsRawTemplateFromStructuresDirectory() throws Exception {
        TemplateSnapshotTest.bootstrap();
        var raw = TagParser.parseTag("{size:[3,1,1],palette:[{Name:\"minecraft:air\"},"
                + "{Name:\"no_mod:cabinet\",Properties:{facing:\"south\"}}],"
                + "blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1},{pos:[2,0,0],state:1},"
                + "{pos:[3,0,0],state:1}]}");
        var gzip = new java.io.ByteArrayOutputStream();
        try (var out = new java.util.zip.GZIPOutputStream(gzip)) {
            NbtIo.write(raw, new java.io.DataOutputStream(out));
        }
        var bytes = gzip.toByteArray();
        var requested = new java.util.ArrayList<ResourceLocation>();
        // 1.17.1 的模板目录是 structures/（复数），1.21 起才改为 structure/；目录写错会静默读不到原始 NBT。
        ResourceManager resources = new ResourceManager() {
            @Override public Resource getResource(ResourceLocation id) {
                requested.add(id);
                if (!"demo".equals(id.getNamespace()) || !"structures/cabin.nbt".equals(id.getPath())) return null;
                return new Resource() {
                    @Override public ResourceLocation getLocation() { return id; }
                    @Override public java.io.InputStream getInputStream() { return new java.io.ByteArrayInputStream(bytes); }
                    @Override public boolean hasMetadata() { return false; }
                    @Override public <T> T getMetadata(net.minecraft.server.packs.metadata.MetadataSectionSerializer<T> serializer) { return null; }
                    @Override public String getSourceName() { return "test"; }
                    @Override public void close() {}
                };
            }
            @Override public java.util.Set<String> getNamespaces() { return java.util.Set.of(); }
            @Override public boolean hasResource(ResourceLocation id) { return false; }
            @Override public java.util.List<Resource> getResources(ResourceLocation id) { return java.util.List.of(); }
            @Override public java.util.Collection<ResourceLocation> listResources(String path, java.util.function.Predicate<String> filter) { return java.util.List.of(); }
            @Override public java.util.stream.Stream<net.minecraft.server.packs.PackResources> listPacks() { return java.util.stream.Stream.of(); }
        };
        var data = new StructureData(new ResourceLocation("demo", "cabin"), 3, 1, 1);
        data.templateSource = new JsonObject();
        data.cells[2] = 0;
        MissingTemplateBlocks.annotate(resources, new ResourceLocation("demo", "cabin"), data);
        assertEquals(java.util.List.of(new ResourceLocation("demo", "structures/cabin.nbt")), requested);
        var missing = data.templateSource.getAsJsonObject("missingBlocks");
        assertEquals(1, missing.size());
        assertEquals("no_mod:cabinet[facing=south]", missing.get("1").getAsString());
    }
}
