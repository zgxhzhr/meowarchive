/**
 * 结构预览数据入口。只依赖浏览器的字节数组与 TextDecoder，无需 DOM 或 WebGL。
 * 输入为 #blob 的完整 textContent。返回方块模型和一张 RGBA 纹理，宽高在 model.atlas。
 */
function decodeStructure(text) {
  const bytes = decompressStructure(text);
  const view = new DataView(bytes.buffer);
  // 容器头为三个编码标识和小端 uint32 元数据长度。布局见 StructureHtmlPacker。
  if (bytes[0] !== 1 || ![0, 12].includes(bytes[1]) || bytes[2] !== 0) {
    throw new Error('不支持的结构编码');
  }
  let cursor = 7 + view.getUint32(3, true);
  const meta = JSON.parse(new TextDecoder().decode(bytes.subarray(7, cursor)));

  function readShort() {
    const value = view.getUint16(cursor, true);
    cursor += 2;
    return value;
  }

  function readVarInt() {
    let value = 0;
    for (let shift = 0; shift < 32; shift += 7) {
      const part = view.getUint8(cursor++);
      value |= (part & 127) << shift;
      if (part < 128) return value;
    }
    throw new Error('结构数据中的变长整数过长');
  }

  // 每个状态的普通四边形从共享浮点字典恢复。透明面等附加字段在 r 里。
  const values = new Float32Array(meta.qvals);
  for (let i = 0; i < values.length; i++, cursor += 4) {
    values[i] = view.getFloat32(cursor, true);
  }
  const states = meta.states.map(state => {
    const q = new Float32Array(state.n);
    for (let i = 0; i < q.length; i++) q[i] = values[readShort()];
    return { id: state.id, translucent: !!state.t, q, ...state.r };
  });

  // 额外几何按 x、y、z、其余属性分四趟编码，位置差分跨数组连续累加。
  const keys = ['extra', 'extraAlpha', 'entityExtra', 'entityAlpha'];
  const previous = [0, 0, 0];
  for (const key of keys) {
    if (key in meta) meta[key] = new Float32Array(meta[key]);
  }
  for (let pass = 0; pass < 4; pass++) {
    for (const key of keys) {
      const faces = meta[key];
      if (!faces) continue;
      for (let i = 0; i < faces.length; i++) {
        const field = i % 23;
        const axis = field < 20 && field % 5 < 3 ? field % 5 : 3;
        if (axis !== pass) continue;
        const value = readVarInt();
        if (axis < 3) previous[axis] += (value >>> 1) ^ -(value & 1);
        faces[i] = (axis === 3 ? value : previous[axis]) / 10000;
      }
    }
  }

  // 两种存储顺序都还原为按层排列的体素表。切层依赖实例按 y 升序排列。
  const [width, height, depth] = meta.size;
  const layer = width * depth;
  const grid = new Int32Array(layer * height).fill(-1);
  const counts = new Uint32Array(states.length);
  let position = -1;
  let positions;
  if (bytes[1] === 12) {
    // x/z/y 稀疏列。0 对应间距表中的一段空气，非零值为状态编号加一。
    let gap = cursor + 4;
    cursor = gap + 4 * view.getUint32(cursor, true);
    for (let i = 0; i < meta.blockCount; i++) {
      let value = view.getUint8(cursor++);
      if (!value) {
        position += view.getUint32(gap, true);
        gap += 4;
        value = view.getUint8(cursor++);
      }
      if (value >= 128) value = (value - 128) * 256 + view.getUint8(cursor++);
      position++;
      const column = Math.floor(position / height);
      const index = (position % height) * layer + (column % depth) * width + Math.floor(column / depth);
      grid[index] = value - 1;
      if (value <= states.length) counts[value - 1]++;
    }
  } else {
    positions = new Uint32Array(meta.blockCount);
    for (let i = 0; i < positions.length; i++) {
      position += readVarInt() + 1;
      positions[i] = position;
    }
    for (const index of positions) {
      const state = readVarInt();
      grid[index] = state;
      if (state < states.length) counts[state]++;
    }
  }
  const hidden = [];
  const instances = states.map((_, i) => new Float32Array(3 * counts[i]));
  counts.fill(0);
  const length = positions ? positions.length : grid.length;
  for (let i = 0; i < length; i++) {
    const index = positions ? positions[i] : i;
    const state = grid[index];
    if (state < 0) continue;
    // 已录到 extra 的方块只保留拾取信息，不再绘制普通实例。
    if (state >= states.length) {
      hidden.push(index);
      continue;
    }
    const coords = instances[state];
    const start = counts[state];
    coords[start] = index % width;
    coords[start + 1] = Math.floor(index / layer);
    coords[start + 2] = Math.floor(index / width) % depth;
    counts[state] += 3;
  }

  // 图集按 16×16 瓦片去重。每个新色号首次出现时，读取其 RGBA 颜色。
  const uniqueTiles = readShort();
  const { w, h } = meta.atlas;
  const tiles = new Uint16Array(w * h / 256);
  for (let i = 0; i < tiles.length; i++) tiles[i] = readShort();
  const palette = new Uint32Array(256);
  const pixels = new Uint32Array(uniqueTiles * 256);
  let colorIndex = cursor;
  cursor += pixels.length;
  for (let tile = 0; tile < uniqueTiles; tile++) {
    let colors = 0;
    for (let i = 0; i < 256; i++) {
      const index = bytes[colorIndex++];
      if (index === colors) {
        palette[colors++] = view.getUint32(cursor, true);
        cursor += 4;
      }
      pixels[tile * 256 + i] = palette[index];
    }
  }
  const texture = new Uint8Array(w * h * 4);
  const source = new Uint8Array(pixels.buffer);
  for (let tile = 0; tile < tiles.length; tile++) {
    let src = tiles[tile] * 1024;
    let dst = (tile * 16 % w + Math.floor(tile * 16 / w) * w * 16) * 4;
    for (let row = 0; row < 16; row++, src += 64, dst += 4 * w) {
      texture.set(source.subarray(src, src + 64), dst);
    }
  }

  const model = { ...meta, states, grid, instances, hidden };
  for (const key of ['qvals', 'hasFifth', 'atlasBytes', 'qB', 'atlasRaw']) delete model[key];
  return { model, texture };
}

