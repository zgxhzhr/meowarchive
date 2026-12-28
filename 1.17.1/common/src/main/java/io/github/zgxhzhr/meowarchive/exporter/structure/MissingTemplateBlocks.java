package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.StringJoiner;
import java.util.zip.GZIPInputStream;

/** 模板解码后未知方块已成空气。只为原位的单模板补充拾取信息，不参与网格、碰撞或遮挡。 */
final class MissingTemplateBlocks {
    /** 单份原始模板的解压读取预算，和参考实现一致为 64 MiB。 */
    private static final long BUDGET = 64L << 20;

    private MissingTemplateBlocks() {}

    static StructureData annotate(ResourceManager resources, ResourceLocation template, StructureData data) {
        if (resources == null || data == null) {
            return data;
        }
        ResourceLocation file = new ResourceLocation(template.getNamespace(),
                "structures/" + template.getPath() + ".nbt");
        try {
            Resource resource = resources.getResource(file);
            if (resource == null) {
                return data;
            }
            try (Resource open = resource;
                 InputStream raw = open.getInputStream();
                 DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw)))) {
                // 1.17.1 的 readCompressed 不设上限；这里自己建流并带上 64 MiB 读取预算。
                collect(NbtIo.read(in, new NbtAccounter(BUDGET)), data);
            }
        } catch (IOException | RuntimeException failure) {
            ExporterLog.LOG.debug("无法读取原始模板调色板 {}", template, failure);
        }
        return data;
    }

    static void collect(CompoundTag nbt, StructureData data) {
        if (data.templateSource == null) {
            data.templateSource = new JsonObject();
        }
        if (!(nbt.get("size") instanceof ListTag size) || size.size() != 3
                || size.getInt(0) != data.sizeX || size.getInt(1) != data.sizeY
                || size.getInt(2) != data.sizeZ || !(nbt.get("palette") instanceof ListTag palette)
                || !(nbt.get("blocks") instanceof ListTag blocks)) {
            return;
        }
        HashMap<Integer, String> unknown = new HashMap<>();
        for (int i = 0; i < palette.size(); i++) {
            if (!(palette.get(i) instanceof CompoundTag state)) continue;
            ResourceLocation id = ResourceLocation.tryParse(state.getString("Name"));
            if (id == null || Registry.BLOCK.containsKey(id)) continue;
            String name = id.toString();
            if (state.get("Properties") instanceof CompoundTag props && !props.isEmpty()) {
                StringJoiner keys = new StringJoiner(", ", "[", "]");
                props.getAllKeys().stream().sorted().forEach(k -> keys.add(k + "=" + props.getString(k)));
                name += keys;
            }
            unknown.put(i, name);
        }
        if (unknown.isEmpty()) return;
        JsonObject missing = new JsonObject();
        for (int i = 0; i < blocks.size(); i++) {
            if (!(blocks.get(i) instanceof CompoundTag block)) continue;
            String name = unknown.get(block.getInt("state"));
            if (name == null || !(block.get("pos") instanceof ListTag pos) || pos.size() != 3) continue;
            int x = pos.getInt(0);
            int y = pos.getInt(1);
            int z = pos.getInt(2);
            if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) continue;
            int cell = data.index(x, y, z);
            if (data.cells[cell] < 0) missing.addProperty(Integer.toString(cell), name);
        }
        if (missing.size() > 0) data.templateSource.add("missingBlocks", missing);
    }
}
