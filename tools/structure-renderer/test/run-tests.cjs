'use strict';

// tools/structure-renderer 离线测试：不依赖浏览器与网络。
// 运行：node tools/structure-renderer/test/run-tests.cjs

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const TOOL = path.resolve(__dirname, '..');
const REPO = path.resolve(TOOL, '..', '..');
const ASSETS = path.join(TOOL, 'assets');
const adapter = require(path.join(TOOL, 'structure-model.js'));
const helpers = require('./helpers.cjs');

const ASSET_NAMES = ['codec.js', 'motion.js', 'preview.css', 'preview.html', 'viewer.js'];

function loadCodec() {
  const context = {
    TextDecoder, DataView, Uint8Array, Uint16Array, Uint32Array, Int32Array, Float32Array,
    ArrayBuffer, Math, JSON, atob, console, String, Error, Object, Number
  };
  vm.createContext(context);
  vm.runInContext(fs.readFileSync(path.join(ASSETS, 'codec.js'), 'utf8'), context, { filename: 'assets/codec.js' });
  return context.decodeStructure;
}

/** 跨 realm、允许 TypedArray/普通数组互比的深度相等（大样本不复制数组，避免内存放大）。 */
function sameValue(a, b) {
  if (ArrayBuffer.isView(a) || ArrayBuffer.isView(b)) {
    if (!ArrayBuffer.isView(a) || !ArrayBuffer.isView(b) || a.length !== b.length) return false;
    for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
    return true;
  }
  if (Array.isArray(a) || Array.isArray(b)) {
    if (!Array.isArray(a) || !Array.isArray(b) || a.length !== b.length) return false;
    for (let i = 0; i < a.length; i++) if (!sameValue(a[i], b[i])) return false;
    return true;
  }
  if (a && b && typeof a === 'object' && typeof b === 'object') {
    const keysA = Object.keys(a).filter((key) => a[key] !== undefined).sort();
    const keysB = Object.keys(b).filter((key) => b[key] !== undefined).sort();
    if (keysA.length !== keysB.length) return false;
    for (let i = 0; i < keysA.length; i++) {
      if (keysA[i] !== keysB[i] || !sameValue(a[keysA[i]], b[keysB[i]])) return false;
    }
    return true;
  }
  return a === b;
}

function firstDiff(a, b, at) {
  if (ArrayBuffer.isView(a) || ArrayBuffer.isView(b)) {
    if (!ArrayBuffer.isView(a)) return `${at}：实际是 ${typeof a}，期望 TypedArray`;
    if (!ArrayBuffer.isView(b)) return `${at}：实际是 TypedArray，期望 ${typeof b}`;
    if (a.length !== b.length) return `${at}：长度 ${a.length} != ${b.length}`;
    for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return `${at}[${i}]：${a[i]} != ${b[i]}`;
    return at;
  }
  if (Array.isArray(a) || Array.isArray(b)) {
    if (!Array.isArray(a) || !Array.isArray(b)) return `${at}：数组类型不一致`;
    if (a.length !== b.length) return `${at}：长度 ${a.length} != ${b.length}`;
    for (let i = 0; i < a.length; i++) {
      if (!sameValue(a[i], b[i])) return firstDiff(a[i], b[i], `${at}[${i}]`);
    }
    return at;
  }
  if (a && b && typeof a === 'object' && typeof b === 'object') {
    const keysA = Object.keys(a).filter((key) => a[key] !== undefined).sort();
    const keysB = Object.keys(b).filter((key) => b[key] !== undefined).sort();
    for (const key of keysA) {
      if (!(key in b)) return `${at}.${key}：实际存在、期望缺失`;
    }
    for (const key of keysB) {
      if (!(key in a)) return `${at}.${key}：实际缺失、期望存在`;
      if (!sameValue(a[key], b[key])) return firstDiff(a[key], b[key], `${at}.${key}`);
    }
    return at;
  }
  return `${at}：${String(a)} != ${String(b)}`;
}

function assertSameModel(actual, expected, label) {
  if (!sameValue(actual, expected)) {
    assert.fail((label ? label + '：' : '') + '模型不一致，首个差异 ' + firstDiff(actual, expected, 'model'));
  }
}

function assertSameBytes(actual, expected, label) {
  const a = Buffer.from(actual.buffer, actual.byteOffset, actual.length);
  const b = Buffer.from(expected.buffer, expected.byteOffset, expected.length);
  assert.equal(a.length, b.length, (label || '') + ' 字节长度不一致');
  assert.ok(a.equals(b), (label || '') + ' 像素字节不一致');
}

function readBlobFixture() {
  const text = fs.readFileSync(path.join(__dirname, 'fixtures', 'the_retreat.blob.txt'), 'utf8');
  return text.replace(/\n$/, ''); // fixture 末尾仅追加了一个换行；#blob 本身不含换行
}

const tests = [];
function test(name, fn) { tests.push({ name, fn }); }

const flow=vm.runInNewContext(fs.readFileSync(path.join(ASSETS,'motion.js'),'utf8')+
  '\n({createFluidField,createFluidSimulation,fluidTiles,fluidGeometry,coolingModels,rockGeometry})');
function fluidSample(width,height,depth=1) {
  const grid=new Int32Array(width*height*depth).fill(-1);
  const states=['water','stone','water','bubble_column','lava','water'].map(id=>({id:'Block{minecraft:'+id+'}'}));
  const model={size:[width,height,depth],grid,states,motion:{shapes:[0,8191,0,0,0,0]}};
  const occupied=new Set();
  function field(name='water',dimension) {
    const levels=name==='water'?{0:0,2:1,3:-1,5:8}:{4:0};
    return flow.createFluidField(model,name,{levels,still:[0,0,16,16],flow:[0,0,16,16]},occupied,dimension);
  }
  return {grid,model,field};
}

