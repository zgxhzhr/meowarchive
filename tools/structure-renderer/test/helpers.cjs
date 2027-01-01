'use strict';

// 测试辅助：PNG 编码（覆盖 0–4 五种行过滤器）、合成 fixture、把 decodeStructure 输出反推回 plain JSON。
const zlib = require('node:zlib');

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    table[n] = c >>> 0;
  }
  return table;
})();

function crc32(bytes) {
  let crc = 0xffffffff;
  for (let i = 0; i < bytes.length; i++) crc = CRC_TABLE[(crc ^ bytes[i]) & 0xff] ^ (crc >>> 8);
  return (crc ^ 0xffffffff) >>> 0;
}

function paeth(a, b, c) {
  const p = a + b - c;
  const pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
  if (pa <= pb && pa <= pc) return a;
  return pb <= pc ? b : c;
}

function pngChunk(type, data) {
  const out = Buffer.alloc(12 + data.length);
  out.writeUInt32BE(data.length, 0);
  out.write(type, 4, 'ascii');
  Buffer.from(data).copy(out, 8);
  out.writeUInt32BE(crc32(out.subarray(4, 8 + data.length)), 8 + data.length);
  return out;
}

/**
 * 把 RGBA 像素编成 PNG data URL。行过滤器按 `filterStart + y` 轮换 0–4，
 * 用于覆盖适配层的 PNG 反滤波逻辑。
 */
function pngDataUrl(pixels, width, height, filterStart = 0) {
  const rgba = pixels instanceof Uint8Array ? pixels : Uint8Array.from(pixels);
  if (rgba.length !== width * height * 4) throw new Error('像素长度与尺寸不符');
  const stride = width * 4;
  const raw = Buffer.alloc((stride + 1) * height);
  let prev = Buffer.alloc(stride);
  for (let y = 0; y < height; y++) {
    const row = Buffer.from(rgba.buffer, rgba.byteOffset + y * stride, stride);
    const filter = (filterStart + y) % 5;
    const base = y * (stride + 1);
    raw[base] = filter;
    for (let x = 0; x < stride; x++) {
      const left = x >= 4 ? row[x - 4] : 0;
      const up = prev[x];
      const upLeft = x >= 4 ? prev[x - 4] : 0;
      let value = row[x];
      if (filter === 1) value = (value - left) & 255;
      else if (filter === 2) value = (value - up) & 255;
      else if (filter === 3) value = (value - ((left + up) >> 1)) & 255;
      else if (filter === 4) value = (value - paeth(left, up, upLeft)) & 255;
      raw[base + 1 + x] = value;
    }
    prev = row;
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // RGBA
  ihdr[10] = 0;
  ihdr[11] = 0;
  ihdr[12] = 0;
  const signature = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
  const png = Buffer.concat([
    signature,
    pngChunk('IHDR', ihdr),
    pngChunk('IDAT', zlib.deflateSync(raw)),
    pngChunk('IEND', Buffer.alloc(0))
  ]);
  return 'data:image/png;base64,' + png.toString('base64');
}

function testPixels(width, height) {
  const pixels = new Uint8Array(width * height * 4);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const o = (y * width + x) * 4;
      pixels[o] = (x * 17 + y * 7) & 255;
      pixels[o + 1] = (x * 5 + y * 29 + 40) & 255;
      pixels[o + 2] = (x * 3 + y * 11 + 90) & 255;
      pixels[o + 3] = (x + y) % 5 === 0 ? 0 : (x + y) % 7 === 0 ? 128 : 255;
    }
  }
  return pixels;
}

/** 一个 23 字节面（4 个顶点 x,y,z,u,v + r,g,b），位置覆盖 0..1 的单位面。 */
function face(x0, y0, z0, x1, y1, z1, u0 = 0, v0 = 0, u1 = 1, v1 = 1) {
  return [
    x0, y0, z0, u0, v0,
    x1, y0, z1, u1, v0,
    x1, y1, z1, u1, v1,
    x0, y1, z0, u0, v1,
    1, 1, 1
  ];
}

