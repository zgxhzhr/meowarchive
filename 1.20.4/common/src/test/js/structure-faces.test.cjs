// node common/src/test/js/structure-faces.test.cjs
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const vm = require('node:vm');
const viewer = readFileSync(join(__dirname, '../../main/resources/meowarchive/structure/viewer.js'), 'utf8');
const ctx = {
  size: [1,2,1], grid: [3,3], meshes: [], surface: [],
  makeMesh: (q,a) => ({offsets:a.length/3})
};
function load(name, end) {
  const start = viewer.indexOf('  function '+name+'(');
  assert.ok(start >= 0);
  vm.runInNewContext(viewer.slice(start, viewer.indexOf(end,start)), ctx);
}
load('faceGroups','  const meshes =');
load('transparentShell','  const cubes =');

const front = [0,1,0,0,0, 0,0,0,0,1, 1,0,1,1,1, 1,1,1,1,0, 1,1,1];
const back = [1,1,1,0,0, 1,0,1,0,1, 0,0,0,1,1, 0,1,0,1,0, 1,1,1];
const lone = [0,1,0,0,0, 0,0,0,0,1, 1,0,0,1,1, 1,1,0,1,0, 1,1,1];
const groups = (q) => Array.from(ctx.faceGroups(q), ([faces, cull]) => [Array.from(faces), cull]);

// 单面几何保持原样，不启用背面剔除；过短的输入也只返回一组。
assert.deepEqual(groups(front), [[front, false]]);
assert.deepEqual(groups(front.slice(0, 22)), [[front.slice(0, 22), false]]);
// 两份同向面没有反向配对，仍保留全部面且不剔除。
assert.deepEqual(groups([...front, ...front]), [[[...front, ...front], false]]);
// 正反成对的面合并为一组开启背面剔除，顶点顺序保持原样。
assert.deepEqual(groups([...front, ...back]), [[[...front, ...back], true]]);
// 混合模型拆成成对组与单面组，避免整株植物背面消失。
assert.deepEqual(groups([...front, ...back, ...lone]), [
  [[...front, ...back], true],
  [[...lone], false]
]);
// 三份同向面仍是单面组。
assert.deepEqual(groups([...front, ...front, ...front]), [[[...front, ...front, ...front], false]]);

// Two stacked ice blocks have ten outside faces. Only the lower cut needs an extra lid.
ctx.transparentShell(3,Array(138).fill(0),[0,0,0,0,1,0],[0,1,2,3,4,5]);
const visible = layer => ctx.meshes.reduce((n,m) =>
  n+(m.capLayer ? Number(m.capLayer===layer)*m.offsets : m.levels[layer]),0);
assert.deepEqual([0,1,2].map(visible),[0,6,10]);
assert.equal(ctx.surface.reduce((n,m)=>n+m.offsets,0),10);
assert.ok(ctx.meshes.every(m=>m.cull && m.translucent));
// Exercise the actual state table construction. A nonzero state index must not
// be passed to cubeFaces as its optional transparency flag.
const cube = new Float32Array([0,2,6,4, 1,3,7,5, 0,1,5,4, 2,3,7,6, 0,1,3,2, 4,5,7,6]
  .flatMap((v,i) => [v&1, (v>>1)&1, (v>>2)&1, 0, 0, ...(i%4===3 ? [1,1,1] : [])]));
const side=16, volume=side**3;
const solid = {
  model:{atlas:{w:1,h:1},states:[{qAlpha:cube,translucent:true},{q:cube},{q:cube},{qAlpha:cube,translucent:true}]},
  pixels:[255,255,255,255], size:[side,side,side], surface:[],
  grid:new Int32Array(volume).fill(1), makeMesh:ctx.makeMesh
};
const coords = new Float32Array(volume*3);
for (let i=0;i<volume;i++) coords.set([i%side,Math.floor(i/(side*side)),Math.floor(i/side)%side],3*i);
solid.coords=coords;
vm.runInNewContext(viewer.slice(viewer.indexOf('  function cubeFaces('),viewer.indexOf('  const VS =')),solid);
vm.runInNewContext(viewer.slice(viewer.indexOf('  const cubes ='),viewer.indexOf('  for (let i=0; i<model.states.length; i++)')),solid);
assert.equal(vm.runInNewContext('cubes.map(Boolean).join()',solid),'false,true,true,false');
vm.runInNewContext('visibleFaces(model.states[1].q,coords,cubes[1])',solid);
assert.equal(solid.surface.reduce((n,m)=>n+m.offsets,0),6*side*side);
console.log('Face groups, transparent shells and opaque surface tests passed');