test('围住的竖井、平台开口和悬崖能逐格下落，实体碰撞面仍挡水',()=>{
  const shaft=fluidSample(3,5,3);
  shaft.grid.fill(1);
  for(let y=0;y<4;y++) shaft.grid[y*9+4]=-1;
  shaft.grid[40]=0;
  const f=shaft.field();
  for(let k=1;k<=4;k++) {
    assert.ok(f.step());
    assert.equal(f.cells.size,k+1);
    assert.equal(f.cells.get(40-9*k),8);
  }
  const edge=fluidSample(4,3);
  edge.grid[4]=edge.grid[5]=edge.grid[8]=1;
  edge.grid[9]=0;
  const water=edge.field();
  water.step();
  assert.equal(water.cells.get(10),1);
  water.step();
  assert.equal(water.cells.get(6),8);
  assert.ok(!water.cells.has(5));
  assert.equal(edge.grid[10],-1);
});

test('落地后铺开，双水源汇流，断流消退，固定水体和异种流体不被覆盖',()=>{
  const fall=fluidSample(3,3);
  fall.grid.fill(1,0,3);fall.grid[7]=0;
  const f=fall.field();f.step();f.step();
  assert.equal(f.cells.get(3),1);
  assert.equal(f.cells.get(5),1);
  const pool=fluidSample(3,2);
  pool.grid.fill(1,0,3);pool.grid[3]=pool.grid[5]=0;
  const w=pool.field();w.step();
  assert.equal(w.cells.get(4),0);
  assert.equal(w.step(),false);
  const dry=fluidSample(3,1);dry.grid[1]=2;
  const stream=dry.field();stream.step();assert.equal(stream.cells.size,0);
  const mixed=fluidSample(5,1);mixed.grid.set([0,-1,4,-1,3]);
  const a=mixed.field(),b=mixed.field('lava');
  a.step();b.step();
  for (const i of b.cells.keys()) assert.ok(!a.cells.has(i));
  assert.equal(a.cells.get(4),-1);
  assert.equal(b.cells.get(3),2);
  assert.equal(b.delay,30);
});

test('默认主世界，维度切换影响岩浆的刻数和距离，保留导出时的源',()=>{
  for (const [dimension,delay,reach] of [[undefined,30,3],['the_end',30,3],['the_nether',10,7]]) {
    const s=fluidSample(10,2);
    s.model.meta={terrainSource:{dimension:'minecraft:the_nether'}};
    s.grid.fill(1,0,10);
    s.grid[10]=4;
    const lava=s.field('lava',dimension);
    assert.equal(lava.delay,delay);
    for(let n=0;n<10;n++) lava.step();
    assert.equal(lava.cells.size,reach+1);
    assert.equal(s.grid[11],-1);
  }
});

test('两股对流只在有支撑的双源之间成源，碰撞面隔断供水',()=>{
  const s=fluidSample(7,2);
  s.grid.fill(1,0,7);
  s.grid[7]=s.grid[13]=0;
  const field=s.field();
  for (let n=0;n<10;n++) field.step();
  assert.deepEqual(Array.from({length:7},(_,i)=>field.cells.get(i+7)),[0,1,2,3,2,1,0]);
  const drop=fluidSample(3,2);
  drop.grid.set([1,-1,1,0,-1,0]);
  const gap=drop.field();
  gap.step();gap.step();
  assert.equal(gap.cells.get(4),1);
  assert.equal(gap.cells.get(1),8);
  const wall=fluidSample(3,2);
  wall.grid.set([1,1,1,0,-1,3]);
  wall.model.motion.shapes[3]=64<<4;
  const blocked=wall.field();
  blocked.step();
  assert.equal(blocked.cells.get(4),1);
});

test('水寻找最近落差，等距分流，离开水源的残流逐步消退',()=>{
  for (const left of [0,1]) {
    const s=fluidSample(7,2);
    s.grid.fill(1,0,7);
    s.grid[left]=s.grid[5]=-1;
    s.grid[10]=0;
    const f=s.field();
    f.step();
    assert.equal(f.cells.has(9),left===1);
    assert.equal(f.cells.get(11),1);
    f.step();f.step();
    assert.equal(f.cells.get(5),8);
  }
  const s=fluidSample(5,2);
  s.grid.fill(1,0,5);s.grid[6]=s.grid[7]=s.grid[8]=2;
  const f=s.field();
  for (let i=0;i<10;i++) f.step();
  assert.equal(f.cells.size,0);
});

test('水岩浆接触按方向和源状态生成石材，重置不修改快照，水和岩浆独立计时',()=>{
  function mix(data,dim) {
    const s=fluidSample(3,data.length/3);
    s.grid.set(data);
    s.model.states.push({id:'minecraft:lava'});
    s.model.motion.shapes.push(0);
    s.model.motion.fluids={lava:{levels:{4:0,6:2}},water:{levels:{0:0,3:-1}}};
    return {sim:flow.createFluidSimulation(s.model,dim),...s};
  }
  for(const [id,kind] of [[4,'obsidian'],[6,'cobblestone']]) {
    const {sim,grid,model}=mix([1,1,1,0,1,1,1,id,1,1,0,1]);
    sim.tick();
    assert.equal(sim.blocks.get(7),kind);
    assert.ok(sim.water.solid(7) && !sim.lava.cells.has(7));
    assert.equal(grid[7],id);
    const reset=flow.createFluidSimulation(model,'the_end',sim.blocks);
    assert.equal(reset.blocks.size,0);
    assert.ok(reset.lava.cells.has(7));
  }
  const {sim}=mix([1,1,1,0,-1,4]);
  for(let n=1;n<5;n++) assert.equal(sim.tick(),false);
  sim.tick();
  assert.equal(sim.water.cells.get(4),1);
  assert.equal(sim.blocks.get(5),'obsidian');
  for (const [dim,ticks] of [['overworld',30],['the_nether',10],['the_end',30]]) {
    const {sim}=mix([1,0,1,1,4,1],dim);
    for(let n=1;n<ticks;n++) sim.tick();
    assert.equal(sim.blocks.size,0);
    sim.tick();
    assert.equal(sim.blocks.get(1),'stone');
    assert.ok(!sim.water.cells.has(1) && sim.lava.cells.has(4));
    for(let n=0;n<ticks;n++) sim.tick();
    assert.ok(!sim.lava.cells.has(1));
  }
});

