package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;

/**
 * 把结构预览用的 DATA 打包成二进制容器，再做 raw DEFLATE + base64。
 * 页面打开时用内置 inflateRaw 同步还原出与原 JSON 等价的对象。
 */
final class StructureHtmlPacker {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final String[] JS = {
            "  function inflateRaw(s) {",
            "    let p = 0, bb = 0, bc = 0;",
            "    function bit() { if (bc === 0) { bb = s[p++]; bc = 8; } const v = bb & 1; bb >>>= 1; bc--; return v; }",
            "    function bits(n) { let v = 0; for (let i = 0; i < n; i++) v |= bit() << i; return v; }",
            "    let out = new Uint8Array(1 << 20), olen = 0;",
            "    function ensure(n) {",
            "      if (olen + n > out.length) {",
            "        let sz = out.length;",
            "        while (sz < olen + n) sz *= 2;",
            "        const t = new Uint8Array(sz); t.set(out.subarray(0, olen)); out = t;",
            "      }",
            "    }",
            "    function build(lengths) {",
            "      let max = 0;",
            "      for (let i = 0; i < lengths.length; i++) if (lengths[i] > max) max = lengths[i];",
            "      const cnt = new Array(max + 1).fill(0);",
            "      for (let i = 0; i < lengths.length; i++) if (lengths[i]) cnt[lengths[i]]++;",
            "      const firstCode = new Array(max + 1).fill(0), firstSym = new Array(max + 1).fill(0);",
            "      let code = 0, sym = 0;",
            "      for (let l = 1; l <= max; l++) { code = (code + cnt[l - 1]) << 1; firstCode[l] = code; firstSym[l] = sym; sym += cnt[l]; }",
            "      const offs = firstSym.slice(), syms = new Uint16Array(sym);",
            "      for (let i = 0; i < lengths.length; i++) { const l = lengths[i]; if (l) syms[offs[l]++] = i; }",
            "      return { max, cnt, firstCode, firstSym, syms };",
            "    }",
            "    function dec(t) {",
            "      let code = 0;",
            "      for (let l = 1; l <= t.max; l++) {",
            "        code = (code << 1) | bit();",
            "        if (t.cnt[l] && code >= t.firstCode[l] && code < t.firstCode[l] + t.cnt[l])",
            "          return t.syms[t.firstSym[l] + (code - t.firstCode[l])];",
            "      }",
            "      throw new Error('bad huffman data');",
            "    }",
            "    const lb = [3,4,5,6,7,8,9,10,11,13,15,17,19,23,27,31,35,43,51,59,67,83,99,115,131,163,195,227,258];",
            "    const le = [0,0,0,0,0,0,0,0,1,1,1,1,2,2,2,2,3,3,3,3,4,4,4,4,5,5,5,5,0];",
            "    const db = [1,2,3,4,5,7,9,13,17,25,33,49,65,97,129,193,257,385,513,769,1025,1537,2049,3073,4097,6145,8193,12289,16385,24577];",
            "    const de = [0,0,0,0,1,1,2,2,3,3,4,4,5,5,6,6,7,7,8,8,9,9,10,10,11,11,12,12,13,13];",
            "    let last = 0;",
            "    while (!last) {",
            "      last = bits(1);",
            "      const type = bits(2);",
            "      if (type === 0) {",
            "        bc = 0;",
            "        const len = s[p] | (s[p + 1] << 8), nlen = s[p + 2] | (s[p + 3] << 8); p += 4;",
            "        if ((len ^ 0xffff) !== nlen) throw new Error('bad stored block');",
            "        ensure(len); out.set(s.subarray(p, p + len), olen); olen += len; p += len;",
            "      } else {",
            "        let lt, dt;",
            "        if (type === 1) {",
            "          const fl = new Array(288);",
            "          for (let i = 0; i < 144; i++) fl[i] = 8;",
            "          for (let i = 144; i < 256; i++) fl[i] = 9;",
            "          for (let i = 256; i < 280; i++) fl[i] = 7;",
            "          for (let i = 280; i < 288; i++) fl[i] = 8;",
            "          lt = build(fl); dt = build(new Array(32).fill(5));",
            "        } else if (type === 2) {",
            "          const hlit = bits(5) + 257, hdist = bits(5) + 1, hclen = bits(4) + 4;",
            "          const ord = [16,17,18,0,8,7,9,6,10,5,11,4,12,3,13,2,14,1,15];",
            "          const cl = new Array(19).fill(0);",
            "          for (let i = 0; i < hclen; i++) cl[ord[i]] = bits(3);",
            "          const ct = build(cl), lens = [];",
            "          while (lens.length < hlit + hdist) {",
            "            const sym = dec(ct);",
            "            if (sym < 16) lens.push(sym);",
            "            else if (sym === 16) { const prev = lens[lens.length - 1]; let r = bits(2) + 3; while (r--) lens.push(prev); }",
            "            else if (sym === 17) { let r = bits(3) + 3; while (r--) lens.push(0); }",
            "            else { let r = bits(7) + 11; while (r--) lens.push(0); }",
            "          }",
            "          lt = build(lens.slice(0, hlit));",
            "          dt = build(lens.slice(hlit, hlit + hdist));",
            "        } else throw new Error('bad block type');",
            "        for (;;) {",
            "          const sym = dec(lt);",
            "          if (sym < 256) { ensure(1); out[olen++] = sym; }",
            "          else if (sym === 256) break;",
            "          else {",
            "            const li = sym - 257, dist_i = 0;",
            "            const len = lb[li] + (le[li] ? bits(le[li]) : 0);",
            "            const di = dec(dt);",
            "            const dist = db[di] + (de[di] ? bits(de[di]) : 0);",
            "            ensure(len);",
            "            let from = olen - dist;",
            "            for (let i = 0; i < len; i++) out[olen++] = out[from++];",
            "          }",
            "        }",
            "      }",
            "    }",
            "    return out.subarray(0, olen);",
            "  }",
            "const bin = atob(B64), src = new Uint8Array(bin.length);",
            "for (let i = 0; i < bin.length; i++) src[i] = bin.charCodeAt(i);",
            "const raw = inflateRaw(src);",
            "const dv = new DataView(raw.buffer, raw.byteOffset, raw.byteLength);",
            "const td = new TextDecoder();",
            "let p = 0;",
            "const metaLen = dv.getUint32(p, true); p += 4;",
            "const meta = JSON.parse(td.decode(raw.subarray(p, p + metaLen))); p += metaLen;",
            "const qv = meta.qvals;",
            "const qB = meta.qB === 4 ? 4 : 2;",
            "const states = meta.states.map(function (s) {",
            "  const q = new Array(s.n);",
            "  for (let i = 0; i < s.n; i++) {",
            "    if (qB === 4) { q[i] = qv[dv.getUint32(p, true)]; p += 4; }",
            "    else { q[i] = qv[dv.getUint16(p, true)]; p += 2; }",
            "  }",
            "  const o = {};",
            "  if (s.id !== undefined) o.id = s.id;",
            "  o.translucent = !!s.t;",
            "  o.q = q;",
            "  if (s.r) for (const k in s.r) o[k] = s.r[k];",
            "  return o;",
            "});",
            "function v() { let r = 0, sh = 0, b; do { b = raw[p++]; r += (b & 127) * Math.pow(2, sh); sh += 7; } while (b & 128); return r; }",
            "function zz(n) { return (n >>> 1) ^ -(n & 1); }",
            "const blocks = [];",
            "let x = 0, y = 0, z = 0;",
            "for (let i = 0; i < meta.blockCount; i++) {",
            "  x += zz(v()); y += zz(v()); z += zz(v());",
            "  blocks.push([x, y, z, 0]);",
            "}",
            "for (let i = 0; i < meta.blockCount; i++) blocks[i][3] = v();",
            "if (meta.hasFifth) {",
            "  for (let i = 0; i < meta.blockCount; i++) { const f = v(); if (f) blocks[i].push(f - 1); }",
            "}",
            "let atlasImage = '';",
            "if (meta.atlasRaw !== undefined) atlasImage = meta.atlasRaw;",
            "else if (meta.atlasBytes > 0) {",
            "  const png = raw.subarray(p, p + meta.atlasBytes);",
            "  let sb = '';",
            "  for (let i = 0; i < png.length; i += 0x8000) sb += String.fromCharCode.apply(null, png.subarray(i, i + 0x8000));",
            "  atlasImage = 'data:image/png;base64,' + btoa(sb);",
            "}",
            "const out = {};",
            "for (const k in meta) {",
            "  if (k === 'states' || k === 'qvals' || k === 'blockCount' || k === 'hasFifth' || k === 'atlasBytes' || k === 'qB' || k === 'atlasRaw') continue;",
            "  out[k] = meta[k];",
            "}",
            "out.states = states;",
            "out.blocks = blocks;",
            "out.atlasImage = atlasImage;",
            "return out;"
    };

