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
load('pairedFaces','  const meshes =');
load('transparentShell','  const cubes =');

const front = [0,1,0,0,0, 0,0,0,0,1, 1,0,1,1,1, 1,1,1,1,0, 1,1,1];
const back = [1,1,1,0,0, 1,0,1,0,1, 0,0,0,1,1, 0,1,0,1,0, 1,1,1];
assert.equal(ctx.pairedFaces(front),false);
assert.equal(ctx.pairedFaces([...front,...front]),false);
assert.equal(ctx.pairedFaces([...front,...back]),true);

// Two stacked ice blocks have ten outside faces. Only the lower cut needs an extra lid.
ctx.transparentShell(3,Array(138).fill(0),[0,0,0,0,1,0],[0,1,2,3,4,5]);
const visible = layer => ctx.meshes.reduce((n,m) =>
  n+(m.capLayer ? Number(m.capLayer===layer)*m.offsets : m.levels[layer]),0);
assert.deepEqual([0,1,2].map(visible),[0,6,10]);
assert.equal(ctx.surface.reduce((n,m)=>n+m.offsets,0),10);
assert.ok(ctx.meshes.every(m=>m.cull && m.translucent));
console.log('Paired faces and transparent shell tests passed');