test('流体分区延迟建网格，边界变化只重建受影响区域，不丢面',()=>{
  const sample=fluidSample(49,2), atlas={w:16,h:16};
  sample.grid.fill(1,0,49);
  sample.grid[49+15]=0;sample.grid[49+48]=3;
  const field=sample.field(),meshes=[];
  let uploads=0,deleted=0;
  const gl={deleteVertexArray(){deleted++;},deleteBuffer(){}};
  const invalidate=flow.fluidTiles(field,atlas,meshes,faces=>{
    uploads++;
    return {vao:{},count:faces.length/23*6};
  },gl);
  assert.equal(uploads,0);
  for(const m of meshes) m.ensure();
  assert.equal(uploads,2);
  assert.ok(field.step(invalidate));
  assert.equal(uploads,2);
  for(const m of meshes) {m.ensure();m.ensure();}
  assert.equal(uploads,4);
  assert.equal(deleted,1);
  assert.equal(meshes.reduce((n,m)=>n+m.count,0),flow.fluidGeometry(field,atlas).length/23*6);
});

test('统一预览器与全部现代版本资源逐字节一致，1.14.4 保留自身兼容变体', () => {
  const unifiedVersions = [
    '1.15.2', '1.16.5', '1.17.1', '1.18.2', '1.19.2', '1.19.3', '1.19.4',
    '1.20.1', '1.20.2', '1.20.4', '1.20.6', '1.21.1', '1.21.2', '1.21.4',
    '1.21.5', '1.21.8', '1.21.10', '1.21.11', '26.1.2', '26.2', '26.3', '26.4'
  ];
  const read = (version, name) => fs.readFileSync(path.join(REPO, version, 'common', 'src', 'main', 'resources', 'meowarchive', 'structure', name));
  assert.deepEqual(read('1.20.1','terrain.js'),fs.readFileSync(path.join(ASSETS,'terrain.js')));
  for (const name of ASSET_NAMES) {
    const bundled = fs.readFileSync(path.join(ASSETS, name));
    for (const version of unifiedVersions) {
      assert.ok(bundled.equals(read(version, name)), `assets/${name} 与 ${version} 不一致`);
    }
  }
  // 1.14.4 使用固定管线实体贴片的兼容版 viewer.js，其余四个资源仍与统一版一致。
  for (const name of ASSET_NAMES) {
    if (name === 'viewer.js') continue;
    const bundled = fs.readFileSync(path.join(ASSETS, name));
    assert.ok(bundled.equals(read('1.14.4', name)), `assets/${name} 与 1.14.4 不一致`);
  }
  const legacyViewer = read('1.14.4', 'viewer.js').toString('utf8');
  const bundledViewer = fs.readFileSync(path.join(ASSETS, 'viewer.js'), 'utf8');
  assert.ok(!fs.readFileSync(path.join(REPO, '1.14.4', 'common', 'src', 'main', 'resources', 'meowarchive', 'structure', 'viewer.js')).equals(fs.readFileSync(path.join(ASSETS, 'viewer.js'))),
    '1.14.4 应保留自身兼容变体而不是覆盖为统一版');
  for (const marker of [
    "model.templateSource?.missingBlocks?.[index]",
    "const height=/(?:^|[:_])(?:rug|carpet|mat)$/.test(id) ? 1/16 : 1;",
    "缺失方块 · 模板记录",
    "导出时未注册此方块，选框仅示意模板位置。"
  ]) {
    assert.ok(legacyViewer.includes(marker), `1.14.4 兼容 viewer 缺少缺失方块拾取片段：${marker}`);
    assert.ok(bundledViewer.includes(marker), `统一 viewer 缺少缺失方块拾取片段：${marker}`);
  }
});

test('缺失方块只保留拾取信息，不能生成实体网格或遮挡', () => {
  const { structure } = helpers.makeModernSynthetic();
  const before = adapter.modelFromStructure(structure);
  structure.templateSource = { missingBlocks: { 0: 'demo:cabinet[facing=south]' } };
  const model = adapter.modelFromStructure(structure);
  assert.equal(model.templateSource.missingBlocks[0], 'demo:cabinet[facing=south]');
  assert.deepEqual(model.grid, before.grid);
  assert.deepEqual(model.instances, before.instances);
});

test('真实 #blob 样本：decodeStructure 与 modelFromStructure(反推 JSON) 等价，PNG 贴图还原一致', async () => {
  const decodeStructure = loadCodec();
  const blob = readBlobFixture();
  const reference = decodeStructure(blob);
  assert.equal(reference.model.id, 'touhou_little_maid_spell:the_retreat');
  assert.ok(reference.model.states.length > 0);
  assert.ok(reference.model.motion, '样本应包含 motion');
  assert.ok(reference.model.instances.length > 0);

  const structure = helpers.structureFromDecodedModel(reference.model, reference.texture, 0);
  const model = adapter.modelFromStructure(structure);
  assertSameModel(model, reference.model, 'modelFromStructure');

  const decoded = await adapter.decodeStructureJson(structure);
  assertSameModel(decoded.model, reference.model, 'decodeStructureJson');
  assertSameBytes(decoded.texture, reference.texture, '真实样本贴图');
});