    private StructureHtmlPacker() {
    }

    /** 返回可直接替换 `const DATA = __DATA__;` 中 __DATA__ 的 JS 表达式；失败返回 null。 */
    static String pack(JsonObject root) {
        try {
            return packOrThrow(root);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String packOrThrow(JsonObject root) {
        JsonObject meta = new JsonObject();
        for (Map.Entry<String, JsonElement> e : root.entrySet()) {
            String k = e.getKey();
            if ("states".equals(k) || "blocks".equals(k) || "atlasImage".equals(k)) {
                continue;
            }
            meta.add(k, e.getValue());
        }

        // states：保留元信息，q 数值放进全局字典
        List<Double> qvals = new ArrayList<Double>();
        Map<String, Integer> qmap = new LinkedHashMap<String, Integer>();
        List<Integer> qidx = new ArrayList<Integer>();
        JsonArray statesMeta = new JsonArray();
        JsonArray states = root.getAsJsonArray("states");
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
                    rest.add(k, fe.getValue());
                }
                if (rest.entrySet().size() > 0) {
                    sm.add("r", rest);
                }
                statesMeta.add(sm);
                for (JsonElement qe : q) {
                    double value = qe.getAsDouble();
                    String key = Double.toString(value);
                    Integer idx = qmap.get(key);
                    if (idx == null) {
                        idx = qvals.size();
                        qmap.put(key, idx);
                        qvals.add(value);
                    }
                    qidx.add(idx);
                }
            }
        }

