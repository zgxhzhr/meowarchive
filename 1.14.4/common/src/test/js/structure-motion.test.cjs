// node common/src/test/js/structure-motion.test.cjs
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const vm = require('node:vm');
const context = {};
vm.runInNewContext(readFileSync(join(__dirname, '../../main/resources/meowarchive/structure/motion.js'), 'utf8'), context);
const width = 19, layer = width*width, center = layer+9*width+9;
function scene(entries, kind='water', holes=[]) {
  const grid = new Int32Array(layer*5).fill(-1);
  grid.fill(0,0,layer);
  for (const i of holes) grid[i] = -1;
  for (const [i,state] of entries) grid[i] = state;
  const model = {grid, size:[width,5,width],
    states:[{id:'Block{minecraft:stone}'},{id:'Block{minecraft:water}[level=0]'},
            {id:'Block{minecraft:water}[level=1]'},{id:'Block{minecraft:water}[level=8]'},
            {id:'Block{minecraft:bubble_column}[drag=false]'}],
    motion:{shapes:[8191,0,0,0,0]}};
  const spec = {levels:{1:0,2:1,3:8,4:0}, still:[0,0,16,16], flow:[16,0,32,32]};
  return context.createFluidField(model,kind,spec,new Set());
}
const pool = scene([[center,1]]);
for (let i=0; i<10; i++) pool.step();
assert.equal(pool.cells.size,113);
assert.equal(pool.cells.get(center+7),7);
assert.equal(pool.cells.has(center+8),false);
assert.equal(pool.step(),false);
const fall = scene([[center+layer,1]]);
fall.step();
assert.equal(fall.cells.get(center),8);
assert.equal(fall.cells.has(center+layer+1),false);
fall.step();
assert.equal(fall.cells.get(center+1),1);
// 结构下方整列缺失地形时，悬空的水源不应继续向下漏到世界底部。
const floating = scene([[center+layer,1],[center+layer+1,0],[center+layer-1,0],[center+layer+width,0],[center+layer-width,0]],'water',[center-layer]);
floating.step();
assert.equal(floating.cells.has(center),false);
const ledge = scene([[center,1]],'water',[center-layer+2]);
ledge.step();
assert.equal(ledge.cells.get(center+1),1);
assert.equal(ledge.cells.has(center-1),false);
const stream = scene([[center-width,3],[center,2]],'water',[center-layer,center+1-layer]);
stream.step();
assert.equal(stream.cells.has(center-width+1),false);
assert.equal(stream.cells.get(center),1);
// 气泡柱是固定水体，不应像普通水源那样向旁边空气或下方扩散。
const bubble = scene([[center+layer,4]],'water',[center-layer]);
bubble.step();
assert.equal(bubble.cells.size,1);
assert.equal(bubble.cells.has(center),false);
// 有承托的平台边缘不应向整列悬空的空气漏出新的流体瀑布。
const cliff = scene([[center,1]],'water',[center-1-layer]);
cliff.step();
assert.equal(cliff.cells.has(center-1),false);
// 被同层实心方块围住、上方仍在滴落的流体，应按下方有缺失平台方块停在原地。
const capped = scene([[center+layer,3],[center+2*layer,1],
  [center+layer+1,0],[center+layer-1,0],[center+layer+width,0],[center+layer-width,0]],'water');
capped.step();
assert.equal(capped.cells.has(center),false);
// 村庄农田式水沟：水源四周是实心方块且有实心地基，不应被平台孔洞保护误停或误判。
const farm = scene([[center,1],[center+1,1],[center+2,1],
  [center-width,0],[center+1-width,0],[center+2-width,0],
  [center+width,0],[center+1+width,0],[center+2+width,0],
  [center-1,0],[center+3,0]],'water');
for (let i=0; i<5; i++) farm.step();
assert.equal(farm.cells.size,3);
assert.equal(farm.cells.get(center),0);
const spring = scene([[center-1,1],[center+1,1]]);
spring.step();
assert.equal(spring.cells.get(center),0);
const orphan = scene([[center,2]]);
orphan.step();
assert.equal(orphan.cells.size,0);
const lava = scene([[center,1]],'lava');
lava.step();
assert.equal(lava.cells.get(center+1),2);
assert.equal(lava.delay,30);
assert.equal(pool.delay,5);
const bank = scene([[center,1],[center+1,0]]);
bank.step();
assert.equal(bank.cells.has(center+1),false);
const edge = scene([[layer,1]]);
edge.step();
assert.equal(edge.cells.has(layer+width-1),false);
const faces = context.fluidGeometry(pool,{w:48,h:32});
assert(faces.length>0 && faces.length%23===0);
assert(faces.every(Number.isFinite));
const spin = {speed:1000, delay:1};
context.advanceSpawner(spin);
assert.equal(spin.delay, 0);
assert.equal(spin.base, 0);
assert(Math.abs(spin.delta - 50*Math.PI/180) < 1e-12);
context.advanceSpawner(spin);
assert.equal(spin.base, spin.delta);
const slow = {speed:1000, delay:201};
context.advanceSpawner(slow);
assert.equal(slow.delta*2, spin.delta);
console.log('Flow and spawner tests passed');