test('本地 previews 里的真实导出样本（含额外几何/实体/motion）往返一致', async () => {
  const previewsDir = path.join(REPO, 'previews');
  if (!fs.existsSync(previewsDir)) {
    console.log('  （跳过：本地 previews/ 不存在）');
    return;
  }
  const decodeStructure = loadCodec();
  const files = fs.readdirSync(previewsDir).filter((name) => name.endsWith('.html'));
  let checked = 0;
  for (const file of files) {
    const html = fs.readFileSync(path.join(previewsDir, file), 'utf8');
    const blob = adapter.extractBlobFromHtml(html);
    if (blob === null) continue;
    const reference = decodeStructure(blob);
    const structure = helpers.structureFromDecodedModel(reference.model, reference.texture, checked % 5);
    const model = adapter.modelFromStructure(structure,decodeStructure);
    assertSameModel(model, reference.model, file);
    const decoded = await adapter.decodeStructureJson(structure,decodeStructure);
    assertSameBytes(decoded.texture, reference.texture, file);
    checked++;
    console.log(`  ✓ ${file}（states=${reference.model.states.length}，entities=${reference.model.entities?.length || 0}）`);
  }
  if (checked === 0) console.log('  （previews/ 里没有带 #blob 的样本，跳过）');
});

test('结构索引容量包含隐藏格，分区 JSON 保留跨区块引用和计数', () => {
  const sample=helpers.makeModernSynthetic().structure;
  sample.size=[1,1,1];
  for(const n of [16384,16385]) {
    sample.states=Array(n).fill({id:'test:stone'});
    sample.blocks=[[0,0,0,n-1,1]];
    const {grid}=adapter.modelFromStructure(sample);
    assert.equal(grid[0],2*n-1);
    assert.equal(grid.BYTES_PER_ELEMENT,n===16384?2:4);
  }
  const decode=loadCodec();
  const terrain={size:[32,256,16],atlas:{w:16,h:16},states:[{id:'test:stone'}],
    terrainTiles:{version:1,count:131072,lengths:'gIAEAA==',values:'AgA='}};
  const m=adapter.modelFromStructure(terrain,decode);
  assert.equal(m.blockCount,131072);
  assert.equal(m.terrainCounts[0],131072);
  assert.ok(m.grid.every(x=>x===0));
  assert.equal(m.instances[0].length,0);
  terrain.terrainTiles.values='AgE=';
  assert.throws(()=>adapter.modelFromStructure(terrain,decode),/区块引用/);
});

test('合成现代 fixture：blocks→grid/instances/hidden、额外几何、实体贴片、贴图解码', async () => {
  const { structure, pixels } = helpers.makeModernSynthetic();
  const snapshot = JSON.stringify(structure);
  const model = adapter.modelFromStructure(structure);
  assert.equal(JSON.stringify(structure), snapshot, 'modelFromStructure 不应修改输入对象');

  // 状态与半透明：现代数据不动 q/qAlpha
  assert.equal(model.states.length, 2);
  assert.ok(model.states[0].q instanceof Float32Array);
  assert.equal(model.states[0].q.length, 138);
  assert.equal(model.states[1].translucent, true);
  assert.equal(model.states[1].q.length, 0);
  assert.equal(model.states[1].qAlpha.length, 23);

  // 额外几何 / 实体几何保持 Float32Array
  for (const key of ['extra', 'extraAlpha', 'entityExtra', 'entityAlpha']) {
    assert.ok(model[key] instanceof Float32Array, key + ' 应为 Float32Array');
    assert.equal(model[key].length, 23);
  }

  // blocks → grid/instances/hidden（size [3,2,2]）
  assert.equal(model.grid.length, 12);
  assert.deepEqual(Array.from(model.grid), [0, 0, 1, -1, 0, -1, 2, 1, -1, -1, -1, -1]);
  assert.deepEqual(Array.from(model.hidden), [6]);
  assert.equal(model.instances.length, 2);
  assert.deepEqual(Array.from(model.instances[0]), [0, 0, 0, 1, 0, 0, 1, 0, 1]);
  assert.deepEqual(Array.from(model.instances[1]), [2, 0, 0, 1, 1, 0]);
  assert.equal(model.blockCount, 6);
  assert.equal('blocks' in model, false);
  assert.equal('atlasImage' in model, false);
  assert.equal('entitySprites' in model, true);
  assert.deepEqual(model.entitySprites, structure.entitySprites);
  assert.deepEqual(model.entities, structure.entities);
  assert.deepEqual(model.blockEntities, structure.blockEntities);
  assert.equal(model.atlas.w, 16);

  // 贴图（PNG 行过滤器轮换 1,2,3,4,0）
  const { model: decodedModel, texture } = await adapter.decodeStructureJson(structure);
  assert.equal(decodedModel.states.length, 2);
  assert.deepEqual(Array.from(texture), Array.from(pixels));
});

test('1.14.4 形态：现代字段齐全时不做旧四版 translucency 迁移；旧 9 项画作贴片补 [9]，普通贴片保持不动', () => {
  const { structure } = helpers.makeModernSynthetic();
  // 加一个现代语义的半透明状态：q 与 qAlpha 都有（pass-through 标志 + 混色四边形），不能被迁移
  structure.states.push({
    id: 'Block{minecraft:glass}',
    translucent: true,
    q: helpers.face(0, 0, 0, 1, 1, 0),
    qAlpha: helpers.face(0.1, 0.1, 0.1, 0.9, 0.9, 0.9)
  });
  // 模拟本轮对齐前的 1.14.4 导出：9 项贴片（无第 10 项常显标记），实体 box 已在
  structure.entitySprites = [
    [1, 0, 1, 1, 2, 0.5, 0.5, 0.75, 0.75],
    [2, 0, 1, 1, 1, 0.5, 0.5, 0.75, 0.75]
  ];
  structure.extra = []; // 现代根 JSON 恒有这些键（哪怕为空），旧四版没有
  structure.extraAlpha = [];
  const model = adapter.modelFromStructure(structure);
  const glass = model.states[2];
  assert.equal(glass.translucent, true);
  assert.equal(glass.q.length, 23, '现代 translucent 标志不应把 q 迁到 qAlpha');
  assert.equal(glass.qAlpha.length, 23);
  assert.equal(model.entitySprites.length, 2);
  assert.equal(model.entitySprites[0].length, 9, '普通贴片不补第十项');
  assert.equal(model.entitySprites[1].length, 10, '画作贴片按实体位置补 [9]=true');
  assert.equal(model.entitySprites[1][9], true);
  assert.deepEqual(model.entities[1].box, [1.6, 0, 0.6, 2.4, 1.2, 1.4]);
});