function cubeQuads() {
  // 六个面，顶点顺序满足 viewer cubeFaces 的对角/掩码检查（坐标 0..1）。
  return [
    ...face(0, 0, 0, 0, 1, 1), // 0,2,4,6 mask 85 (x=0)
    ...face(1, 0, 0, 1, 1, 1), // 1,3,5,7 mask 170 (x=1)
    ...face(0, 0, 0, 1, 1, 0), // 0,1,4,5 mask 51 (z=0)
    ...face(0, 0, 1, 1, 1, 1), // 2,3,6,7 mask 204 (z=1)
    ...face(0, 0, 0, 1, 0, 1), // 0,1,2,3 mask 15 (y=0)
    ...face(0, 1, 0, 1, 1, 1)  // 4,5,6,7 mask 240 (y=1)
  ];
}

/** 合成一个带贴图、额外几何、实体贴片与画作实体的现代（1.14.4–26.4 同形）structure。 */
function makeModernSynthetic() {
  const pixels = testPixels(16, 16);
  const atlasImage = pngDataUrl(pixels, 16, 16, 1);
  const stone = cubeQuads();
  const water = face(0, 0, 0, 1, 1, 0, 0.25, 0.25, 0.75, 0.75);
  const extraQuad = face(0.1, 0.2, 0.3, 0.4, 0.5, 0.6);
  const structure = {
    id: 'example:synthetic',
    exporterVersion: '2.6.0',
    size: [3, 2, 2],
    atlas: { w: 16, h: 16 },
    states: [
      { id: 'Block{minecraft:stone}', name: '石头', englishName: 'Stone', translucent: false, q: stone },
      { id: 'Block{minecraft:water}', translucent: true, q: [], qAlpha: water }
    ],
    blocks: [
      [0, 0, 0, 0],
      [1, 0, 0, 0],
      [2, 0, 0, 1],
      [1, 0, 1, 0],
      [0, 1, 0, 0, 1],
      [1, 1, 0, 1]
    ],
    extra: extraQuad,
    extraAlpha: face(0.2, 0.2, 0.2, 0.8, 0.8, 0.8),
    entityExtra: face(0.3, 0.3, 0.3, 0.7, 0.9, 0.7),
    entityAlpha: face(0.4, 0.4, 0.4, 0.6, 0.8, 0.6),
    blockEntities: { '0': { id: 'minecraft:chest', x: 0, y: 0, z: 0 } },
    entities: [
      { type: 'minecraft:cow', name: '牛', englishName: 'Cow', pos: [1, 0, 1], nbt: '{}', box: [0.7, 0, 0.7, 1.3, 1.4, 1.3] },
      { type: 'minecraft:painting', pos: [2, 0, 1], nbt: '{}', box: [1.6, 0, 0.6, 2.4, 1.2, 1.4] }
    ],
    entitySprites: [
      [1, 0, 1, 1, 2, 0.5, 0.5, 0.75, 0.75],
      [2, 0, 1, 1, 1, 0.5, 0.5, 0.75, 0.75, true]
    ],
    meta: { source: 'test' },
    colors: { stone: '#808080' },
    atlasImage
  };
  return { structure, pixels };
}

/** 旧四版（1.7.10–1.13.2）形态：没有 extra / entityExtra 等键；半透明状态几何在 q；旧 9 项贴片。 */
function makeOld4Synthetic() {
  const pixels = testPixels(16, 16);
  const atlasImage = pngDataUrl(pixels, 16, 16, 3);
  const stone = face(0, 0, 0, 1, 1, 0);
  const water = face(0, 0, 0, 1, 1, 0, 0.25, 0.25, 0.75, 0.75);
  const structure = {
    id: 'example:old4',
    exporterVersion: '2.6.0',
    size: [2, 1, 2],
    atlas: { w: 16, h: 16 },
    states: [
      { id: 'Block{minecraft:stone}', name: '石头', englishName: 'Stone', translucent: false, q: stone },
      { id: 'Block{minecraft:water}', translucent: true, q: water }
    ],
    blocks: [
      [0, 0, 0, 0],
      [1, 0, 0, 1],
      [0, 0, 1, 0]
    ],
    blockEntities: {},
    entities: [
      { type: 'minecraft:cow', name: '牛', englishName: 'Cow', pos: [0, 0, 1], nbt: '{}' },
      { type: 'minecraft:painting', pos: [1, 0, 0], nbt: '{}' }
    ],
    entitySprites: [
      [0, 0, 1, 1, 2, 0.5, 0.5, 0.75, 0.75],
      [1, 0, 0, 1, 1, 0.5, 0.5, 0.75, 0.75]
    ],
    meta: {},
    colors: {},
    terrainMissing: false,
    atlasImage
  };
  return { structure, pixels };
}

