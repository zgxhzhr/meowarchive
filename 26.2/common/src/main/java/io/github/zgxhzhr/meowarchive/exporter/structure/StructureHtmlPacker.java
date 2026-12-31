package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.LZMAOutputStream;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 结构预览 HTML 的紧凑容器与压缩：
 *
 * <p>先把结构数据编成二进制容器（meta JSON + 全局 qvals float32 表 + 状态索引 +
 * 量化差分的四边形 + 方块位置/状态游程 + 图集瓦片去重/调色板），再用 LZMA1 压缩，
 * 最后把字节流编码成不会破坏 HTML/脚本的安全字符文本。
 */
public final class StructureHtmlPacker {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int SCALE = 10000;

    private StructureHtmlPacker() {
    }

    /**
     * 只编码模型与图集，供站点或独立预览页共用。返回值交给 codec.js 的 decodeStructure。
     *
     * @param model 结构数据，已有的 atlasImage 字段会被跳过
     * @param texture 与模型 UV 对应的纹理图集
     * @return 保留首尾空白的完整数据段
     */
    public static String pack(JsonObject model, BufferedImage texture) {
        return packText(packContainer(model, texture));
    }

    /** 将模型和图集写入同一个二进制容器。 */
    static byte[] packContainer(JsonObject root, BufferedImage atlasImage) {
        JsonObject meta = new JsonObject();
        for (Map.Entry<String, JsonElement> e : root.entrySet()) {
            String k = e.getKey();
            if ("terrainTiles".equals(k) || "states".equals(k) || "blocks".equals(k) || "atlasImage".equals(k)
                    || "extra".equals(k) || "extraAlpha".equals(k)
                    || "entityExtra".equals(k) || "entityAlpha".equals(k)) {
                continue;
            }
            meta.add(k, e.getValue());
        }

        // states：数值进全局字典，状态里只留 uint16 索引
        List<Double> qvals = new ArrayList<>();
        Map<Double, Integer> qmap = new LinkedHashMap<>();
        List<Integer> qidx = new ArrayList<>();
        JsonArray statesMeta = new JsonArray();
        JsonArray states = root.getAsJsonArray("states");
        int stateCount = states == null ? 0 : states.size();
        if (states != null) {
            for (JsonElement se : states) {
                JsonObject s = se.getAsJsonObject();
                JsonObject sm = new JsonObject();
                if (s.has("id")) {
                    sm.add("id", s.get("id"));
                }
                boolean translucent = s.has("translucent") && s.get("translucent").getAsBoolean();
                sm.addProperty("t", translucent ? 1 : 0);
                JsonArray q = s.has("q") ? s.getAsJsonArray("q") : new JsonArray();
                sm.addProperty("n", q.size());
                JsonObject rest = new JsonObject();
                for (Map.Entry<String, JsonElement> fe : s.entrySet()) {
                    String k = fe.getKey();
                    if ("id".equals(k) || "translucent".equals(k) || "q".equals(k)) {
                        continue;
                    }
                    rest.add(k, "qAlpha".equals(k)
                            ? StructureUv.compactCopy(fe.getValue().getAsJsonArray()) : fe.getValue());
                }
                if (!rest.entrySet().isEmpty()) {
                    sm.add("r", rest);
                }
                statesMeta.add(sm);
                for (int i = 0; i < q.size(); i++) {
                    double value = StructureUv.compact(q.get(i), i).getAsDouble();
                    Integer idx = qmap.get(value);
                    if (idx == null) {
                        idx = qvals.size();
                        qmap.put(value, idx);
                        qvals.add(value);
                    }
                    qidx.add(idx);
                }
            }
        }

        StructureBlocks blocks = root.has("terrainTiles")
                ? TerrainTiles.pack(root.getAsJsonObject("terrainTiles"))
                : StructureBlocks.encode(root.getAsJsonArray("blocks"), root.getAsJsonArray("size"), stateCount);

        // 四边形数组：量化到 1/10000，坐标按轴差分，4 趟分开存
        boolean anyQuad = false;
        for (String key : StructureUv.EXTRA_KEYS) {
            JsonArray arr = root.getAsJsonArray(key);
            if (arr != null && arr.size() > 0) {
                meta.addProperty(key, arr.size());
                anyQuad = true;
            }
        }
        ByteArrayOutputStream quadBytes = new ByteArrayOutputStream();
        if (anyQuad) {
            long[] prev = new long[3];
            for (int pass = 0; pass < 4; pass++) {
                for (String key : StructureUv.EXTRA_KEYS) {
                    JsonArray arr = root.getAsJsonArray(key);
                    if (arr == null) {
                        continue;
                    }
                    for (int i = 0; i < arr.size(); i++) {
                        int k = i % 23;
                        int j = (k < 20 && k % 5 < 3) ? (k % 5) : 3;
                        if (j != pass) {
                            continue;
                        }
                        long q = StructureUv.isUv(i) ? Math.round(arr.get(i).getAsFloat() * SCALE)
                                : Math.round(arr.get(i).getAsDouble() * SCALE);
                        if (j < 3) {
                            long delta = q - prev[j];
                            prev[j] = q;
                            writeVar(quadBytes, zigzagLong(delta));
                        } else {
                            writeVar(quadBytes, Math.max(0L, q));
                        }
                    }
                }
            }
        }

        // 图集：16x16 瓦片去重 + 每瓦片 256 色索引调色板
        AtlasTileData tileData = packAtlas(atlasImage);
        int atlasW = atlasImage.getWidth();
        int atlasH = atlasImage.getHeight();

        meta.addProperty("blockCount", blocks.count());
        meta.addProperty("hasFifth", blocks.hasFifth());
        meta.addProperty("qB", 2);
        meta.addProperty("qvals", qvals.size());
        meta.add("states", statesMeta);
        JsonObject atlasJson = new JsonObject();
        atlasJson.addProperty("w", atlasW);
        atlasJson.addProperty("h", atlasH);
        meta.add("atlas", atlasJson);

        byte[] metaBytes = GSON.toJson(meta).getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] header = new byte[7];
        header[0] = 1; // 图集使用调色板编码
        header[1] = blocks.encoding();
        header[2] = 0; // 四边形：4 趟
        header[3] = (byte) (metaBytes.length & 255);
        header[4] = (byte) ((metaBytes.length >>> 8) & 255);
        header[5] = (byte) ((metaBytes.length >>> 16) & 255);
        header[6] = (byte) ((metaBytes.length >>> 24) & 255);
        out.writeBytes(header);
        out.writeBytes(metaBytes);

