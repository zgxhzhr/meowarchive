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

/**
 * 模板解码后把未注册方块当作空气跳过，预览里就只剩一个空洞。这里只回读原始 NBT，
 * 记录「原调色板注册名未注册、坐标合法、最终格子为空」的位置，不参与网格、碰撞或遮挡。
 *
 * <p>1.14.4 的单模板目录为 {@code data/&lt;命名空间&gt;/structures/&lt;路径&gt;.nbt}；
 * 解压预算 64 MiB。只处理单色板 {@code palette} 且尺寸与快照一致的单模板。
 */
final class MissingTemplateBlocks {
    private static final long BUDGET_BYTES = 64L << 20;

    private MissingTemplateBlocks() {
    }

    static StructureData annotate(ResourceManager resources, ResourceLocation template, StructureData data) {
        if (resources == null) {
            return data;
        }
        ResourceLocation file = new ResourceLocation(template.getNamespace(),
                "structures/" + template.getPath() + ".nbt");
        try {
            Resource resource = resources.getResource(file);
            if (resource != null) {
                try (InputStream in = resource.getInputStream()) {
                    CompoundTag nbt = NbtIo.read(new DataInputStream(new BufferedInputStream(
                            new GZIPInputStream(in))), new NbtAccounter(BUDGET_BYTES));
                    collect(nbt, data);
                }
            }
        } catch (IOException | RuntimeException failure) {
            ExporterLog.LOG.debug("无法读取原始模板调色板 {}", template, failure);
        }
        return data;
    }

    static void collect(CompoundTag nbt, StructureData data) {
        if (nbt == null) {
            return;
        }
        Object sizeTag = nbt.get("size");
        Object paletteTag = nbt.get("palette");
        Object blocksTag = nbt.get("blocks");
        if (!(sizeTag instanceof ListTag) || !(paletteTag instanceof ListTag) || !(blocksTag instanceof ListTag)) {
            return;
        }
        ListTag size = (ListTag) sizeTag;
        ListTag palette = (ListTag) paletteTag;
        ListTag blocks = (ListTag) blocksTag;
        if (size.size() != 3
                || size.getInt(0) != data.sizeX || size.getInt(1) != data.sizeY || size.getInt(2) != data.sizeZ) {
            return;
        }
        HashMap<Integer, String> unknown = new HashMap<Integer, String>();
        for (int i = 0; i < palette.size(); i++) {
            Object entry = palette.get(i);
            if (!(entry instanceof CompoundTag)) {
                continue;
            }
            CompoundTag state = (CompoundTag) entry;
            ResourceLocation id = ResourceLocation.tryParse(state.getString("Name"));
            if (id == null || Registry.BLOCK.containsKey(id)) {
                continue;
            }
            String name = id.toString();
            Object properties = state.get("Properties");
            if (properties instanceof CompoundTag && !((CompoundTag) properties).isEmpty()) {
                CompoundTag props = (CompoundTag) properties;
                StringJoiner keys = new StringJoiner(", ", "[", "]");
                for (String key : new java.util.TreeSet<String>(props.getAllKeys())) {
                    keys.add(key + "=" + props.getString(key));
                }
                name += keys.toString();
            }
            unknown.put(i, name);
        }
        if (unknown.isEmpty()) {
            return;
        }
        JsonObject missing = new JsonObject();
        for (int i = 0; i < blocks.size(); i++) {
            Object entry = blocks.get(i);
            if (!(entry instanceof CompoundTag)) {
                continue;
            }
            CompoundTag block = (CompoundTag) entry;
            String name = unknown.get(block.getInt("state"));
            if (name == null) {
                continue;
            }
            Object posTag = block.get("pos");
            if (!(posTag instanceof ListTag)) {
                continue;
            }
            ListTag pos = (ListTag) posTag;
            if (pos.size() != 3) {
                continue;
            }
            int x = pos.getInt(0);
            int y = pos.getInt(1);
            int z = pos.getInt(2);
            if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) {
                continue;
            }
            int cell = data.index(x, y, z);
            if (data.cells[cell] < 0) {
                missing.addProperty(Integer.toString(cell), name);
            }
        }
        if (missing.size() > 0) {
            if (data.templateSource == null) {
                data.templateSource = new JsonObject();
            }
            data.templateSource.add("missingBlocks", missing);
        }
    }
}