test('旧四版形态：无 extra*/entityExtra*；translucent 状态 q→qAlpha；无 box/9 项贴片保持兼容', async () => {
  const { structure, pixels } = helpers.makeOld4Synthetic();
  const snapshot = JSON.stringify(structure);
  const model = adapter.modelFromStructure(structure);
  assert.equal(JSON.stringify(structure), snapshot, 'modelFromStructure 不应修改输入对象');

  assert.equal('extra' in model, false);
  assert.equal('extraAlpha' in model, false);
  assert.equal('entityExtra' in model, false);
  assert.equal('entityAlpha' in model, false);

  // 不透明状态原样保留；旧四版半透明状态迁到 qAlpha、q 清空
  assert.equal(model.states[0].translucent, false);
  assert.equal(model.states[0].q.length, 23);
  assert.equal('qAlpha' in model.states[0], false);
  assert.equal(model.states[1].translucent, true);
  assert.equal(model.states[1].q.length, 0);
  assert.equal(model.states[1].qAlpha.length, 23);
  assert.deepEqual(Array.from(model.states[1].qAlpha), structure.states[1].q);

  // size [2,1,2]：grid / instances
  assert.deepEqual(Array.from(model.grid), [0, 1, 0, -1]);
  assert.deepEqual(Array.from(model.hidden), []);
  assert.deepEqual(Array.from(model.instances[0]), [0, 0, 0, 0, 0, 1]);
  assert.deepEqual(Array.from(model.instances[1]), [1, 0, 0]);
  assert.equal(model.blockCount, 3);

  // 旧数据：无 box、9 项贴片；画作按实体位置补常显标记，普通贴片不动
  assert.equal('box' in model.entities[0], false);
  assert.equal('box' in model.entities[1], false);
  assert.equal(model.entitySprites[0].length, 9);
  assert.equal(model.entitySprites[1].length, 10);
  assert.equal(model.entitySprites[1][9], true);

  const { model: decodedModel, texture } = await adapter.decodeStructureJson(structure);
  assert.equal(decodedModel.states.length, 2);
  assert.deepEqual(Array.from(texture), Array.from(pixels));
});

test('JSONL / JSON / HTML 读取辅助：空占位行、单结构 JSON、错误提示', () => {
  const { structure: modern } = helpers.makeModernSynthetic();
  const { structure: old4 } = helpers.makeOld4Synthetic();
  const rows = [
    { name: '合成结构', Englishname: 'synthetic', registerName: 'example:synthetic', kind: 'structure', kindName: '结构', exporterVersion: '2.6.0', structure: modern },
    { name: '空占位', Englishname: 'empty', registerName: 'example:empty', kind: '', kindName: '', exporterVersion: '2.6.0', structure: {} },
    { name: '旧版结构', Englishname: 'old4', registerName: 'example:old4', kind: 'structure', kindName: '结构', exporterVersion: '2.6.0', structure: old4 }
  ];
  const text = rows.map((row) => JSON.stringify(row)).join('\n') + '\n';
  const parsed = adapter.parseStructuresJsonl(text);
  assert.equal(parsed.length, 3);
  assert.deepEqual(parsed.map(adapter.hasStructureData), [true, false, true]);
  assert.equal(adapter.structureOfRow(parsed[0]), parsed[0].structure);
  assert.equal(adapter.structureOfRow(parsed[1]).states, undefined);

  const fromText = adapter.rowsFromText(text);
  assert.equal(fromText.length, 3);
  assert.deepEqual(fromText.map(adapter.hasStructureData), [true, false, true]);

  // 单个结构 JSON（structures/<path>.json）
  const single = adapter.rowsFromText(JSON.stringify(modern, null, 2));
  assert.equal(single.length, 1);
  assert.equal(single[0].registerName, 'example:synthetic');
  assert.equal(single[0].kind, 'structure');
  assert.deepEqual(single[0].structure, modern);
  assert.equal(adapter.hasStructureData(single[0]), true);

  // 单行包装 JSON
  const singleWrapper = adapter.rowsFromText(JSON.stringify(rows[0]));
  assert.equal(singleWrapper.length, 1);
  assert.equal(singleWrapper[0].name, '合成结构');

  // 群系/维度风格：模型在 data 字段
  assert.equal(adapter.hasStructureData({ name: 'b', data: modern }), true);
  assert.equal(adapter.structureOfRow({ data: modern }), modern);

  assert.deepEqual(adapter.rowsFromText(''), []);
  assert.throws(() => adapter.parseStructuresJsonl('{"ok":1}\nnot-json'), /第 2 行/);

  // HTML #blob 提取：保留首尾空白、兼容属性顺序/单引号；旧四版 HTML 没有 #blob
  assert.equal(adapter.extractBlobFromHtml('<script type="application/octet-stream" id="blob">ABC</script>'), 'ABC');
  assert.equal(adapter.extractBlobFromHtml('<script id=\'blob\' type="x"> A \nB </script>'), ' A \nB ');
  assert.equal(adapter.extractBlobFromHtml('<html><body>old preview</body></html>'), null);
  const blob = readBlobFixture();
  const fakeHtml = '<!DOCTYPE html><script type="application/octet-stream" id="blob">' + blob + '</script>';
  assert.equal(adapter.extractBlobFromHtml(fakeHtml), blob);
});

