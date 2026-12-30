'use strict';
const assert=require('node:assert/strict');
const path=require('node:path');
const fs=require('node:fs');
const vm=require('node:vm');
const {build}=require('./build.cjs');
const {deflateRawSync}=require('node:zlib');
const ctx=vm.createContext({TextDecoder,Blob,DecompressionStream});
for (const file of ['world.js','options.js','uniforms.js','pack.js']) vm.runInContext(fs.readFileSync(path.join(__dirname,file),'utf8'),ctx);

// Minimal in-memory ZIP fixture. No third-party shaders or textures.
function zip(files) {
  const local=[],dir=[];
  let size=0;
  for (const [path,text] of Object.entries(files)) {
    const name=Buffer.from(path), raw=Buffer.from(text), data=deflateRawSync(raw);
    const h=Buffer.alloc(30), d=Buffer.alloc(46);
    h.writeUInt32LE(0x04034b50);
    h.writeUInt16LE(8,8);
    h.writeUInt32LE(data.length,18);
    h.writeUInt32LE(raw.length,22);
    h.writeUInt16LE(name.length,26);
    d.writeUInt32LE(0x02014b50);
    h.copy(d,6,4,30);
    d.writeUInt32LE(size,42);
    local.push(h,name,data);
    dir.push(d,name);
    size+=30+name.length+data.length;
  }
  const e=Buffer.alloc(22);
  e.writeUInt32LE(0x06054b50);
  e.writeUInt16LE(dir.length/2,8);
  e.writeUInt16LE(dir.length/2,10);
  e.writeUInt32LE(Buffer.concat(dir).length,12);
  e.writeUInt32LE(size,16);
  return new Blob([...local,...dir,e]);
}

