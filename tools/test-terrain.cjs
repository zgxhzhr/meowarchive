'use strict';
// node 1.21.11/tools/test-terrain.cjs
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const assets = path.join(__dirname, '../common/src/main/resources/meowarchive/structure');
for (const name of ['motion', 'terrain']) {
  vm.runInThisContext(fs.readFileSync(path.join(assets, name+'.js'), 'utf8'), {filename:name+'.js'});
}

function field(name, states, grid) {
  const spec = {levels:{0:0}, still:[0,0,16,16], flow:[0,0,16,16]};
  return {size:[16,8,16], grid, terrainCounts:[1], states, motion:{shapes:[0,8191], fluids:{[name]:spec}}};
}

// 截图中的岩浆源被五面封住，西侧有一个出口。比较稀疏与大地貌两个实现。
for (const [dimension,delay,drop] of [['overworld',30,2],['the_nether',10,1]]) {
  const i=4*256+8*16+8;
  const grid=new Int16Array(2048).fill(1);
  grid[i]=0;
  grid.fill(-1,i-6,i);
  const m=field('lava',[{id:'Block{minecraft:lava}[level=0]'},{id:'minecraft:stone'}],grid);
  const dense=createFluidSimulation(m,dimension);
  const sparse=createFluidSimulation({...m,terrainCounts:null},dimension);
  for(let tick=1;tick<=delay*4;tick++) {
    dense.tick();
    sparse.tick();
    for(let j=i-6;j<=i;j++) assert.equal(dense.lava.cells.get(j),sparse.lava.cells.get(j));
    if(tick<delay) assert(!dense.lava.cells.has(i-1));
    if(tick===delay) assert.equal(dense.lava.cells.get(i-1),drop);
  }
  assert.equal(grid[i-1],-1);
}

const m=field('water',[{id:'minecraft:water'}],new Int16Array(2048).fill(-1));
m.grid[0]=m.grid[4]=0;
m.motion.fluids.water.biomeColors=[0,0x112233,1,0xabcdef];
const f=createFluidSimulation(m).water;
assert.equal(f.colorAt(0,0,0),0x112233);
assert.equal(f.colorAt(4,0,0),0xabcdef);
assert.deepEqual(fluidGeometry(f,{w:16,h:16},[4]).slice(20,23),[171/255,205/255,239/255]);

// 128² 跨越四块渲染分区，外露面应等于长方体表面积，切层只能增加一个封顶面。
const terrain={size:[128,4,128],grid:new Int16Array(128*128*4),states:[{q:new Float32Array(6*23)}]};
let created=0,freed=0;
const visible=terrainRenderer(terrain,[[0,1,2,3,4,5]],()=>null,new Set(),['stone'],
  (q,a)=>{created++;return {offsets:a.length/3,vao:1}},
  {deleteVertexArray(){freed++},deleteBuffer(){}},()=>false);
for(const cut of [4,3,2,1,4,0]) {
  const batch=visible(cut,false,false);
  const count=batch.reduce((n,item)=>n+(item.levels?item.levels[cut]:item.offsets),0);
  assert.equal(count,cut?2*128*128+4*128*cut:0);
  const before=created;
  visible(cut,false,false);
  assert.equal(created,before);
}
assert.equal(created,freed);

// 让高层的大空洞与低层特色地物竞争，镜头应落在能看见地物的位置。
const cave={
  size:[64,32,64],grid:new Int16Array(64*64*32).fill(-1),
  states:[{id:'minecraft:stone'},{id:'Block{sample:glow_crust}'}],
  meta:{terrainSource:{view:'cave',focusY:20},definition:{features:[['sample:glow_crust_patch_large']]}}
};
cave.grid.fill(0,0,4*4096);
cave.grid.fill(0,14*4096,16*4096);
for(let z=16;z<48;z++) for(let x=16;x<48;x++) cave.grid[3*4096+z*64+x]=1;
const camera=terrainView(cave);
assert(camera.target[1]<14 && camera.pitch>0);
cave.meta.terrainSource.view='surface';
assert.equal(terrainView(cave),null);
console.log('Terrain tests passed');