test('非法输入：缺字段/尺寸不符/非 PNG 明确报错', async () => {
  assert.throws(() => adapter.modelFromStructure(null), /JSON 对象/);
  assert.throws(() => adapter.modelFromStructure({}), /size/);
  assert.throws(() => adapter.modelFromStructure({ size: [1, 1, 1], atlas: {}, states: [] }), /atlas/);
  assert.throws(() => adapter.modelFromStructure({ size: [1, 1, 1], atlas: { w: 16, h: 16 } }), /states/);

  const { structure } = helpers.makeModernSynthetic();
  const noAtlasImage = Object.assign({}, structure);
  delete noAtlasImage.atlasImage;
  assert.equal(adapter.modelFromStructure(noAtlasImage).states.length, 2);
  await assert.rejects(() => adapter.decodeStructureJson(noAtlasImage), /atlasImage/);

  const wrongSize = Object.assign({}, structure, { atlas: { w: 32, h: 16 }, atlasImage: helpers.pngDataUrl(new Uint8Array(16 * 16 * 4), 16, 16) });
  await assert.rejects(() => adapter.decodeStructureJson(wrongSize), /不一致/);

  await assert.rejects(
    () => adapter.decodeStructureJson(Object.assign({}, structure, { atlasImage: 'data:image/png;base64,AAAA' })),
    /PNG/
  );
  await assert.rejects(
    () => adapter.decodeStructureJson(Object.assign({}, structure, { atlasImage: 'not-a-data-url' })),
    /PNG data URL/
  );
});

test('压缩 JSONL 按需解码，兼容两种字段及普通记录', async () => {
  const blob = fs.readFileSync(path.join(__dirname, 'fixtures/the_retreat.blob.txt'), 'utf8');
  const lines = ['structure','data'].map(key => JSON.stringify({encoding:'meowarchive-v1', [key]:blob}));
  const rows = adapter.rowsFromText(lines.join('\n'));
  assert.equal(rows.length, 2);
  for (const row of rows) {
    assert.ok(adapter.hasStructureData(row));
    const value = adapter.structureOfRow(row);
    assert.equal(value, blob);
    const {model,texture} = await adapter.decodeStructureJson(value, loadCodec());
    assert.equal(model.id, 'touhou_little_maid_spell:the_retreat');
    assert.equal(texture.length, model.atlas.w * model.atlas.h * 4);
  }
  const legacy = await adapter.decodeStructureJson('blob', () => ({model:{
    entities:[{type:'minecraft:painting',pos:[1,2,3]}],entitySprites:[[1,2,3,1,1,0,0,1,1]]
  }}));
  assert.equal(legacy.model.entitySprites[0][9],true);
  assert.equal(adapter.hasStructureData({encoding:'future',data:blob}),false);
  assert.equal(adapter.structureOfRow({encoding:'meowarchive-v1',structure:' \n '}),' \n ');
});

test('树叶剔除标志经过普通 JSON 归一化，缺省状态保持无标志', () => {
  const { structure } = helpers.makeModernSynthetic();
  structure.states[0].cullBackFaces = true;
  const model = adapter.modelFromStructure(structure);
  assert.equal(model.states[0].cullBackFaces, true);
  assert.equal(model.states[1].cullBackFaces, undefined);
});

test('玻璃只移除同材质接触面，保留端面、颜色交界和剖切封顶', () => {
  const viewer = fs.readFileSync(path.join(ASSETS, 'viewer.js'), 'utf8');
  const shell = viewer.slice(viewer.indexOf('  const meshes ='), viewer.indexOf('  const cubes ='));
  function pair(id, neighbor, vertical, alpha, inset) {
    const states = [id,neighbor].map((name, index) => {
      const faces = [];
      for (const side of [0,1]) {
        for (const [a,b] of [[0,0],[1,0],[1,1],[0,1]]) {
          const z = index && inset ? b/2 : b;
          faces.push(...(vertical ? [a,side,z] : [side,a,z]),0,0);
        }
        faces.push(1,1,1);
      }
      return {id:name, q:alpha ? [] : faces, qAlpha:alpha ? faces : []};
    });
    return vm.runInNewContext(shell + `
      for (const [i,g] of glass.entries()) {
        for (const {face,dir,alpha,patch} of g.groups.values()) {
          shellFace(i,face,size[1]===2 ? [0,i,0] : [i,0,0],dir,alpha,patch);
        }
      }
      ({surface,meshes})
    `, { model:{states}, grid:[0,1], size:vertical ? [1,2,1] : [2,1,1],
         makeMesh:(faces,offsets) => ({faces,offsets}) });
  }
  const clear='Block{minecraft:glass}';
  const pane='Block{minecraft:yellow_stained_glass_pane}';
  const a=pane+'[east=true]', b=pane+'[west=true]';
  const floor=pair(clear,clear,false,false);
  assert.equal(floor.surface.length,2);
  assert.ok(floor.surface.every(m=>m.cull && !m.translucent));
  const joined=pair(a,b,true,true);
  assert.equal(joined.surface.length,2);
  assert.ok(joined.surface.every(m=>m.translucent && m.cull));
  assert.equal(joined.meshes.filter(m=>m.capLayer===1).length,1);
  assert.equal(pair(a,b.replace('yellow','blue'),false,true).surface.length,4);
  assert.equal(pair(a,b,false,true,true).surface.length,4);
});

test('光源优先采用快照等级，旧数据区分命名空间、开关状态和蜡烛数', () => {
  const viewer = fs.readFileSync(path.join(ASSETS,'viewer.js'),'utf8');
  const read = vm.runInNewContext(viewer + '\nsnapshotEmission');
  const legacy = (id, props='')=>read({id:'Block{'+id+'}['+props+']'},id);
  assert.equal(legacy('mod:lantern'),0);
  assert.equal(legacy('minecraft:lantern'),15);
  assert.equal(read({emission:0},'minecraft:lantern'),0);
  assert.equal(read({emission:12},'mod:crystal'),12);
  assert.equal(legacy('minecraft:furnace','lit=false'),0);
  assert.equal(legacy('minecraft:furnace','facing=east,lit=true'),13);
  assert.equal(legacy('minecraft:blue_candle','candles=3,lit=true'),9);
  assert.equal(legacy('minecraft:candle','candles=4,lit=false'),0);
});