// 还原 Java safeEncode。普通字符携带 7 位，转义字符携带 16 位。
function unpackStructureText(text) {
  const bytes = new Uint8Array(text.length * 2);
  let buffer = 0, bits = 0, length = 0;
  for (let i = 0; i < text.length; i++) {
    let value = text.charCodeAt(i);
    if (value < 128) {
      buffer = (buffer << 7) | value;
      bits += 7;
    } else {
      value -= 128;
      const prefix = [0, 13, 60][value >> 9];
      buffer = (buffer << 16) | (prefix << 9) | (value & 511);
      bits += 16;
    }
    while (bits >= 8) {
      bits -= 8;
      bytes[length++] = buffer >>> bits;
    }
  }
  return bytes.subarray(0, length);
}

// 离线页内置 LZMA1 解码器。仅处理导出器写入的已知长度、lp=0 的数据流。
function decompressStructure(text) {
  const bytes = unpackStructureText(text);
  const header = new DataView(bytes.buffer, 0, bytes.length);
  const output = new Uint8Array(header.getUint32(0, true));
  const literalShift = 8 - bytes[4];
  const positionMask = (1 << bytes[5]) - 1;
  let range = 0xffffffff, code = header.getUint32(7), cursor = 11;
  const probabilities = new Uint16Array(8000).fill(1024);

  function normalize() {
    if (range < 0x1000000) {
      range *= 256;
      code = code * 256 + bytes[cursor++];
    }
  }

  function bit(index) {
    const probability = probabilities[index];
    const split = (range >>> 11) * probability;
    if (code < split) {
      probabilities[index] += (2048 - probability) >> 5;
      range = split;
      normalize();
      return 0;
    }
    probabilities[index] -= probability >> 5;
    code -= split;
    range -= split;
    normalize();
    return 1;
  }

  function tree(base, depth) {
    let node = 1;
    while (node < (1 << depth)) node = node * 2 + bit(base + node);
    return node - (1 << depth);
  }

  function reverseTree(base, depth) {
    let value = 0, node = 1;
    for (let i = 0; i < depth; i++) {
      const digit = bit(base + node);
      node = node * 2 + digit;
      value |= digit << i;
    }
    return value;
  }

  function matchLength(base, position) {
    if (!bit(base)) return 2 + tree(base + 2 + position * 8, 3);
    if (!bit(base + 1)) return 10 + tree(base + 34 + position * 8, 3);
    return 18 + tree(base + 66, 8);
  }

  function matchDistance(length) {
    const slot = tree(788 + Math.min(length - 2, 3) * 64, 6);
    if (slot < 4) return slot + 1;
    const shift = (slot >> 1) - 1;
    let distance = (2 + (slot & 1)) << shift;
    if (slot < 14) {
      distance += reverseTree(1044 + distance - slot - 1, shift);
    } else {
      for (let i = shift - 1; i >= 4; i--) {
        range >>>= 1;
        if (code >= range) {
          code -= range;
          distance += 1 << i;
        }
        normalize();
      }
      distance += reverseTree(1158, 4);
    }
    return distance + 1;
  }

  // 最近四个匹配距离。每轮输出一个字面字节，或从已有输出复制一个匹配段。
  let offset = 0, state = 0;
  let distance = 1, second = 1, third = 1, fourth = 1;
  while (offset < output.length) {
    const position = offset & positionMask;
    if (!bit(state * 4 + position)) {
      const base = 1174 + (output[offset - 1] >> literalShift) * 768;
      let node = 1;
      if (state >= 7) {
        let match = output[offset - distance];
        while (node < 256) {
          const predicted = (match >> 7) & 1;
          match <<= 1;
          const digit = bit(base + 256 + predicted * 256 + node);
          node = node * 2 + digit;
          if (predicted !== digit) break;
        }
      }
      while (node < 256) node = node * 2 + bit(base + node);
      output[offset++] = node;
      state = state < 4 ? 0 : state < 10 ? state - 3 : state - 6;
      continue;
    }

    let length;
    if (bit(48 + state)) {
      if (!bit(60 + state)) {
        if (!bit(96 + state * 4 + position)) {
          state = state < 7 ? 9 : 11;
          output[offset] = output[offset - distance];
          offset++;
          continue;
        }
      } else {
        let previous;
        if (!bit(72 + state)) {
          previous = second;
        } else {
          if (!bit(84 + state)) previous = third;
          else {
            previous = fourth;
            fourth = third;
          }
          third = second;
        }
        second = distance;
        distance = previous;
      }
      length = matchLength(466, position);
      state = state < 7 ? 8 : 11;
    } else {
      fourth = third;
      third = second;
      second = distance;
      length = matchLength(144, position);
      state = state < 7 ? 7 : 10;
      distance = matchDistance(length);
    }
    if (distance < 1 || distance > offset || offset + length > output.length) {
      throw new Error('结构 LZMA 数据无效');
    }
    while (length-- > 0) {
      output[offset] = output[offset - distance];
      offset++;
    }
  }
  return output;
}
