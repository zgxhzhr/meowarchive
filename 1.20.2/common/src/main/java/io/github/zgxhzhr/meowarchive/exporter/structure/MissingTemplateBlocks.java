package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.StringJoiner;
import java.util.zip.GZIPInputStream;

/** 模板解码后未知方块已成空气。只为原位的单模板补充拾取信息，不参与网格、碰撞或遮挡。 */
final class MissingTemplateBlocks {
    private MissingTemplateBlocks() {}

    static StructureData annotate(ResourceProvider resources, ResourceLocation template, StructureData data) {
        // 1.20.2 的模板目录是 structures/（复数），1.21 起才改为 structure/。
        var file = new ResourceLocation(template.getNamespace(), "structures/" + template.getPath() + ".nbt");
        try {
            var resource = resources.getResource(file);
            if (resource.isPresent()) {
                try (var in = resource.get().open();
                     var gzip = new GZIPInputStream(in);
                     var input = new DataInputStream(new BufferedInputStream(gzip))) {
                    // 1.20.2 的 readCompressed 不接受预算参数，这里按同一口径显式限制 64 MiB。
                    collect(NbtIo.read(input, NbtAccounter.create(64L << 20)), data);
                }
            }
        } catch (IOException | RuntimeException failure) {
            ExporterLog.LOG.debug("无法读取原始模板调色板 {}", template, failure);
        }
        return data;
    }

    static void collect(CompoundTag nbt, StructureData data) {
        if (!(nbt.get("size") instanceof ListTag size) || size.size() != 3
                || size.getInt(0) != data.sizeX || size.getInt(1) != data.sizeY
                || size.getInt(2) != data.sizeZ || !(nbt.get("palette") instanceof ListTag palette)
                || !(nbt.get("blocks") instanceof ListTag blocks)) return;
        var unknown = new HashMap<Integer, String>();
        for (int i = 0; i < palette.size(); i++) {
            if (!(palette.get(i) instanceof CompoundTag state)) continue;
            var id = ResourceLocation.tryParse(state.getString("Name"));
            if (id == null || BuiltInRegistries.BLOCK.containsKey(id)) continue;
            var name = id.toString();
            if (state.get("Properties") instanceof CompoundTag props && !props.isEmpty()) {
                var keys = new StringJoiner(", ", "[", "]");
                props.getAllKeys().stream().sorted().forEach(k -> keys.add(k + "=" + props.getString(k)));
                name += keys;
            }
            unknown.put(i, name);
        }
        if (unknown.isEmpty()) return;
        var missing = new JsonObject();
        for (var tag : blocks) {
            if (!(tag instanceof CompoundTag block)) continue;
            var name = unknown.get(block.getInt("state"));
            if (name == null || !(block.get("pos") instanceof ListTag pos) || pos.size() != 3) continue;
            int x = pos.getInt(0), y = pos.getInt(1), z = pos.getInt(2);
            if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) continue;
            int cell = data.index(x, y, z);
            if (data.cells[cell] < 0) missing.addProperty(Integer.toString(cell), name);
        }
        if (missing.size() > 0) data.templateSource.add("missingBlocks", missing);
    }
}