        // blocks：坐标差分 zigzag + LEB128，状态索引与第五项分开存
        JsonArray blocks = root.getAsJsonArray("blocks");
        int blockCount = blocks == null ? 0 : blocks.size();
        boolean hasFifth = false;
        if (blocks != null) {
            for (JsonElement be : blocks) {
                if (be.getAsJsonArray().size() > 4) {
                    hasFifth = true;
                    break;
                }
            }
        }
        ByteArrayOutputStream pos = new ByteArrayOutputStream();
        ByteArrayOutputStream st = new ByteArrayOutputStream();
        ByteArrayOutputStream fl = new ByteArrayOutputStream();
        int px = 0, py = 0, pz = 0;
        if (blocks != null) {
            for (JsonElement be : blocks) {
                JsonArray b = be.getAsJsonArray();
                int x = b.get(0).getAsInt();
                int y = b.get(1).getAsInt();
                int z = b.get(2).getAsInt();
                int state = b.size() > 3 ? b.get(3).getAsInt() : 0;
                writeVar(pos, zigzag(x - px));
                writeVar(pos, zigzag(y - py));
                writeVar(pos, zigzag(z - pz));
                px = x;
                py = y;
                pz = z;
                writeVar(st, state);
                if (hasFifth) {
                    int f = b.size() > 4 ? b.get(4).getAsInt() : -1;
                    writeVar(fl, f + 1);
                }
            }
        }

        // 图集：PNG data URL 转回原始字节，非 PNG 原样放 meta
        int atlasBytes = 0;
        String atlasRaw = null;
        byte[] png = null;
        JsonElement ae = root.get("atlasImage");
        if (ae != null && ae.isJsonPrimitive()) {
            String url = ae.getAsString();
            String prefix = "data:image/png;base64,";
            if (url.startsWith(prefix)) {
                try {
                    png = Base64.getDecoder().decode(url.substring(prefix.length()));
                    atlasBytes = png.length;
                } catch (IllegalArgumentException ex) {
                    png = null;
                }
            }
            if (png == null) {
                atlasRaw = url;
            }
        } else if (ae != null) {
            atlasRaw = GSON.toJson(ae);
        }
        if (atlasRaw != null) {
            meta.addProperty("atlasRaw", atlasRaw);
        }
        meta.addProperty("blockCount", blockCount);
        meta.addProperty("hasFifth", hasFifth);
        meta.addProperty("atlasBytes", atlasBytes);
        int qBytes = qvals.size() > 65535 ? 4 : 2;
        meta.addProperty("qB", qBytes);
        JsonArray qv = new JsonArray();
        for (Double v : qvals) {
            qv.add(new JsonPrimitive(v));
        }
        meta.add("qvals", qv);
        meta.add("states", statesMeta);

        byte[] metaBytes = GSON.toJson(meta).getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        int ml = metaBytes.length;
        payload.write(ml & 255);
        payload.write((ml >>> 8) & 255);
        payload.write((ml >>> 16) & 255);
        payload.write((ml >>> 24) & 255);
        payload.write(metaBytes, 0, metaBytes.length);
        for (Integer idx : qidx) {
            payload.write(idx & 255);
            if (qBytes == 4) {
                payload.write((idx >>> 8) & 255);
                payload.write((idx >>> 16) & 255);
                payload.write((idx >>> 24) & 255);
            } else {
                payload.write((idx >>> 8) & 255);
            }
        }
        byte[] pb = pos.toByteArray();
        payload.write(pb, 0, pb.length);
        byte[] sb = st.toByteArray();
        payload.write(sb, 0, sb.length);
        if (hasFifth) {
            byte[] fb = fl.toByteArray();
            payload.write(fb, 0, fb.length);
        }
        if (png != null) {
            payload.write(png, 0, png.length);
        }

        byte[] raw = payload.toByteArray();
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION, true);
        deflater.setInput(raw);
        deflater.finish();
        ByteArrayOutputStream compressed = new ByteArrayOutputStream(raw.length / 2 + 64);
        byte[] buf = new byte[8192];
        while (!deflater.finished()) {
            int n = deflater.deflate(buf);
            if (n <= 0) {
                break;
            }
            compressed.write(buf, 0, n);
        }
        deflater.end();
        String b64 = Base64.getEncoder().encodeToString(compressed.toByteArray());
        StringBuilder out = new StringBuilder(b64.length() + 12000);
        out.append("(function () {\n  const B64 = '").append(b64).append("';\n");
        for (String line : JS) {
            out.append(line).append('\n');
        }
        out.append("})()");
        return out.toString();
    }

    private static int zigzag(int v) {
        return v >= 0 ? v * 2 : -v * 2 - 1;
    }

    private static void writeVar(ByteArrayOutputStream out, int v) {
        while (v >= 128) {
            out.write((v & 127) | 128);
            v >>>= 7;
        }
        out.write(v);
    }
}
