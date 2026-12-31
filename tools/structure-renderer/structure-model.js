/**
 * MeowArchive 结构预览 JSON → 统一渲染器模型适配层。
 *
 * 适用输入：
 *  - `<ns>_structures.jsonl` 每行（推荐取 `row.structure`）或 `structures/<path>.json` 的完整
 *    `structure` 对象（1.7.10–26.4 全部版本；群系/维度 `data` 模型同形时也可用）；
 *  - meowarchive-v1 压缩字符串与 HTML #blob 共用 codec.js 的 decodeStructure。
 *
 * 输出与 `codec.js` 的 `decodeStructure` 保持一致：
 *  - 模型：`{...meta, states, grid, instances, hidden, blockCount}`，`blocks`/`atlasImage` 已移除；
 *    1.14.4+ 恒有 `extra/extraAlpha/entityExtra/entityAlpha`（空数组会被省略，与打包数据一致）；
 *    旧四版（1.7.10–1.13.2）没有这些键，且半透明状态把几何放在 `states[].q` 里（配
 *    `translucent: true`）——这里按 `qAlpha` 归一化，使现代 viewer 的透明 pass 行为一致。
 *  - 贴图：`atlasImage`（PNG data URL）解码为 RGBA `Uint8Array`（与 `#blob` 的 texture 同格式）。
 *
 * 浏览器与 Node（>= 18，含 DecompressionStream/Blob/Response）通用；挂到 `globalThis.MeowArchiveStructure`，
 * 同时支持 CommonJS `module.exports`。不修改传入的 JSON 对象。
 */
