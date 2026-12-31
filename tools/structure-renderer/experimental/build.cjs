// Standalone experiment. Rebuild the page from the packed data only, never run scripts from the input.
'use strict';
const fs = require('node:fs');
const path = require('node:path');
const read = file => fs.readFileSync(path.join(__dirname,file),'utf8').replace(/\r\n/g,'\n');
const asset = name => read('../assets/'+name);
function build(source) {
  const blob=source.match(/<script[^>]*\bid=["']blob["'][^>]*>([\s\S]*?)<\/script>/i)?.[1];
  if (!blob || blob.includes('<')) throw Error('需要含有 #blob 的结构预览 HTML');
  let viewer=asset('viewer.js');
  // Keep the experiment isolated. Refuse to build if a viewer upgrade invalidates a hook.
  function hook(key,replacement) {
    if (viewer.split(key).length!==2) throw Error('需要更新光影接口 '+key);
    viewer=viewer.replace(key,()=>replacement);
  }
  require('./scene.cjs')(hook);
  hook('  function drawPass(translucent,batch,eye,insideSolid=false) {',
       '  const sceneLoc=loc;\n  function drawPass(translucent,batch,eye,insideSolid=false,loc=sceneLoc) {');
  hook('Math.sqrt(budget/(cw*ch))','Math.sqrt(Math.min(budget,packs.budget())/(cw*ch))');
  hook('    applyLighting();','    applyLighting();\n    packs.begin(w,h);');
  hook('    drawPass(false,batch,cam.eye,insideSolid);',
       '    const material=packs.terrain({view,proj,vp,cam,minutes,cutLayer,cut:cutPlane(),alpha:xray?.22:1});\n    drawPass(false,batch,cam.eye,insideSolid,material || loc);\n    packs.endTerrain();');
  hook('    drawMarks(vp);','    packs.finish();\n    drawMarks(vp);');
  hook("  window.addEventListener('resize', draw);",
       "  const packs=createPackLab({gl,VS,program,loc,draw,maxDim,size,model,cubes,atlas:model.atlas,mat4,multiply,lookAt,hasWater:!!model.motion?.fluids?.water});\n  window.addEventListener('resize', draw);");
  return asset('preview.html').replace('{{STYLE}}',()=>asset('preview.css')+'\n'+read('lab.css'))
    .replace('{{CODEC}}',()=>asset('codec.js'))
    .replace('{{VIEWER}}',()=>[asset('motion.js').replace('simulation=createFluidSimulation','simulation=model.packFluids=createFluidSimulation').replace("button.textContent = running", "button.dataset.paused=String(!running);button.textContent = running"),read('world.js'),read('uniforms.js'),read('pack.js'),read('options.js'),read('lab.js'),asset('terrain.js'),viewer].join('\n'))
    .replace('{{DATA}}',()=>blob);
}
module.exports={build};
if (require.main===module) {
  const [src,dst]=process.argv.slice(2);
  if (!src || !dst || path.resolve(src)===path.resolve(dst)) throw Error('node build.cjs input.html new-preview.html');
  fs.writeFileSync(dst,build(fs.readFileSync(src,'utf8')));
}