/**
 * 把 decodeStructure 的 model 反向写成导出器 plain JSON（用于真实样本往返测试）。
 * `texture` 编成 PNG data URL 填入 atlasImage；若给了 filterStart 则用指定起始过滤器。
 */
function structureFromDecodedModel(model, texture, filterStart = 0) {
  const structure = {};
  for (const key of Object.keys(model)) {
    if (key === 'grid' || key === 'instances' || key === 'hidden' || key === 'blocks' || key === 'blockCount') continue;
    const value = model[key];
    if (key === 'states') {
      structure.states = value.map((state) => {
        const out = {};
        for (const stateKey of Object.keys(state)) {
          const stateValue = state[stateKey];
          if (stateKey === 'q' || stateKey === 'qAlpha') out[stateKey] = Array.from(stateValue);
          else if (ArrayBuffer.isView(stateValue)) out[stateKey] = Array.from(stateValue);
          else out[stateKey] = stateValue;
        }
        return out;
      });
    } else if (ArrayBuffer.isView(value)) {
      structure[key] = Array.from(value);
    } else {
      structure[key] = value;
    }
  }
  const [w, h, d] = model.size;
  const layer = w * d;
  if (model.terrainCounts) {
    // 重建分区 JSON，避免把大型地貌反推成数千万个独立数组。
    const lengths=[], values=[];
    function put(bytes,n) {
      while(n>=128) { bytes.push((n&127)|128); n>>>=7; }
      bytes.push(n);
    }
    for(let z=0;z<d;z+=16) for(let x=0;x<w;x+=16) {
      let previous=0, run=0;
      for(let y=0;y<h;y++) for(let b=0;b<16;b++) for(let a=0;a<16;a++) {
        const id=model.grid[y*layer+(z+b)*w+x+a];
        const code=id<model.states.length ? 2*(id+1) : 2*(id-model.states.length+1)+1;
        if(run && code!==previous) {
          put(lengths,run); put(values,previous); run=0;
        }
        previous=code;
        run++;
      }
      put(lengths,run); put(values,previous);
    }
    delete structure.terrainCounts;
    structure.terrainTiles={version:1,count:model.blockCount,hidden:!!model.hidden.length,
      lengths:Buffer.from(lengths).toString('base64'),values:Buffer.from(values).toString('base64')};
    structure.atlasImage=pngDataUrl(texture,model.atlas.w,model.atlas.h,filterStart);
    return structure;
  }
  const hidden = new Set(model.hidden);
  const blocks = [];
  for (let index = 0; index < model.grid.length; index++) {
    const state = model.grid[index];
    if (state < 0) continue;
    const x = index % w;
    const y = Math.floor(index / layer);
    const z = Math.floor(index / w) % d;
    if (hidden.has(index)) blocks.push([x, y, z, state - model.states.length, 1]);
    else blocks.push([x, y, z, state]);
  }
  structure.blocks = blocks;
  structure.atlasImage = pngDataUrl(texture, model.atlas.w, model.atlas.h, filterStart);
  return structure;
}

module.exports = {
  pngDataUrl,
  testPixels,
  makeModernSynthetic,
  makeOld4Synthetic,
  structureFromDecodedModel,
  face,
  cubeQuads
};