test('方块光在六个方向逐格衰减，取最亮值，遵守遮光等级和遮光面', () => {
  const viewer = fs.readFileSync(path.join(ASSETS,'viewer.js'),'utf8');
  const bake = vm.runInNewContext(viewer + '\nbuildBlockLight');
  const states = [{emission:15,lightBlock:15},{lightBlock:15},{lightBlock:0},
    {emission:10},{lightBlock:3},{lightFaces:1<<4}];
  const size=[23,7,9], grid=new Int32Array(23*7*9).fill(-1);
  const pos=(x,y=3,z=4)=>(y*9+z)*23+x;
  const build=(limit=256)=>bake({size,grid,states},states.map(()=>'mod:light'),[],limit);
  const at=({levels,width,depth},x,y=3,z=4)=>levels[((y+1)*depth+z+1)*width+x+1]/17;
  grid[pos(4)] = 0;
  let f=build();
  assert.equal(at(f,4),15);
  for (const [x,y,z] of [[3,3,4],[5,3,4],[4,2,4],[4,4,4],[4,3,3],[4,3,5]])
    assert.equal(at(f,x,y,z),14);
  assert.equal(at(f,18),1);
  assert.equal(at(f,19),0);
  grid[pos(5)]=2;
  grid[pos(6)]=4;
  grid[pos(9)]=3;
  f=build();
  assert.equal(at(f,5),14);
  assert.equal(at(f,6),11);
  assert.equal(at(f,8),9);
  grid[pos(9)]=-1;
  grid[pos(5)]=5;
  assert.equal(at(build(),5),12); // 从侧边绕行
  for (let y=0;y<7;y++) for (let z=0;z<9;z++) grid[pos(5,y,z)]=1;
  f=build();
  assert.equal(at(f,5),0);
  assert.ok(at(f,6)<10); // 绕过整面墙才可到达
  assert.ok(build(12).width<=12);
  grid.fill(-1);
  assert.equal(bake({size,grid,states:[{emission:0}]},['mod:lamp'],[],256),null);
});

test('相机按连续路径检测碰撞，允许通过门、玻璃板和已切掉的楼层', () => {
  const src = fs.readFileSync(path.join(ASSETS,'viewer.js'),'utf8');
  const code = src.slice(src.indexOf('  const radius=.12'),src.indexOf('  function insideCube('));
  function move(id, collision, start, step, layer=2, pickBox=[0,0,0,1,1,1]) {
    const context={model:{states:[{collision,pickBox}]},names:[id],size:[1,2,1],
      grid:[0,-1],cutLayer:layer,start,step,cooling:null};
    vm.runInNewContext(code+'\nmoveCamera(start,step)',context);
    return start;
  }
  for(const id of ['minecraft:glass_pane','minecraft:red_stained_glass_pane','mod:steel_door',
                   'mod:iron_trapdoor','minecraft:oak_fence_gate']) {
    assert.equal(move(id,true,[-2,.5,.5],[8,0,0])[0],6);
  }
  assert.equal(move('mod:stone',true,[-2,.5,.5],[8,0,0])[0],-.12);
  assert.equal(move('mod:stone',true,[2,.5,.5],[-8,0,0])[0],1.12);
  assert.equal(move('mod:stone',true,[-2,.5,.5],[8,0,0],0)[0],6);
  assert.equal(move('mod:flower',[],[-2,.5,.5],[8,0,0])[0],6);
  assert.equal(move('minecraft:carpet',[0,0,0,1,.0625,1],[-2,.3,.5],[8,0,0])[0],6);
  assert.equal(move('minecraft:carpet',[0,0,0,1,.0625,1],[.5,3,.5],[0,-8,0])[1],.0625+.12);
  assert.equal(move('minecraft:ladder',undefined,[-2,.5,.5],[8,0,0],2,[0,0,0,1,1,.125])[0],6);
  assert.equal(move('minecraft:ladder',[0,0,0,1,1,.125],[.5,.5,2],[0,0,-5])[2],.125+.12);
  assert.equal(move('mod:stairs',[0,0,0,1,.5,1,0,.5,0,1,1,.5],[-2,.7,.8],[8,0,0])[0],6);
  assert.equal(move('mod:fence',[.4,0,.4,.6,1.5,.6],[-2,1.2,.5],[8,0,0])[0],.4-.12);
});

test('多层立方体保留覆盖层，缺底面、反面和镂空底面不遮挡', () => {
  const viewer = fs.readFileSync(path.join(ASSETS, 'viewer.js'), 'utf8');
  const code = viewer.slice(viewer.indexOf('  function cubeFaces('),viewer.indexOf('  const VS ='));
  const pixels = Uint8Array.of(255,255,255,255, 255,255,255,0);
  const cube = vm.runInNewContext(code+'\ncubeFaces', {model:{atlas:{w:2,h:1}},pixels});
  function side(dir,alpha=false) {
    const axis=dir>>1, data=[];
    for(const [a,b] of [[0,0],[1,0],[1,1],[0,1]]) {
      const pos=[0,0,0];
      pos[axis]=dir%2;
      pos[(axis+1)%3]=dir%2 ? a : b;
      pos[(axis+2)%3]=dir%2 ? b : a;
      data.push(...pos,alpha ? .75 : .25,.5);
    }
    return data.concat(1,1,1);
  }
  const dirs=[0,1,2,3,4,5];
  function inner(dir,depth=.0001) {
    const face=side(dir^1,true);
    for(let j=dir>>1;j<20;j+=5) face[j]=dir%2 ? 1-depth : depth;
    return face;
  }
  const shell=dirs.flatMap(d=>side(d,true));
  const paired=dirs.flatMap(d=>inner(d)).concat(shell);
  assert.deepEqual([...cube({qAlpha:paired},true)],dirs.concat(dirs));
  assert.deepEqual([...cube({qAlpha:shell},true)],dirs);
  assert.equal(cube({qAlpha:paired.slice(23)},true),null);
  assert.equal(cube({qAlpha:inner(1).concat(paired.slice(23))},true),null);
  assert.equal(cube({qAlpha:inner(0,.01).concat(paired.slice(23))},true),null);
  assert.equal(cube({qAlpha:shell.concat(shell)},true),null);
  assert.equal(cube({qAlpha:paired,q:side(0)},true),null);
  const base=[0,1,2,3,4,5].map(dir=>side(dir));
  const overlay=side(3,true);
  const q=base.flat().concat(overlay);
  assert.deepEqual([...cube({q})],[0,1,2,3,4,5,3]);
  assert.equal(cube({q:q.slice(23)}),null);
  assert.equal(cube({q:base.flat().concat(...[3,2,1,0].map(i=>overlay.slice(i*5,i*5+5)),[1,1,1])}),null);
  assert.equal(cube({q:base.slice(1).flat().concat(side(0,true),overlay)}),null);
});