(async()=>{
  const lightView=[0,0,1,0,0,1,0,0,-1,0,0,0,3,4,5,1];
  const relative=ctx.cameraRelativeView(lightView,[8,20,40]);
  assert.deepEqual(relative.slice(0,12),lightView.slice(0,12));
  assert.deepEqual(relative.slice(12),[-37,24,13,1]);
  const projection=[.25,0,0,0,0,.25,0,0,0,0,-.125,0,0,0,-1,1];
  for (const [m,inverse] of [[relative,ctx.inverseLightView(relative)],[projection,ctx.inverseLightProjection(projection)]]) {
    for(let row=0;row<4;row++) for(let col=0;col<4;col++) {
      let product=0;
      for(let k=0;k<4;k++) product+=m[4*k+row]*inverse[4*col+k];
      assert.ok(Math.abs(product-Number(row===col))<1e-6);
    }
  }
  const evaluate=ctx.packUniforms([
    'variable.float.hour=worldTime * 0.001',
    'uniform.float.day=clamp((hour-2)*.25,0,1)',
    'uniform.int.cycle=fmod(frameCounter,16)',
    'uniform.float.jitter=random()',
    'uniform.float.dusk=if(hour >= 16 && hour < 19, day * 0.7,0.0)',
    'uniform.float.invalid=globalThis.alert()'
  ].join('\n'));
  const get=evaluate.frame({worldTime:17000,frameCounter:34});
  assert.equal(get('dusk'),.7);
  assert.equal(get('cycle'),2);
  assert.ok(get('jitter')>=0 && get('jitter')<1);
  assert.equal(evaluate.frame({frameCounter:34})('jitter'),get('jitter'));
  assert.equal(evaluate.has('invalid'),false);
  const biome=ctx.packUniforms('uniform.float.visited=if(in(biome, BIOME_NETHER_WASTES, BIOME_THE_END),1,0)');
  assert.equal(biome.frame({biome:1})('visited'),0);
  assert.equal(biome.frame({biome:8})('visited'),1);
  const bright=ctx.packUniforms('uniform.float.light=smooth(1,if(eyeBrightness.y>239,1,0),2,2)');
  assert.equal(bright.frame({'eyeBrightness.y':240,frameTimeCounter:0})('light'),1);
  assert.equal(bright.frame({'eyeBrightness.y':0,frameTimeCounter:2})('light'),Math.exp(-1));
  const materials=ctx.packMaterials([
    '#if MC_VERSION >= 11300','block.7=minecraft:water flowing_water','block.24=oak_log',
    'block.25=oak_log:axis=x,z example:thing:lit=true','#else','block.9=water','#endif'
  ].join('\n'),['minecraft:oak_log[axis=y]','Block{minecraft:oak_log}[axis=z]','example:thing[lit=true]','example:water'].map(id=>({id})));
  assert.deepEqual(Array.from(materials.ids),[24,25,25,0]);
  assert.equal(materials.water,7);
  const compat=ctx.packPair([
    '#define PORTAL 10091.0','attribute int blockEntityId;',
    'uniform float far;','#define RANGE min(far / 2, 96)',
    'uniform int worldTime;','float hour = worldTime;',
    'void main(){if(blockEntityId == PORTAL) gl_Position=ftransform();}'
  ].join('\n'),'uniform int isEyeInWater;\nvoid main(){gl_FragColor=vec4(isEyeInWater==0.9);}','void main(){}');
  assert.match(compat.vs,/uniform int blockEntityId;/);
  assert.match(compat.vs,/float\(blockEntityId\) == PORTAL/);
  assert.match(compat.vs,/min\(far \/ 2\.0, 96\.0\)/);
  assert.match(compat.vs,/float\(worldTime\)/);
  assert.match(compat.fs,/float\(isEyeInWater\)==0\.9/);
  const tinted=ctx.packWaterTint({motion:{fluids:{water:{still:[0,0,2,1]}}},atlas:{w:2,h:1}},[25,50,100,120,255,0,0,0]);
  assert.deepEqual(Array.from(tinted),[.25,.5,1]);
  const sun=ctx.packSource('#define ANGLE vec2(1.,0.)\nvoid main(){vec3 a=vec3(0.,ANGLE * 2.0);}',true);
  assert.doesNotMatch(sun,/float\(ANGLE\)/);
  const rgb=ctx.packSource([
    '#define GAIN 2',
    '#define TINT (vec3(.7,.2,.1))',
    'vec3 tone(vec3 X){vec3 A, B; A=X + 0.4; B=2.5 * X - 0.3; return B.r * A + TINT * 1.2 + GAIN * 1.0;}'
  ].join('\n'),false);
  assert.doesNotMatch(rgb,/float\((X|A|B|TINT)\)/);
  assert.match(rgb,/float\(GAIN\)/);
  const fog=ctx.orbitAtmosphere('void ApplyAtmosphericFog(inout vec4 c, float viewDistance){} void NormalFog(vec3 v){float len=length(v);} void DoWaterFog(float dist){}');
  assert.match(fog,/viewDistance \*= maAirScale/);
  assert.match(fog,/length\(v\) \* maAirScale/);
  assert.match(fog,/DoWaterFog\(float dist\)\{\}/);
  const promoted=ctx.promoteFloatProducts([
    '#define SCALE 1.25','#define DEPTH 25','#define LIMIT (40 * SCALE)',
    'float phase; vec2 edge; vec4 data; int tile;',
    'float position(float x, float y){return x+y;}',
    'phase * 4; data.x / 8; abs(edge) * 3; tile / 8; phase * 2.5;',
    'position(DEPTH, DEPTH); floor(edge * DEPTH + .5) / DEPTH;'
  ].join('\n'));
  assert.ok(promoted.includes('40.0 * SCALE'));
  assert.ok(promoted.includes('phase * 4.0; data.x / 8.0; abs(edge) * 3.0; tile / 8; phase * 2.5;'));
  assert.ok(promoted.includes('position(float(DEPTH), float(DEPTH))'));
  assert.ok(promoted.includes('floor(edge * float(DEPTH) + .5) / float(DEPTH)'));
  const mask=ctx.packSource('int id=4;\nfloat f(){return abs(id - 2.5);}',false);
  assert.ok(mask.includes('abs(float(id) - 2.5)'));
  const uniforms=['gbufferPreviousProjection','gbufferPreviousModelView','colortex5'].map(name=>({name}));
  const stages=[{name:'composite4',temporal:true,dest:[0,5],uniforms}];
  const resolve=()=>ctx.temporalResolve(stages,new Set([5]),key=>key==='colortex5'?5:NaN);
  assert.equal(resolve().slot,5);
  uniforms[2].image='cloud.png';
  assert.equal(resolve(),null);
  delete uniforms[2].image;
  stages[0].dest=[0];
  assert.equal(resolve(),null);
  const view=[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1];
  const last={mode:'orbit',cutLayer:11,view,eye:[0,0,20],minutes:1439,enabled:true,xray:false};
  const info={...last,cam:{eye:[.1,0,20],at:[0,0,0]},minutes:1};
  assert.ok(ctx.packHistoryValid(last,info));
  for (const change of [{xray:true},{cutLayer:10},{medium:1},{mode:'free'},{minutes:20},
    {cam:{eye:[0,0,60],at:[0,0,0]}},{view:view.map((n,i)=>i===10?-1:n)}])
    assert.equal(ctx.packHistoryValid(last,{...info,...change}),false);
  const strength=ctx.packSource('void main(){float a = v - OSIEBCA * reduceAmount;float b = v + OSIEBCA*2;}',false);
  assert.match(strength,/float\(OSIEBCA\)\s*\*\s*float\(reduceAmount\)/);
  assert.match(strength,/float\(OSIEBCA\)\*2\.0/);
  const layout=ctx.fragmentLayout('#if A\n/* DRAWBUFFERS:064 */\n#else\n/* RENDERTARGETS: 0,10 */\n#endif\nvoid main(){gl_FragData[0]=vec4(1.);}',4);
  assert.deepEqual(Array.from(layout.layouts[2]),[0,10]);
  const explicit=ctx.fragmentLayout('/* RENDERTARGETS: 0,6 */\nlayout(location=0) out vec4 color;\nlayout(location = 1) out vec4 aux;\nvoid main(){color=vec4(1.);aux=color;}',4);
  assert.deepEqual(Array.from(explicit.layouts[1]),[0,6]);
  assert.match(explicit.frag,/maOut1=MA_RESULT_1/);
  const pair=ctx.packPair('attribute vec4 at_midBlock;\nvoid main(){gl_Position=ftransform();}',
    'void main(){gl_FragColor=vec4(1.);}','void main(){}');
  assert.match(pair.vs,/#define IRIS_FEATURE_BLOCK_EMISSION_ATTRIBUTE 1/);
  assert.match(pair.fs,/#define IRIS_FEATURE_BLOCK_EMISSION_ATTRIBUTE 1/);
  assert.match(pair.vs,/max\(block,maEmission\/15\.\)/);
  const metadata=ctx.packBuffers([
    '/* const int colortex0Format = R11F_G11F_B10F;',
    'const int gaux1Format = RGBA8_SNORM; */',
    'const bool colortex4Clear = false;',
    'const bool colortex0MipmapEnabled = true;',
    '// const int colortex1Format = RGBA32F;',
    'const int colortex2Format = RGBA16F;'
  ].join('\n'),name=>name==='gaux1'?4:Number(name.slice(8)));
  const pipeline=[{dest:[0,1],buffers:metadata},{dest:[4,0],buffers:metadata}];
  const hdr=ctx.bufferPlan(pipeline,pipeline,0,true);
  assert.deepEqual([...hdr.wide],[0,4]);
  assert.deepEqual([...hdr.history],[4]);
  assert.deepEqual([...hdr.mipped],[0]);
  assert.deepEqual([...hdr.scratch],[1,2]);
  const ldr=ctx.bufferPlan(pipeline,pipeline,0,false);
  assert.deepEqual([...ldr.scratch],[2,0]);
  assert.ok(hdr.cost>ldr.cost);
  assert.match(layout.footer,/#if defined\(MA_LAYOUT_1\)/);
  const grid=new Int32Array(27).fill(-1);
  grid[22]=0;
  const sky=ctx.packSkyLight({size:[3,3,3],states:[{}],grid},[true],256);
  assert.equal(sky.levels[3*25+12],0);
  assert.equal(sky.levels[2*25+12],14*17);
  assert.equal(sky.levels[2*25+11],255);
  // An enclosed shaft separates vertical attenuation from light entering via the sides.
  function shaft(top) {
    const cells=new Int32Array(36).fill(0);
    cells[31]=1;
    cells[22]=cells[13]=-1;
    const field=ctx.packSkyLight({size:[3,4,3],states:[{lightBlock:15},top],grid:cells},[true,false],256);
    return [4,3,2].map(y=>field.levels[25*y+12]/17);
  }
  assert.deepEqual(shaft({lightBlock:0}),[15,15,15]);
  assert.deepEqual(shaft({id:'minecraft:water'}),[14,13,12]);
  assert.deepEqual(shaft({id:'minecraft:water',lightBlock:0}),[15,15,15]);
  assert.deepEqual(shaft({lightBlock:5}),[10,9,8]);
  assert.deepEqual(shaft({lightBlock:0,lightFaces:1}),[15,0,0]);
  assert.deepEqual(shaft({lightBlock:0,lightFaces:2}),[0,0,0]);
  const noon=ctx.packLightmap('overworld',720),night=ctx.packLightmap('overworld',0);
  assert.equal(noon.length,1024);
  assert.equal(noon[0],night[0]);
  assert.ok(noon[15*64]>night[15*64]);
  assert.ok(night[32]>night[34] && night[34]>night[0]);
  assert.deepEqual(ctx.packLightmap('the_nether',720),ctx.packLightmap('the_nether',0));
  const basis=ctx.packVertexBasis([0,0,0,0,0, 1,0,0,1,0, 1,1,0,1,1, 0,1,0,0,1, 1,1,1]);
  assert.deepEqual(Array.from(basis.slice(0,8)),[0,0,127,0,127,0,0,127]);
  const pack=await ctx.readShaderPack(zip({
    'example/shaders/final.fsh':'invalid',
    'example/shaders/world0/final.fsh':'#include "/lib/settings.glsl"\n#ifdef FOG\nfloat x=GAIN;\n#endif',
    'example/shaders/lib/settings.glsl':'//#define FOG\n#define GAIN 1.0 // [0.5 1.0 2.0]',
    'example/shaders/lib/bad.glsl':'#include "bad.glsl"',
    'example/shaders/lib/extra.options':'#include "more.inc"',
    'example/shaders/lib/more.inc':'#define EXTRA 1',
    'example/shaders/img/test.png':Buffer.from([0,128,255,13,10]),
    'example/shaders/lang/en_us.lang':'option.GAIN=Gain\noption.FOG=Fog',
    'example/shaders/lang/zh_CN.lang':'option.GAIN=§e强度',
    'example/shaders/shaders.properties':'screen=FOG GAIN\nsliders=GAIN\nprofile.base=FOG\nprofile.high=profile.base GAIN:2.0'
  }));
  assert.equal(pack.programs.get('final'),'world0/final');
  assert.match(await pack.expand('lib/extra.options'),/#define EXTRA 1/);
  assert.deepEqual([...await pack.read('img/test.png')],[0,128,255,13,10]);
  await assert.rejects(pack.expand('img/test.png'),/include/);
  for (const mode of ['0','1','2']) {
    const paths=new Map();
    ctx.disabledPackPrograms([
      'texture.noise=/img/test.png','#if MODE == 0','texture.deferred.colortex3=first.png',
      '#elif MODE == 1','texture.deferred.colortex3=second.png','#else',
      'texture.deferred.colortex3=third.png','#endif','customTexture.invalid=../invalid.png'
    ].join('\n'),new Map([['MODE',{value:'0'}]]),new Map([['MODE',mode]]),'world0',paths);
    assert.equal(paths.size,2);
    assert.equal(paths.get('texture.noise'),'img/test.png');
    assert.equal(paths.get('texture.deferred.colortex3'),['first.png','second.png','third.png'][mode]);
  }
  const worlds=zip({'shaders/final.fsh':'','shaders/world0/final.fsh':'',
    'shaders/world-1/final.fsh':'','shaders/world1/gbuffers_water.fsh':''});
  const nether=await ctx.readShaderPack(worlds,'the_nether'),end=await ctx.readShaderPack(worlds,'the_end');
  assert.equal(nether.programs.get('final'),'world-1/final');
  assert.equal(nether.programs.has('gbuffers_water'),false);
  assert.equal(end.programs.get('final'),'final');
  assert.equal(end.programs.get('gbuffers_water'),'world1/gbuffers_water');
  assert.deepEqual([...ctx.disabledPackPrograms('program.world-1/prepare.enabled=false\nprogram.world1/final.enabled=false',new Map(),new Map(),'world-1')],['prepare']);
  assert.equal(pack.labels.get('option.GAIN'),'强度');
  assert.equal(pack.labels.get('option.FOG'),'Fog');
  const s=await pack.expand(pack.programs.get('final')+'.fsh');
  const {options,profiles}=ctx.findPackOptions(pack,new Map([['final',s]]));
  assert.equal(options.get('GAIN').slider,true);
  const settings=new Map();
  ctx.profileOptions(profiles,'high',options,settings);
  assert.match(ctx.applyPackOptions(s,settings,options),/^#define FOG\n#define GAIN 2\.0/m);
  settings.set('GAIN','unknown');
  assert.match(ctx.applyPackOptions(s,settings,options),/#define GAIN 1\.0/);
  const sources=new Map([['final',s+'\n#define PRIVATE\n#define INTERNAL\n']]);
  const tree=ctx.findPackOptions({props:'screen=<profile2> [air] <empty>\\\r\n FOG\nscreen.air=GAIN [air]\nscreen.hidden=PRIVATE\nprofile2.strong=GAIN=2.0'},sources);
  assert.deepEqual([...tree.ids],['GAIN','FOG']);
  assert.ok(!tree.screens.has('screen.hidden'));
  assert.ok(!tree.options.has('INTERNAL'));
  const custom=new Map();
  ctx.profileOptions(tree.profile2,'strong',tree.options,custom);
  assert.equal(custom.get('GAIN'),'2.0');
  const wildcard=ctx.findPackOptions({props:'screen=FOG [other]\nscreen.other=*'},sources);
  assert.deepEqual([...wildcard.screens.get('screen.other')],['GAIN']);
  const limits=ctx.findPackOptions({props:'screen=RESOLUTION'},new Map([['menu','#define RESOLUTION 0 // [128 256]']]));
  assert.deepEqual([...limits.options.get('RESOLUTION').values],['0','128','256']);
  const stored=new Map([['COLORED_LIGHTING','128'],['TAA','true'],['GAIN','2.0']]);
  const effective=ctx.renderSettings(stored);
  assert.equal(effective.get('TAA'),'true');
  assert.equal(effective.get('COLORED_LIGHTING'),'0');
  assert.equal(effective.get('GAIN'),'2.0');
  assert.equal(stored.get('COLORED_LIGHTING'),'128');
  const folder=await ctx.readShaderPack({files:[
    {webkitRelativePath:'pack/shaders/final.fsh',size:1,text:async()=>''},
    {webkitRelativePath:'pack/shaders/lang/zh_TW.lang',size:20,text:async()=>'option.GAIN=增益'}
  ]});
  assert.equal(folder.labels.get('option.GAIN'),'增益');
  const rules='#if GAIN >= 2.0\nprogram.world0/composite.enabled=FOG\n#endif\n#if UNAVAILABLE\nprogram.final.enabled=false\n#endif';
  assert.deepEqual([...ctx.disabledPackPrograms(rules,tree.options,custom)],['composite']);
  custom.set('FOG','true');
  assert.equal(ctx.disabledPackPrograms(rules,tree.options,custom).size,0);
  await assert.rejects(pack.expand('lib/bad.glsl'),/include/);
  await assert.rejects(ctx.readShaderPack(new Blob(['broken'])),/ZIP/);
  await assert.rejects(ctx.readShaderPack(zip({'unrelated.txt':'nothing'})),/shaders/);
  const page=build('<script id="blob">fixture</script><script>untrusted()</script>');
  assert.ok(!page.includes('untrusted()'));
  assert.ok(page.includes('createPackLab('));
  assert.throws(()=>build('invalid'),/blob/);
  console.log('ok - ZIP、嵌套目录、三维度选择、方块材质、水色、亮度、语言、宏、预设、HDR、TAA 历史帧与异常回退');
})().catch(err=>{console.error(err);process.exitCode=1;});