        // qvals float32 LE
        for (Double v : qvals) {
            int bits = Float.floatToIntBits(v.floatValue());
            out.write(bits & 255);
            out.write((bits >>> 8) & 255);
            out.write((bits >>> 16) & 255);
            out.write((bits >>> 24) & 255);
        }
        // states 索引 uint16 LE
        for (Integer idx : qidx) {
            out.write(idx & 255);
            out.write((idx >>> 8) & 255);
        }
        out.writeBytes(quadBytes.toByteArray());
        out.writeBytes(blocks.bytes());

        // 图集：n + 瓦片表 + 索引 + 颜色定义
        out.write(tileData.uniqueCount & 255);
        out.write((tileData.uniqueCount >>> 8) & 255);
        for (int t : tileData.tiles) {
            out.write(t & 255);
            out.write((t >>> 8) & 255);
        }
        out.writeBytes(tileData.indexBytes);
        out.writeBytes(tileData.colorBytes);
        return out.toByteArray();
    }

    private static final class AtlasTileData {
        int uniqueCount;
        int[] tiles;
        byte[] indexBytes;
        byte[] colorBytes;
    }

    private static AtlasTileData packAtlas(BufferedImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        int cols = w / 16;
        int rows = h / 16;
        int slots = cols * rows;
        int[] pixels = image.getRGB(0, 0, w, h, null, 0, w);
        Map<String, Integer> dedup = new LinkedHashMap<>();
        List<int[]> uniqueTiles = new ArrayList<>();
        int[] tiles = new int[slots];
        for (int slot = 0; slot < slots; slot++) {
            int tx = (slot % cols) * 16;
            int ty = (slot / cols) * 16;
            int[] tile = new int[256];
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    tile[y * 16 + x] = pixels[(ty + y) * w + tx + x];
                }
            }
            String key = tileKey(tile);
            Integer index = dedup.get(key);
            if (index == null) {
                index = uniqueTiles.size();
                dedup.put(key, index);
                uniqueTiles.add(tile);
            }
            tiles[slot] = index;
        }
        int n = uniqueTiles.size();
        ByteArrayOutputStream indices = new ByteArrayOutputStream(n * 256);
        ByteArrayOutputStream colors = new ByteArrayOutputStream(n * 64);
        for (int[] tile : uniqueTiles) {
            Map<Integer, Integer> palette = new LinkedHashMap<>();
            for (int px : tile) {
                Integer pi = palette.get(px);
                if (pi == null) {
                    pi = palette.size();
                    palette.put(px, pi);
                    int r = (px >> 16) & 255;
                    int g = (px >> 8) & 255;
                    int b = px & 255;
                    int a = (px >>> 24) & 255;
                    colors.write(r);
                    colors.write(g);
                    colors.write(b);
                    colors.write(a);
                }
                indices.write(pi);
            }
        }
        AtlasTileData data = new AtlasTileData();
        data.uniqueCount = n;
        data.tiles = tiles;
        data.indexBytes = indices.toByteArray();
        data.colorBytes = colors.toByteArray();
        return data;
    }

    private static String tileKey(int[] tile) {
        byte[] bytes = new byte[tile.length * 4];
        for (int i = 0; i < tile.length; i++) {
            int v = tile[i];
            bytes[i * 4] = (byte) (v >>> 24);
            bytes[i * 4 + 1] = (byte) (v >>> 16);
            bytes[i * 4 + 2] = (byte) (v >>> 8);
            bytes[i * 4 + 3] = (byte) v;
        }
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }

    /** 把原始字节用 LZMA1 压缩，再编码成安全字符文本；页面 decodeStructure() 可直接还原。 */
    private static String packText(byte[] data) {
        try {
            LZMA2Options options = new LZMA2Options();
            options.setLc(2);
            options.setLp(0);
            options.setPb(1);
            // 大型结构中长重复段较多，延长匹配搜索；小结构保留默认搜索成本。
            if (data.length >= (1 << 20)) {
                options.setNiceLen(224);
            }
            int dict = 1 << 16;
            while (dict < data.length && dict < (1 << 24)) {
                dict <<= 1;
            }
            options.setDictSize(dict);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (LZMAOutputStream stream = new LZMAOutputStream(bos, options, false)) {
                stream.write(data);
                stream.finish();
            }
            byte[] raw = bos.toByteArray();
            ByteArrayOutputStream wrapped = new ByteArrayOutputStream(raw.length + 7);
            int len = data.length;
            wrapped.write(len & 255);
            wrapped.write((len >>> 8) & 255);
            wrapped.write((len >>> 16) & 255);
            wrapped.write((len >>> 24) & 255);
            wrapped.write(options.getLc());
            wrapped.write(options.getPb());
            wrapped.write(options.getLp());
            if (raw.length <= 1) {
                return "";
            }
            // XZ 的原始流首字节是 range coder 的初始 cache 0；页面解码器跳过 7 字节头后读取 code
            wrapped.write(raw, 1, raw.length - 1);
            return safeEncode(wrapped.toByteArray());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * 把字节流按 7 bit 一段编码：普通值直接写 ASCII 字符；
     * 0 / 13 / 60（NUL、CR、'<'，会破坏 HTML/脚本文本）改成 16 bit 转义字符。
     */
    static String safeEncode(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 8 / 7 + 8);
        long bitbuf = 0;
        int bits = 0;
        int pos = 0;
        int total = bytes.length;
        while (true) {
            while (bits < 16 && pos < total) {
                bitbuf = (bitbuf << 8) | (bytes[pos++] & 255L);
                bits += 8;
            }
            if (bits == 0) {
                break;
            }
            if (bits >= 7) {
                int v = (int) ((bitbuf >>> (bits - 7)) & 127L);
                if (v == 0 || v == 13 || v == 60) {
                    int esc = v == 0 ? 0 : (v == 13 ? 1 : 2);
                    int low;
                    if (bits >= 16) {
                        low = (int) ((bitbuf >>> (bits - 16)) & 511L);
                        bits -= 16;
                        bitbuf = bits == 0 ? 0 : (bitbuf & ((1L << bits) - 1));
                    } else {
                        int rem = bits - 7;
                        low = rem > 0 ? (int) ((bitbuf & ((1L << rem) - 1)) << (9 - rem)) : 0;
                        bits = 0;
                        bitbuf = 0;
                    }
                    sb.append((char) (128 + esc * 512 + low));
                    continue;
                }
                sb.append((char) v);
                bits -= 7;
                bitbuf = bits == 0 ? 0 : (bitbuf & ((1L << bits) - 1));
            } else {
                int v = (int) ((bitbuf << (7 - bits)) & 127L);
                // 最后一组至少有一个填充位。只改填充位，避免 HTML 解析器替换 NUL 或读到 '<'。
                // 补零后的 v 一定为偶数，不会出现 CR (13)。
                sb.append((char) (v == 0 || v == 60 ? v | 1 : v));
                break;
            }
            if (bits == 0 && pos >= total) {
                break;
            }
        }
        return sb.toString();
    }

    private static long zigzagLong(long v) {
        return v >= 0 ? v * 2 : -v * 2 - 1;
    }

    static void writeVar(ByteArrayOutputStream out, long v) {
        while (v >= 128) {
            out.write((int) ((v & 127) | 128));
            v >>>= 7;
        }
        out.write((int) v);
    }
}