test('小批量立方体面合并进共享缓冲：偏移展开与实例化等价，超限与超预算回退', () => {
  const viewer = fs.readFileSync(path.join(ASSETS, 'viewer.js'), 'utf8');
  // 只取合并池一段源码，注入轻量 makeMesh 捕获生成的网格数据。
  const code = viewer.slice(viewer.indexOf('  const CUBE_MERGE_LIMIT=64;'),
    viewer.indexOf('  // 同一平面两侧的明暗和 UV 可能不同'));
  const face = Float32Array.from({ length: 23 }, (_, i) => i + 1);
  const makeMesh = (q, offsets, buffers, perVertex) =>
    ({ q: Array.from(q), offsets: Array.from(offsets), perVertex, buffers });
  const r = vm.runInNewContext(code + `
    const batch = [];
    const okA = mergeCubeBatch(face, Float32Array.of(1, 2, 3, 4, 5, 6), batch);
    const okB = mergeCubeBatch(face, Float32Array.of(7, 8, 9), batch);
    const tooMany = mergeCubeBatch(face, new Float32Array(65 * 3), batch);
    for (const [b, pool] of cubePools) flushCubePool(pool, b);
    ({ okA, okB, tooMany, pooled: batch.slice() });
  `, { face, makeMesh });
  assert.equal(r.okA, true);
  assert.equal(r.okB, true);
  assert.equal(r.tooMany, false); // 实例数 65 超过 CUBE_MERGE_LIMIT，保留原实例化路径
  assert.equal(r.pooled.length, 1); // 两个小批次合成一个网格
  const m = r.pooled[0];
  assert.equal(m.q.length, 3 * 23);
  assert.equal(m.perVertex, true); // 顶点位置保持局部坐标，偏移按顶点展开
  assert.deepEqual(m.offsets, [1, 2, 3, 4, 5, 6, 7, 8, 9]);
  for (let k = 0; k < 3; k++) assert.deepEqual(m.q.slice(k * 23, (k + 1) * 23), [...face]);
  // 单独一份上下文测总预算：单批 256 面 × 64 个实例 = 16384 面，16 次正好用完 262144 面预算。
  const budget = vm.runInNewContext(code + `
    const batch = [], big = new Float32Array(256 * 23), out = new Float32Array(64 * 3);
    let merged;
    for (let i = 0; i < 17; i++) merged = mergeCubeBatch(big, out, batch);
    for (const [b, pool] of cubePools) flushCubePool(pool, b);
    ({ merged, meshes: batch.length, total: cubeMerged });
  `, { face, makeMesh });
  assert.equal(budget.merged, false); // 第 17 次超出 CUBE_MERGE_BUDGET，回退实例化
  assert.equal(budget.total, 262144);
  assert.equal(budget.meshes, 8); // 每块 32768 面，8 块共 262144 面
});

test('透视只保留异种交界，剖切只补被上层遮挡的顶面', () => {
  const viewer = fs.readFileSync(path.join(ASSETS, 'viewer.js'), 'utf8');
  const visibility = viewer.slice(viewer.indexOf('  const registryName='), viewer.indexOf('  for (let i=0; i<model.states.length;', viewer.indexOf('  function bucketFaces')));
  const caps = viewer.slice(viewer.indexOf('  const caps=new Map();'), viewer.indexOf('  // 图集',viewer.indexOf('  function updateCaps()')));
  function sample(top, xray) {
    const ctx = {
      model:{states:[{id:'Block{minecraft:stone}[a=1]'},{id:top}]},
      grid:[0,1], cubes:[true,true], size:[1,2,1], cutLayer:1, xray,
      gl:{bindBuffer(){},bufferData(){}}, origin:new Float32Array(3), recorded:new Set(),
      // 该用例只验证剖切/透视面筛选，不含合并批次定义，这里直接走实例化路径。
      mergeCubeBatch:()=>false,
      section:[],through:[],makeMesh:(_,a)=>({offsets:a.length/3})
    };
    return vm.runInNewContext(visibility+caps+`
      for (let i=0;i<2;i++) visibleFaces(i,new Float32Array(138),[0,i,0],[0,1,2,3,4,5]);
      updateCaps();
      [exterior.length, interfaces.length, section.length].join(',')
    `,ctx);
  }
  assert.equal(sample('Block{minecraft:stone}[a=2]',true),'10,0,1');
  assert.equal(sample('Block{minecraft:dirt}',true),'10,2,0');
  assert.equal(sample('Block{minecraft:dirt}',false),'10,2,1');
});

(async () => {
  let passed = 0;
  for (const { name, fn } of tests) {
    try {
      await fn();
      console.log('ok - ' + name);
      passed++;
    } catch (error) {
      console.error('FAIL - ' + name);
      console.error(error && error.stack || error);
      process.exitCode = 1;
      return;
    }
  }
  console.log(`\n全部通过：${passed}/${tests.length}`);
})().catch((error) => {
  console.error(error && error.stack || error);
  process.exitCode = 1;
});