(function (global) {
  'use strict';

  var EXTRA_KEYS = ['extra', 'extraAlpha', 'entityExtra', 'entityAlpha'];
  var PNG_SIGNATURE = [137, 80, 78, 71, 13, 10, 26, 10];

  function toFloat32(value) {
    if (value instanceof Float32Array) return value;
    return Float32Array.from(value || []);
  }

  function posKey(pos) {
    return pos[0] + ',' + pos[1] + ',' + pos[2];
  }

  /** 旧数据兼容：9 项贴片（1.14.4 对齐前、旧四版旧数据）缺第 10 项常显标记，按画作实体位置补 true。 */
  function normalizeEntitySprites(model) {
    var sprites = model.entitySprites;
    if (!Array.isArray(sprites) || !sprites.length) {
      if (Array.isArray(sprites) && !sprites.length) delete model.entitySprites;
      return;
    }
    var paintings = new Set();
    var entities = model.entities;
    if (Array.isArray(entities)) {
      for (var i = 0; i < entities.length; i++) {
        var entity = entities[i];
        if (entity && entity.type === 'minecraft:painting' && Array.isArray(entity.pos)) {
          paintings.add(posKey(entity.pos));
        }
      }
    }
    model.entitySprites = sprites.map(function (sprite) {
      var copy = Array.from(sprite);
      if (copy.length < 10 && paintings.has(posKey(copy))) copy.push(true);
      return copy;
    });
  }

  /**
   * 纯逻辑：把导出的 `structure` JSON 转成现代 viewer 的 model 形状（不处理贴图）。
   * 同步、无 DOM/WebGL 依赖，可在 Node 测试里直接对照 `decodeStructure` 的输出。
   */
  function modelFromStructure(structure, decodeBlob) {
    if (!structure || typeof structure !== 'object' || Array.isArray(structure)) {
      throw new TypeError('结构数据必须是一个 JSON 对象');
    }
    var size = structure.size;
    var atlas = structure.atlas;
    var rawStates = structure.states;
    if (!Array.isArray(size) || size.length < 3) throw new Error('结构数据缺少 size（[宽, 高, 深]）');
    if (!atlas || !(atlas.w > 0) || !(atlas.h > 0)) throw new Error('结构数据缺少 atlas 尺寸');
    if (!Array.isArray(rawStates)) throw new Error('结构数据缺少 states');

    var w = size[0], h = size[1], d = size[2];
    if (!(w > 0 && h > 0 && d > 0)) throw new Error('结构 size 必须为正整数');
    var layer = w * d;
    // 当前导出器：1.14.4+ 的根 JSON 恒写 extra/extraAlpha/entityExtra/entityAlpha；旧四版没有这些键。
    // 旧四版只有 states[].translucent + q，没有 qAlpha；现代数据把混色四边形放进 qAlpha。
    var legacy = !('extra' in structure) && !('entityExtra' in structure);

    var states = rawStates.map(function (raw, index) {
      if (!raw || typeof raw !== 'object') throw new Error('states[' + index + '] 不是对象');
      var state = Object.assign({}, raw);
      var q = toFloat32(raw.q);
      var hasQAlpha = Object.prototype.hasOwnProperty.call(raw, 'qAlpha');
      // 与 packed #blob 解码结果保持一致：q 是 Float32Array，qAlpha 保留普通数字数组
      //（viewer 的 inset/makeMesh 对两者都支持；解码后的真实数据就是这种混合形态）。
      var qAlpha = hasQAlpha ? Array.from(raw.qAlpha || []) : null;
      if (legacy && raw.translucent && !hasQAlpha && q.length) {
        // 旧四版整状态走透明 pass：几何在 q 里。归一化到 qAlpha，现代 viewer 才会按半透明绘制。
        qAlpha = Array.from(q);
        q = new Float32Array(0);
      }
      state.translucent = !!raw.translucent;
      state.q = q;
      if (qAlpha !== null) state.qAlpha = qAlpha;
      else delete state.qAlpha;
      return state;
    });

    var model = Object.assign({}, structure);
    for (var k = 0; k < EXTRA_KEYS.length; k++) {
      var key = EXTRA_KEYS[k];
      if (Array.isArray(structure[key]) && structure[key].length) {
        model[key] = toFloat32(structure[key]);
      } else {
        delete model[key];
      }
    }
    delete model.blocks;
    delete model.atlasImage;
    delete model.grid;
    delete model.instances;
    delete model.hidden;
    model.atlas = { w: atlas.w, h: atlas.h };
    model.states = states;

    // blocks → grid / instances / hidden，与 codec.js 的 decodeStructure 输出同形。
    var blocks = Array.isArray(structure.blocks) ? structure.blocks : [];
    if (structure.terrainTiles) {
      var decoder = decodeBlob || global.decodeStructure;
      if (!decoder || !decoder.readTerrainJson) throw new Error('地貌 JSON 需要新版 assets/codec.js');
      model.terrainCounts = decoder.readTerrainJson(model);
      normalizeEntitySprites(model);
      return model;
    }
    var Grid = states.length <= 16384 ? Int16Array : Int32Array;
    var grid = new Grid(layer * h).fill(-1);
    var hidden = [];
    for (var b = 0; b < blocks.length; b++) {
      var block = blocks[b];
      if (!Array.isArray(block) || block.length < 4) continue;
      var x = block[0], y = block[1], z = block[2];
      if (!(x >= 0 && x < w && y >= 0 && y < h && z >= 0 && z < d)) continue;
      var stateIndex = block[3];
      var cell = y * layer + z * w + x;
      var isHidden = block.length > 4 && block[4] !== 0 && block[4] !== false;
      if (isHidden) {
        // 与 codec 一致：额外几何格在 grid 里先存 state + states.length，等 viewer 消费完再减回去。
        grid[cell] = stateIndex + states.length;
        hidden.push(cell);
      } else {
        grid[cell] = stateIndex;
      }
    }
    if (hidden.length) hidden.sort(function (a, b2) { return a - b2; });

    var counts = new Uint32Array(states.length);
    for (var cell = 0; cell < grid.length; cell++) {
      var value = grid[cell];
      if (value >= 0 && value < states.length) counts[value]++;
    }
    var instances = states.map(function (_, i) { return new Float32Array(3 * counts[i]); });
    counts.fill(0);
    for (var index = 0; index < grid.length; index++) {
      var state = grid[index];
      if (state < 0 || state >= states.length) continue;
      var coords = instances[state];
      var start = counts[state];
      coords[start] = index % w;
      coords[start + 1] = Math.floor(index / layer);
      coords[start + 2] = Math.floor(index / w) % d;
      counts[state] += 3;
    }
    if (typeof model.blockCount !== 'number') model.blockCount = blocks.length;
    model.grid = grid;
    model.instances = instances;
    model.hidden = hidden;
    normalizeEntitySprites(model);
    return model;
  }

  // ===== 贴图（atlasImage）解码 =====

  function decodeBase64(text) {
    var clean = String(text).replace(/\s+/g, '');
    if (typeof atob === 'function') {
      var binary = atob(clean);
      var out = new Uint8Array(binary.length);
      for (var i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
      return out;
    }
    if (typeof Buffer !== 'undefined') return new Uint8Array(Buffer.from(clean, 'base64'));
    throw new Error('当前环境没有 base64 解码能力');
  }

  function readU32BE(bytes, offset) {
    return ((bytes[offset] << 24) | (bytes[offset + 1] << 16) | (bytes[offset + 2] << 8) | bytes[offset + 3]) >>> 0;
  }

  async function inflateZlib(bytes) {
    if (typeof DecompressionStream === 'function' && typeof Blob === 'function' && typeof Response === 'function') {
      var stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('deflate'));
      return new Uint8Array(await new Response(stream).arrayBuffer());
    }
    throw new Error('当前环境不支持 DecompressionStream，无法纯 JS 解压 PNG');
  }

  function paeth(a, b, c) {
    var p = a + b - c;
    var pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
    if (pa <= pb && pa <= pc) return a;
    return pb <= pc ? b : c;
  }

  /**
   * 纯 JS 解码 PNG（8 位、非隔行、灰度/RGB/索引/RGBA）。返回 {width, height, pixels: RGBA Uint8Array}。
   * 导出器的 atlasImage 由 Java ImageIO 写出，通常就是 8 位 RGBA，这里不依赖 canvas。
   */
  async function decodePngBytes(bytes) {
    for (var s = 0; s < PNG_SIGNATURE.length; s++) {
      if (bytes[s] !== PNG_SIGNATURE[s]) throw new Error('atlasImage 不是合法的 PNG');
    }
    var width = 0, height = 0, bitDepth = 0, colorType = 0, interlace = 0;
    var palette = null, transparency = null;
    var idat = [];
    var offset = 8;
    while (offset + 8 <= bytes.length) {
      var length = readU32BE(bytes, offset);
      var type = String.fromCharCode(bytes[offset + 4], bytes[offset + 5], bytes[offset + 6], bytes[offset + 7]);
      var data = bytes.subarray(offset + 8, offset + 8 + length);
      offset += 12 + length;
      if (type === 'IHDR') {
        width = readU32BE(data, 0);
        height = readU32BE(data, 4);
        bitDepth = data[8];
        colorType = data[9];
        interlace = data[12];
      } else if (type === 'PLTE') {
        palette = data;
      } else if (type === 'tRNS') {
        transparency = data;
      } else if (type === 'IDAT') {
        idat.push(data);
      } else if (type === 'IEND') {
        break;
      }
    }
    if (bitDepth !== 8 || interlace !== 0) {
      throw new Error('不支持的 PNG 格式（需要 8 位非隔行，实际 bitDepth=' + bitDepth + ', interlace=' + interlace + '）');
    }
    var channels = { 0: 1, 2: 3, 3: 1, 4: 2, 6: 4 }[colorType];
    if (!channels) throw new Error('不支持的 PNG 颜色类型 ' + colorType);
    var total = 0;
    for (var c = 0; c < idat.length; c++) total += idat[c].length;
    var compressed = new Uint8Array(total);
    var cursor = 0;
    for (var part = 0; part < idat.length; part++) {
      compressed.set(idat[part], cursor);
      cursor += idat[part].length;
    }
    var raw = await inflateZlib(compressed);
    var stride = width * channels;
    if (raw.length < (stride + 1) * height) throw new Error('PNG 像素数据不完整');
    var pixels = new Uint8Array(width * height * 4);
    var previous = new Uint8Array(stride);
    for (var y = 0; y < height; y++) {
      var base = y * (stride + 1);
      var filter = raw[base];
      var row = raw.subarray(base + 1, base + 1 + stride);
      var current = new Uint8Array(stride);
      for (var x = 0; x < stride; x++) {
        var a = x >= channels ? current[x - channels] : 0;
        var up = previous[x];
        var c2 = x >= channels ? previous[x - channels] : 0;
        var value = row[x];
        if (filter === 1) value += a;
        else if (filter === 2) value += up;
        else if (filter === 3) value += (a + up) >> 1;
        else if (filter === 4) value += paeth(a, up, c2);
        else if (filter !== 0) throw new Error('不支持的 PNG 行过滤器 ' + filter);
        current[x] = value & 255;
      }
      for (var px = 0; px < width; px++) {
        var o = (y * width + px) * 4;
        if (colorType === 6) {
          pixels[o] = current[px * 4];
          pixels[o + 1] = current[px * 4 + 1];
          pixels[o + 2] = current[px * 4 + 2];
          pixels[o + 3] = current[px * 4 + 3];
        } else if (colorType === 2) {
          pixels[o] = current[px * 3];
          pixels[o + 1] = current[px * 3 + 1];
          pixels[o + 2] = current[px * 3 + 2];
          pixels[o + 3] = 255;
        } else if (colorType === 0) {
          var gray = current[px];
          pixels[o] = gray;
          pixels[o + 1] = gray;
          pixels[o + 2] = gray;
          pixels[o + 3] = 255;
        } else if (colorType === 4) {
          var grayAlpha = current[px * 2];
          pixels[o] = grayAlpha;
          pixels[o + 1] = grayAlpha;
          pixels[o + 2] = grayAlpha;
          pixels[o + 3] = current[px * 2 + 1];
        } else if (colorType === 3) {
          var idx = current[px];
          if (!palette || idx * 3 + 2 >= palette.length) throw new Error('PNG 调色板索引越界');
          pixels[o] = palette[idx * 3];
          pixels[o + 1] = palette[idx * 3 + 1];
          pixels[o + 2] = palette[idx * 3 + 2];
          pixels[o + 3] = transparency && idx < transparency.length ? transparency[idx] : 255;
        }
      }
      previous = current;
    }
    return { width: width, height: height, pixels: pixels };
  }

  /** canvas/Image 回退：纯 JS 路径失败或 PNG 用了更高位深/隔行时使用。 */
  async function decodePngWithCanvas(dataUrl) {
    try {
      if (typeof createImageBitmap === 'function' && typeof OffscreenCanvas === 'function' && typeof fetch === 'function') {
        var blob = await (await fetch(dataUrl)).blob();
        var bitmap = await createImageBitmap(blob);
        var canvas = new OffscreenCanvas(bitmap.width, bitmap.height);
        var context = canvas.getContext('2d');
        context.drawImage(bitmap, 0, 0);
        var image = context.getImageData(0, 0, bitmap.width, bitmap.height);
        return { width: bitmap.width, height: bitmap.height, pixels: new Uint8Array(image.data) };
      }
      if (typeof Image !== 'undefined' && typeof document !== 'undefined') {
        var img = await new Promise(function (resolve, reject) {
          var image = new Image();
          image.onload = function () { resolve(image); };
          image.onerror = function () { reject(new Error('atlasImage 图片加载失败')); };
          image.src = dataUrl;
        });
        var element = document.createElement('canvas');
        element.width = img.naturalWidth;
        element.height = img.naturalHeight;
        var ctx = element.getContext('2d');
        ctx.drawImage(img, 0, 0);
        var data = ctx.getImageData(0, 0, element.width, element.height);
        return { width: element.width, height: element.height, pixels: new Uint8Array(data.data) };
      }
    } catch (ignored) {
      return null;
    }
    return null;
  }

  /** 把 `structure.atlasImage`（PNG data URL）解码为 RGBA Uint8Array，并核对 atlas 尺寸。 */
  async function decodeAtlasImage(dataUrl, width, height) {
    if (typeof dataUrl !== 'string' || !dataUrl) throw new TypeError('atlasImage 必须是非空的 PNG data URL 字符串');
    var comma = dataUrl.indexOf(',');
    if (comma < 0 || !/^data:image\/png;base64/i.test(dataUrl.slice(0, comma + 1))) {
      throw new Error('atlasImage 不是 PNG data URL');
    }
    var bytes = decodeBase64(dataUrl.slice(comma + 1));
    var decoded;
    try {
      decoded = await decodePngBytes(bytes);
    } catch (pngError) {
      var fallback = await decodePngWithCanvas(dataUrl);
      if (!fallback) throw pngError;
      decoded = fallback;
    }
    if (decoded.width !== width || decoded.height !== height) {
      throw new Error('atlasImage 尺寸 ' + decoded.width + '×' + decoded.height + ' 与 atlas ' + width + '×' + height + ' 不一致');
    }
    return decoded.pixels;
  }

  /**
   * 异步：`structure` JSON → `{model, texture}`，与 `decodeStructure(#blob)` 的返回值同形，
   * 可直接交给 `renderStructure(model, texture)`。
   */
  async function decodeStructureJson(structure, decodeBlob) {
    if (typeof structure === 'string') {
      var decoder = decodeBlob || global.decodeStructure;
      if (typeof decoder !== 'function') throw new Error('压缩模型需要加载 assets/codec.js 或传入 decodeStructure');
      var result = await decoder(structure);
      normalizeEntitySprites(result.model);
      return result;
    }
    var model = modelFromStructure(structure, decodeBlob);
    if (!structure.atlasImage) throw new Error('结构数据缺少 atlasImage（贴图 data URL）');
    var texture = await decodeAtlasImage(structure.atlasImage, model.atlas.w, model.atlas.h);
    return { model: model, texture: texture };
  }

  // ===== JSONL / JSON / HTML 读取辅助 =====

  /** 解析 `<ns>_structures.jsonl` 文本（每行一条 JSON；空行忽略）。 */
  function parseStructuresJsonl(text) {
    var rows = [];
    var lines = String(text).split(/\r?\n/);
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].trim();
      if (!line) continue;
      var row;
      try {
        row = JSON.parse(line);
      } catch (error) {
        throw new Error('JSONL 第 ' + (i + 1) + ' 行不是合法 JSON：' + error.message);
      }
      rows.push(row);
    }
    return rows;
  }

  /** 取一行里的模型对象或压缩字符串（结构 JSONL 用 structure，群系/维度用 data）。 */
  function structureOfRow(row) {
    if (!row || typeof row !== 'object') return null;
    if (row.encoding === 'meowarchive-v1') {
      var blob = row.structure !== undefined ? row.structure : row.data;
      return typeof blob === 'string' && blob.length ? blob : null;
    }
    if (row.encoding) return null;
    if (row.structure && typeof row.structure === 'object') return row.structure;
    if (row.data && typeof row.data === 'object') return row.data;
    return null;
  }

  /** 判断一行是否带可渲染模型（导出失败/空占位行的 structure 是 {}，这里返回 false）。 */
  function hasStructureData(row) {
    var structure = structureOfRow(row);
    if (typeof structure === 'string') return true;
    return !!(structure && Array.isArray(structure.size) && structure.size.length >= 3 &&
      Array.isArray(structure.states) && structure.atlas && structure.atlas.w > 0 && structure.atlas.h > 0);
  }

  /**
   * 读取一个 JSONL 或单个结构 JSON 文本，返回行数组：
   *  - JSONL：原样解析每行；
   *  - 单个结构 JSON（`structures/<path>.json`）：包成一行 `{name, registerName, kind: 'structure', structure}`；
   *  - 单行 JSONL 里那种 `{name, structure}` 包装对象也兼容。
   */
  function rowsFromText(text) {
    var trimmed = String(text || '').trim();
    if (!trimmed) return [];
    if (trimmed.charAt(0) === '{') {
      try {
        var whole = JSON.parse(trimmed);
        if (whole && typeof whole === 'object' && !Array.isArray(whole)) {
          var inner = structureOfRow(whole);
          if (inner) return [whole];
          if (Array.isArray(whole.states) || Array.isArray(whole.blocks) || Array.isArray(whole.size)) {
            var id = whole.id || '';
            return [{ name: id, registerName: id, kind: 'structure', kindName: '结构', structure: whole }];
          }
        }
      } catch (ignored) {
        // 多行 JSONL 整体不是合法 JSON，按行解析。
      }
    }
    return parseStructuresJsonl(text);
  }

  /** 从导出 HTML 里取出 `#blob` 文本（保留首尾空白；可直接喂 `decodeStructure`）。找不到返回 null。 */
  function extractBlobFromHtml(html) {
    var match = /<script[^>]*\bid=["']blob["'][^>]*>([\s\S]*?)<\/script>/i.exec(String(html || ''));
    return match ? match[1] : null;
  }

  var api = {
    modelFromStructure: modelFromStructure,
    decodeStructureJson: decodeStructureJson,
    decodeAtlasImage: decodeAtlasImage,
    parseStructuresJsonl: parseStructuresJsonl,
    rowsFromText: rowsFromText,
    structureOfRow: structureOfRow,
    hasStructureData: hasStructureData,
    extractBlobFromHtml: extractBlobFromHtml
  };

  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  global.MeowArchiveStructure = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
