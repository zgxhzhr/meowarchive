package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 1.7.10 的模板解码把未注册的调色板方块直接丢弃成空气。这里在原始 NBT 仍可对应
 * （单 palette、尺寸与解码一致、坐标一一对应）时补一份拾取信息，
 * 只影响预览，不改变方块数、网格、碰撞与遮挡。
 */
final class MissingTemplateBlocks {
    private MissingTemplateBlocks() {
    }

    /**
     * 把调色板名规范成 {@code ns:id}，并附上按 key 排序的属性串。
     * 名称无法解析成资源 ID 时返回 null（不猜测、不记录）。
     */
    static String describe(String name, NBTTagCompound properties) {
        String id = normalizeId(name);
        if (id == null) {
            return null;
        }
        if (properties == null || properties.hasNoTags()) {
            return id;
        }
        @SuppressWarnings("unchecked")
        List<String> keys = new ArrayList<String>(properties.func_150296_c());
        Collections.sort(keys);
        StringBuilder out = new StringBuilder(id).append('[');
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) {
                out.append(", ");
            }
            String key = keys.get(i);
            out.append(key).append('=').append(properties.getString(key));
        }
        return out.append(']').toString();
    }

    static String normalizeId(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String full = trimmed.indexOf(':') >= 0 ? trimmed : "minecraft:" + trimmed;
        int colon = full.indexOf(':');
        if (colon <= 0 || colon >= full.length() - 1) {
            return null;
        }
        String namespace = full.substring(0, colon);
        String path = full.substring(colon + 1);
        if (!valid(namespace, false) || !valid(path, true)) {
            return null;
        }
        return full;
    }

    private static boolean valid(String text, boolean path) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.'
                    || (path && c == '/');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param blocks         原始 NBT 的 blocks 列表
     * @param paletteMissing 每个调色板项的缺失描述；已注册/无效项为 null
     * @param rawSize        NBT 里的 size；与解码尺寸不一致时不记录
     */
    static void collect(StructureData data, NBTTagList blocks, String[] paletteMissing, int[] rawSize) {
        if (data == null || blocks == null || paletteMissing == null || rawSize == null
                || rawSize.length < 3 || rawSize[0] != data.sizeX || rawSize[1] != data.sizeY
                || rawSize[2] != data.sizeZ) {
            return;
        }
        JsonObject missing = new JsonObject();
        for (int i = 0; i < blocks.tagCount(); i++) {
            NBTTagCompound block = blocks.getCompoundTagAt(i);
            int stateIndex = block.hasKey("state") ? block.getInteger("state") : 0;
            String name = stateIndex >= 0 && stateIndex < paletteMissing.length
                    ? paletteMissing[stateIndex] : null;
            if (name == null) {
                continue;
            }
            int[] pos = StructureCapture.readIntArray(block, "pos");
            if (pos == null || pos.length < 3) {
                continue;
            }
            int x = pos[0];
            int y = pos[1];
            int z = pos[2];
            if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) {
                continue;
            }
            int cell = data.index(x, y, z);
            // 最终格必须为空：已注册方块、处理器输出、合法空气都不会命中这里。
            if (data.cells[cell] < 0) {
                missing.addProperty(Integer.toString(cell), name);
            }
        }
        if (missing.entrySet().size() == 0) {
            return;
        }
        JsonObject source = data.templateSource != null ? data.templateSource : new JsonObject();
        source.add("missingBlocks", missing);
        data.templateSource = source;
    }
}
