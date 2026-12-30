// Read local sources and PNG data. No filesystem extraction, network, HTML injection or JS from ZIP.
async function readShaderPack(file,dimension='overworld') {
  const pathPattern=/^(.*?)(?:^|\/)shaders\/(.+\.(?:glsl|fsh|vsh|gsh|csh|options|inc|properties|lang|png(?:\.mcmeta)?))$/i;
  if (file.files) {
    const entries=new Map();
    let root='',total=0;
    for (const item of file.files) {
      const path=item.webkitRelativePath;
      const match=path.match(pathPattern);
      if (!match) continue;
      if (root && root!==match[1]) throw Error('请只选择一个光影包目录');
      root=match[1];
      if (/\.png$/i.test(match[2])) {
        if (item.size>4194304) continue;
      } else total+=item.size;
      if (item.size>4194304 || total>25165824 || entries.size>=12000) throw Error('目录中的着色器文件过大');
      entries.set(match[2],item);
    }
    if (!entries.size) throw Error('请选含 shaders 的光影包目录');
    const cache=new Map();
    return openShaderSources(entries,async key=>{
      if (!entries.has(key)) return '';
      if (!cache.has(key)) cache.set(key,/\.png$/i.test(key)?entries.get(key).arrayBuffer().then(b=>new Uint8Array(b)):entries.get(key).text().then(s=>s.replace(/\r/g,'')));
      return cache.get(key);
    },dimension);
  }
  const MB=1024*1024, utf8=new TextDecoder();
  if (file.size>96*MB) throw Error('光影包超过 96 MiB');
  const bytes=new Uint8Array(await file.arrayBuffer()), data=new DataView(bytes.buffer);
  const u16=i=>data.getUint16(i,true), u32=i=>data.getUint32(i,true);
  let end=bytes.length-22;
  while (end>=Math.max(0,bytes.length-65557) && (u32(end)!==0x06054b50 || end+22+u16(end+20)!==bytes.length)) end--;
  if (end<Math.max(0,bytes.length-65557)) throw Error('无法读取 ZIP 目录');
  const entries=new Map();
  let p=u32(end+16),total=0,root=null;
  if (u16(end+10)>12000) throw Error('ZIP 条目过多');
  for (let i=0;i<u16(end+10);i++) {
    if (p+46>end || u32(p)!==0x02014b50) throw Error('ZIP 目录损坏');
    const n=u16(p+28), path=utf8.decode(bytes.subarray(p+46,p+46+n)).replaceAll('\\','/');
    const match=path.match(pathPattern);
    if (match && !path.startsWith('__MACOSX/') && !path.split('/').includes('..')) {
      const key=match[2];
      if ((root!==null && root!==match[1]) || entries.has(key)) throw Error('请一次导入一个光影包，目录或文件重复');
      root=match[1];
      const len=u32(p+24), compressed=u32(p+20), offset=u32(p+42), method=u16(p+10);
      if (/\.png$/i.test(key)) {
        if (len>4*MB) {p+=46+n+u16(p+30)+u16(p+32);continue;}
      } else total+=len;
      if (len>4*MB || total>24*MB || u16(p+8)&1 || ![0,8].includes(method))
        throw Error('着色器文件过大、加密或压缩格式不受支持');
      if (offset+30>end || u32(offset)!==0x04034b50) throw Error('ZIP 文件头损坏');
      const start=offset+30+u16(offset+26)+u16(offset+28);
      if (start+compressed>end) throw Error('ZIP 数据越界');
      entries.set(key,{len,start,compressed,method});
    }
    p+=46+n+u16(p+30)+u16(p+32);
  }
  if (!entries.size) throw Error('ZIP 中没有 shaders 目录');
  const cache=new Map();
  async function read(key) {
    if (cache.has(key)) return cache.get(key);
    const entry=entries.get(key);
    if (!entry) return '';
    const {len,start,compressed,method}=entry;
    let raw=bytes.subarray(start,start+compressed);
    if (method===8) {
      const stream=new Blob([raw]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
      raw=new Uint8Array(len);
      let offset=0;
      for await (const chunk of stream) {
        if (offset+chunk.length>len) throw Error('解压大小异常');
        raw.set(chunk,offset);
        offset+=chunk.length;
      }
      if (offset!==len) throw Error('文件长度不符');
    }
    if (raw.length!==len) throw Error('文件长度不符');
    const s=/\.png$/i.test(key)?raw:utf8.decode(raw).replace(/\r/g,'');
    cache.set(key,s);
    return s;
  }
  return openShaderSources(entries,read,dimension);
}
async function openShaderSources(entries,read,dimension='overworld') {
  function resolve(from,name) {
    const path=name.startsWith('/') ? [] : from.split('/').slice(0,-1);
    for (const piece of name.split('/')) {
      if (piece==='..') {
        if (!path.length) throw Error('include 超出 shaders 目录');
        path.pop();
      } else if (piece && piece!=='.') path.push(piece);
    }
    return path.join('/');
  }
  let budget=32*1024*1024, includes=0;
  async function expand(key,stack=[]) {
    if (stack.length>40 || stack.includes(key)) throw Error('include 嵌套异常 '+key);
    if (++includes>8192 || !entries.has(key) || /\.png$/i.test(key)) throw Error('include 不可用 '+key);
    const s=await read(key);
    budget-=s.length;
    if (budget<0) throw Error('展开后的光影源码过大');
    let out='',cursor=0;
    for (const m of s.matchAll(/^[ \t]*#\s*include[ \t]+["<]?([^\s">]+)[">]?.*$/gm)) {
      const path=resolve(key,m[1]);
      out+=s.slice(cursor,m.index)+'\n';
      // Inactive branches may reference absent optional modules.
      out+=entries.has(path) ? await expand(path,[...stack,key]) : '#error Missing_include';
      out+='\n';
      cursor=m.index+m[0].length;
    }
    return out+s.slice(cursor);
  }
  const props=await read('shaders.properties');
  const required=props.match(/^\s*iris\.features\.required\s*=\s*([^\n#]+)/m)?.[1]?.trim();
  const programs=new Map(),world=dimension==='the_nether'?'world-1':dimension==='the_end'?'world1':'world0';
  for (const key of entries.keys()) {
    const m=key.match(/^(?:(world-?\d+)\/)?(\w+)\.fsh$/);
    if (m && (!m[1] || m[1]===world) && (!programs.has(m[2]) || m[1])) programs.set(m[2],key.slice(0,-4));
  }
  if (!programs.size) throw Error('光影包缺少 '+world+' 和通用片元着色器');
  const labels=new Map();
  for (const locale of ['en_US','zh_HK','zh_TW','zh_CN']) {
    const key=[...entries.keys()].find(k=>k.toLowerCase()==='lang/'+locale.toLowerCase()+'.lang');
    if (key) for (const [id,text] of packProperties(await read(key))) labels.set(id,text);
  }
  return {required,world,programs,entries,expand,props,labels,read};
}

// Resolve literal block.properties entries against the states in this snapshot.
// A qualified state takes priority over an unqualified block in the same pack.
function packMaterials(text,states) {
  const rules=new Map(), stack=[];
  let enabled=true;
  for (const line of text.replace(/\\[ \t]*\n\s*/g,' ').split('\n')) {
    const s=line.trim();
    if (/^#if/.test(s)) {
      const m=s.match(/^#if\s+MC_VERSION\s*(>=|<=|==|>|<)\s*(\d+)/);
      const n=Number(m?.[2]),v=12104;
      const hit=m && ({'>=':v>=n,'<=':v<=n,'==':v===n,'>':v>n,'<':v<n})[m[1]];
      stack.push({enabled,hit});
      enabled=enabled && !!hit;
    } else if (/^#else\b/.test(s) && stack.length) enabled=stack.at(-1).enabled && stack.at(-1).hit===false;
    else if (/^#endif\b/.test(s) && stack.length) enabled=stack.pop().enabled;
    else if (enabled) {
      const m=s.match(/^block\.(\d+)\s*=\s*(.*)/);
      if (!m) continue;
      for (const token of m[2].split('#')[0].split(/\s+/)) {
        const parts=token.split(':');
        if (!parts[0] || /^\d+$/.test(parts[0])) continue;
        const ns=parts.length>1 && !parts[1].includes('=')?parts.shift():'minecraft';
        const id=ns+':'+parts.shift();
        const conditions=parts.map(p=>p.split('='));
        if (!rules.has(id)) rules.set(id,[]);
        rules.get(id).push({value:Number(m[1]),conditions});
      }
    }
  }
  function lookup(id,state='') {
    let score=-1,result=0;
    const props=new Map(Array.from(state.matchAll(/([\w.-]+)=([\w.-]+)/g),m=>[m[1],m[2]]));
    for (const {conditions,value} of rules.get(id)||[]) {
      if (conditions.length<score || !conditions.every(([k,v])=>v?.split(',').includes(props.get(k)))) continue;
      score=conditions.length;
      result=value;
    }
    return result;
  }
  return {water:lookup('minecraft:water','level=0') || lookup('minecraft:flowing_water'),
    lava:lookup('minecraft:lava','level=0') || lookup('minecraft:flowing_lava'),
    ids:states.map(({id})=>lookup(id?.match(/[\w.-]+:[\w./-]+/)?.[0],id))};
}

// Packs may put buffer declarations inside a block comment so desktop GLSL
// doesn't see the format names. Read these before stripping comments.
function packBuffers(source,index) {
  const formats=new Map(),history=new Set(),mips=new Set();
  const text=source.replace(/\/\/[^\n]*/g,'');
  for (const [,key,setting,value] of text.matchAll(/\bconst\s+(?:int|bool)\s+(\w+?)(Format|Clear|MipmapEnabled)\s*=\s*(\w+)\s*;/g)) {
    const id=index(key);
    if (!Number.isInteger(id) || id<0 || id>31) continue;
    if (setting==='Format') formats.set(id,value);
    if (setting==='Clear' && value==='false') history.add(id);
    if (setting==='MipmapEnabled' && value==='true') mips.add(id);
  }
  return {formats,history,mips};
}

// A fullscreen output swaps with a scratch image. Keep separate pools for
// RGBA8 and RGBA16F or a slot will silently lose precision on every other pass.
function bufferPlan(passes,stages,primary,halfFloat) {
  const slots=new Set([0]),wide=new Set(),mipped=new Set(),history=new Set();
  for (const pass of passes) {
    for (const slot of pass.dest) slots.add(slot);
    for (const [slot,fmt] of pass.buffers.formats)
      if (halfFloat && /^(?:R11F_G11F_B10F|RGB10_A2|(?:R|RG|RGB|RGBA)(?:16F|32F|16|(?:8|16)_SNORM))$/.test(fmt)) wide.add(slot);
    for (const slot of pass.buffers.history) history.add(slot);
    for (const slot of pass.buffers.mips) mipped.add(slot);
  }
  for (const s of [wide,mipped,history]) for (const slot of s) if (!slots.has(slot)) s.delete(slot);
  history.delete(primary);
  history.delete(0);
  const scratch=[0,0];
  for (const pass of stages) {
    const used=[0,0];
    for (const slot of pass.dest) used[+wide.has(slot)]++;
    for (let i=0;i<2;i++) scratch[i]=Math.max(scratch[i],used[i]);
  }
  const cost=slots.size+wide.size+scratch[0]+2*scratch[1];
  return {slots,wide,history,scratch,mipped,cost:mipped.size?cost*4/3:cost};
}

// Verify the linked shader, since an inactive #ifdef still contains the source
// of the temporal filter. A viable resolve reads and rewrites a retained slot.
function temporalResolve(stages,history,index) {
  for (const stage of stages) {
    if (!stage.temporal) continue;
    const inputs=new Set(stage.uniforms.filter(u=>!u.image).map(u=>u.name));
    if (!inputs.has('gbufferPreviousProjection') || !inputs.has('gbufferPreviousModelView')) continue;
    for (const key of inputs) {
      const slot=index(key);
      if (history.has(slot) && stage.dest.includes(slot)) return {name:stage.name,slot};
    }
  }
  return null;
}

function packHistoryValid(prev,info) {
  if (!prev || prev.cutLayer!==info.cutLayer || prev.mode!==info.mode || prev.enabled!==info.enabled ||
      prev.skyType!==info.skyType || prev.medium!==info.medium || prev.xray!==info.xray ||
      prev.showEntities!==info.showEntities) return false;
  const delta=Math.abs(prev.minutes-info.minutes);
  if (Math.min(delta,1440-delta)>5) return false;
  // Preserve continuous movement for reprojection, reject teleports and hard turns.
  const a=prev.view,b=info.view;
  if (a[2]*b[2]+a[6]*b[6]+a[10]*b[10]<.9) return false;
  const {eye,at}=info.cam;
  const distance=Math.hypot(...eye.map((v,i)=>v-prev.eye[i]));
  return distance<=Math.max(4,.4*Math.hypot(...eye.map((v,i)=>v-at[i])));
}

// Desktop GLSL promotes integer literals in mixed products. ES needs matching
// types. Keep integer arithmetic intact and leave ambiguous declarations alone.
function promoteFloatProducts(src) {
  const floats=new Set(),other=new Set(),ints=new Set(),calls=new Map(),integerScalars=new Set(),scalars=new Set();
  const clean=src.replace(/\/\*[\s\S]*?\*\/|\/\/[^\n]*/g,'');
  const floatOutputs=new Set(Array.from(clean.matchAll(/\b(?:varying|out)\s+float\s+(\w+)\s*;/g),m=>m[1]));
  for (const [,names] of clean.matchAll(/\buniform\s+float\s+(\w+(?:\s*,\s*\w+)+)\s*;/g))
    for(const id of names.split(/\s*,\s*/)) {floats.add(id);scalars.add(id);}
  for (const [,type,id] of clean.matchAll(/\b(float|int|uint|bool|[biu]?vec[234]|mat[234])\s+(\w+)\b/g)) {
    if (type==='int') integerScalars.add(id);
    if (type==='float') scalars.add(id);
    (/^(?:float|vec[234]|mat[234])$/.test(type)?floats:other).add(id);
  }
  for (const [,id,value] of clean.matchAll(/^[ \t]*#\s*define[ \t]+(\w+)[ \t]+([^\n]*)/gm)) {
    (/^[+-]?(?:\d+\.\d*|\d*\.\d+)(?:e[-+]?\d+)?f?\s*$/i.test(value)?floats:other).add(id);
    if (/^-?\d+\s*$/.test(value)) ints.add(id);
  }
  for (const [,id,args] of clean.matchAll(/\b(?:float|vec[234]|void)\s+(\w+)\s*\(([^(){};]*)\)\s*[{;]/g)) {
    const types=args.split(',');
    const count=types.every(a=>/^\s*(?:in\s+)?float\s+\w+\s*$/.test(a))?types.length:0;
    calls.set(id,calls.has(id) && calls.get(id)!==count?0:count);
  }
  for (const id of other) floats.delete(id);
  const cast=v=>/^\d+$/.test(v)?v+'.0':ints.has(v)?'float('+v+')':v;
  return src.replace(/^(?![ \t]*#(?!\s*define\b)).+$/gm,line=>line
    .replace(/(?<![\w.])(\w+)([ \t]*=[ \t]*)(\w+)(?=[ \t]*;)/g,
      (m,id,op,value)=>scalars.has(id)&&floats.has(id)&&integerScalars.has(value)?id+op+'float('+value+')':m)
    .replace(/\b(?:min|max)\(\s*(\w+)\s*[*/]\s*\d+(?:\.\d*)?\s*,\s*\d+(?=\s*\))/g,
      (m,id)=>scalars.has(id)&&floats.has(id)?m+'.0':m)
    .replace(/(?<![\w.])(\w+)([ \t]*(?:==|!=|<=|>=|<|>)[ \t]*)([A-Z]\w*)\b/g,
      (m,id,op,value)=>integerScalars.has(id)&&floats.has(value)?'float('+id+')'+op+value:m)
    .replace(/(?<![\w.])(\w+)(?=[ \t]*(?:==|!=|<=|>=|<|>)[ \t]*-?\d*\.\d)/g,
      (m,id)=>integerScalars.has(id)?'float('+id+')':m)
    .replace(/(?<![\w.])(\w+)\s*=\s*-?\d+(?=\s*;)/g,(m,id)=>floatOutputs.has(id)&&floats.has(id)?m+'.0':m)
    .replace(/(\babs\(\s*)(\w+)(?=\s*[-+]\s*\d+\.\d*)/g,
      (m,prefix,id)=>integerScalars.has(id)?prefix+'float('+id+')':m)
    .replace(/\bfloat\([\w.]+\)\s*\/\s*\d+(?![.\w])/g,m=>m+'.0')
    .replace(/\babs\((\w+)\s*[-+]\s*\d+(?=\s*\))/g,(m,id)=>floats.has(id)?m+'.0':m)
    .replace(/(?<![\w.])(\d+)(\s*[-+]\s*)(\w+)(?=\s*\/\s*(\w+)\s*\))/g,
      (m,n,op,a,b)=>floats.has(a)&&floats.has(b)?n+'.0'+op+a:m)
    .replace(/\bfloat\((\w+)(?=\s*\/\s*\d+\.\d*)/g,(m,id)=>integerScalars.has(id)?'float(float('+id+')':m)
    .replace(/\b(\w+)(\s*\/=\s*)(\w+)(?=\s*;)/g,
      (m,id,op,n)=>floats.has(id)&&integerScalars.has(n)?id+op+'float('+n+')':m)
    .replace(/(?<![\w.])((\w+)(?:\.[xyzwrgbastpq]{1,4})?)([ \t]*(?:[*/]|==|!=|<=|>=|<|>)[ \t]*)(\w+)(?![.\w(])/g,
      (m,a,id,op,v)=>floats.has(id)?a+op+cast(v):ints.has(a)&&floats.has(v)?cast(a)+op+v:m)
    .replace(/\babs\((\w+)\)(\s*[*/]\s*)(\d+)(?![.\w])/g,(m,id)=>floats.has(id)?m+'.0':m)
    .replace(/(?<![.\w])(\d+)([ \t]*\*[ \t]*)(\w+)(?![.\w])/g,
      (m,n,op,id)=>floats.has(id)?n+'.0'+op+id:m)
    .replace(/\b(floor|ceil|round)\(([^();]*\bfloat\((\w+)\)[^();]*)\)(\s*\/\s*)\3\b/g,'$1($2)$4float($3)')
    .replace(/\b(\w+)\(([\w, \t]+)\)/g,(m,id,args)=>{
      const parts=args.split(',');
      return calls.get(id)===parts.length && parts.some(x=>ints.has(x.trim()))?
        id+'('+parts.map(x=>cast(x.trim())).join(', ')+')':m;
    }));
}

// Orbital views may start hundreds of blocks away. Shorten only the optical
// path through air, never the geometry or the path used for liquid absorption.
function orbitAtmosphere(src) {
  return src.replace(/\bvoid\s+(\w+)\s*\(([^(){};]*)\)\s*\{/g,(signature,name,args)=>{
    if (!/^(?:do|apply|render)?(?:normal|atmospheric|air|distance)fog$/i.test(name)) return signature;
    const inputs=args.split(',').map(s=>s.trim());
    const distance=inputs.map(s=>s.match(/^(?:in\s+)?float\s+(\w+)$/)?.[1])
      .find(id=>/^(?:lViewPos|viewLength|viewDistance|distance|dist)$/i.test(id));
    if (distance) return signature+'\n    '+distance+' *= maAirScale;';
    return signature;
  }).replace(/(\bvoid\s+(?:do|apply|render)?(?:normal|atmospheric|air|distance)fog\s*\([^{};]*\)\s*\{\s*float\s+\w+\s*=\s*length\(\s*\w+\s*\))\s*;/gi,'$1 * maAirScale;');
}

// Translate compatibility-profile syntax, then let the WebGL compiler process #if and function macros.
function packSource(source,vertex) {
  // Uppercase identifiers can be local RGB vectors as well as numeric macros.
  // float(vec3) compiles successfully but keeps only the red channel.
  const vectors=new Set();
  const code=source.replace(/\/\*[\s\S]*?\*\/|\/\/[^\n]*/g,' ');
  for (const [,id] of code.matchAll(/^[ \t]*#\s*define\s+(\w+)[ \t]+\(*\s*(?:[biu]?vec[234]|mat[234](?:x[234])?)\s*\(/gm))
    vectors.add(id);
  for (const [,names] of code.matchAll(/\b(?:[biu]?vec[234]|mat[234](?:x[234])?)\s+(\w+(?:\s*,\s*\w+(?=\s*[,;=]))*)/g))
    for (const id of names.split(/\s*,\s*/)) vectors.add(id);
  const scalar=id=>vectors.has(id)?id:'float('+id+')';
  return orbitAtmosphere(deferGlobals(promoteFloatProducts(source)))
    .replace(/^([ \t]*#(?:if|elif)\s+.*)\bANGELICA_VERSION(?=\s*[<>!=])/gm,(_,prefix)=>prefix+'0')
    .replace(/(\bfog\s*\*\s*)(BORDER_FOG_DISTANCE_\w+)(\s*\/\s*)(\d+)(?![\w.])/g,'$1float($2)$3$4.0')
    .replace(/(\b(?:tracePos\.y|altitude)\s*(?:-|[<>]=?)\s*)(\w+_ALT)\b/g,'$1float($2)')
    .replace(/\b(\w+_ALT)(?=\s*-\s*\w+\.y\b)/g,'float($1)')
    .replace(/(\)\s*\/\s*)(\w+_STORM_HEIGHT)\b/g,'$1float($2)')
    .replace(/(\batMidBlock\s*\/\s*)(\d+)(?![\w.])/g,'$1$2.0')
    .replace(/(\bvec3\(\d+\)\)\s*\+\s*)i\b/g,'$1float(i)')
    .replace(/(\*\s*)\(([A-Z_]+\s*\+\s*\d+\s*-\s*\w+\.x)\)/g,'$1float($2)')
    .replace(/\bgetOverlayNoise\((\d+),/g,'getOverlayNoise($1.0,')
    .replace(/(\batMidBlock\.[xyz]+\s*\/\s*)(\d+)(?![\w.])/g,'$1$2.0')
    .replace(/(vec3\(\d+\.\d+\)\)\s*\*\s*)(\d+)(\s*(?:\+\s*\d+\.\d+)?\)\s*\*\s*)(\d+)(?![\w.])/g,'$1$2.0$3$4.0')
    .replace(/(\*\s*)noiseSize\b/g,'$1float(noiseSize)')
    .replace(/(\b(?:spring|winter|summer|autumn)Time\s*>\s*)0\b(?!\.)/g,'$1 0.0')
    .replace(/(maxPlayerPosXZ\s*\/\s*)(\d+)(?![\w.])/g,'$1$2.0')
    .replace(/(\([A-Z][A-Z_\d]*\s*[-+]\s*\d+\))\s*\*\s*(?=\d+\.)/g,'float($1) * ')
    .replace(/(-vanillaAO\s*\+\s*)1\)/g,'$1 1.0)')
    .replace(/(\/=?\s*)ANISOTROPIC_FILTER\b/g,'$1float(ANISOTROPIC_FILTER)')
    .replace(/(\b(?:coloredLight\.b\)|starCoord)\s*\*\s*)(\d+)(?![\w.])/g,'$1$2.0')
    .replace(/(lightningFlashEffect\(.*?,\s*\d+\.\d+,\s*)0,\s*0\)/g,'$1 0.0,0)')
    .replace(/^[ \t]*#if[ \t]+(\w+)([ \t]*(?:>|==)[ \t]*[1-9]\d*|[ \t]*>[ \t]*0|[ \t]*==[ \t]*-[1-9]\d*)\b/gm,'#if defined($1) && $1$2')
    .replace(/(\b\w+\s*\/=?\s*|\)\s*\/\s*)(samples|sampleCountP?|AOSTEPS)\b/g,'$1float($2)')
    .replace(/(\b\w+\.[xyz]\s*\*\s*)sampleCount\b/g,'$1float(sampleCount)')
    .replace(/(\*\s*)atlasSize\.([xy])\b/g,'$1float(atlasSize.$2)')
    .replace(/(\bpow\(ao,\s*)SSAO_IM\b/g,'$1float(SSAO_IM)')
    .replace(/(visibility\s*-=\s*)moonPhase\b/g,'$1float(moonPhase)')
    .replace(/(worldPos.y\s*\+\s*cameraPosition.y\s*-\s*)FOG_HEIGHT_Y/g,'$1float(FOG_HEIGHT_Y)')
    .replace(/\bexp2\(FOG_HEIGHT_FALLOFF\)/g,'exp2(float(FOG_HEIGHT_FALLOFF))')
    .replace(/(\bheldLight\d*\s*=\s*)(heldBlockLightValue\d*)\b/g,'$1float($2)')
    .replace(/(\bheldLight\d*\s*=\s*)(\d+)(?![\w.])/g,'$1$2.0')
    .replace(/(\b(?:\d+\.\d+|[\w.]+)\s*[*+-]\s*)(subsurfaceMode|shadowMapResolution|OSIEBCA)\b/g,'$1float($2)')
    .replace(/\b(moonPhase|materialMaskInt|frameCounter)\s*([*+-])\s*(?=\d+\.)/g,'float($1)$2')
    .replace(/\bi\s*\+\s*gradNoise\b/g,'float(i)+gradNoise')
    .replace(/\b(CLOUD_THICKNESS)\s*\*\s*CLOUD_VOLUMETRIC_SCALE\b/g,'float($1)*float(CLOUD_VOLUMETRIC_SCALE)')
    .replace(/\b(atlasSizeM\s*=\s*)atlasSize\b/g,'$1vec2(atlasSize)')
    .replace(/\b([ih])\s*<\s*(sals[XY])\b/g,'$1<float($2)')
    .replace(/\bmin\(1,\s*(\w+\.[xyzw])\)/g,'min(1.0,$1)')
    .replace(/\bsmoothstep\(0,\s*1,/g,'smoothstep(0.,1.,')
    .replace(/(?<![.\w])(\d+)\s*\*\s*length\(/g,'$1.0*length(')
    .replace(/(\beyeBrightSmoothFloat\.y\s*\*\s*\.8\s*\+\s*)48\b(?!\.)/g,'$148.0')
    .replace(/(float\(maxSamples\)\)\s*\+\s*)1\b(?!\.)/g,(_,a)=>a+'1.0')
    .replace(/\/[ \t]*(shadowMapResolution|shadowSamples|CHEAP_GODRAY_SAMPLES|salsSampleCount)\b/g,'/float($1)')
    .replace(/\b(shadowSamples|nearSamples)\s*\*\s*(?=\d+\.)/g,'float($1) * ')
    .replace(/(\d+\.\d+\s*\*\s*)(nearSamples)\b/g,'$1float($2)')
    .replace(/(\b(?:furthestPlane|eyeBrightSmoothFloat\.y|moonNormalY \* moonNormalY\))\s*[<>+]\s*)(\d+)(?![.\w])/g,'$1$2.0')
    .replace(/\bmod\(max\((mc_Entity\.\w)\s*-\s*(\d+),\s*0\),\s*(\d+)\)/g,'mod(max($1-$2.0,0.0),$3.0)')
    .replace(/\bmin\((planeDifference\s*\/\s*sampleLength),\s*(\w+)\)/g,'min($1,float($2))')
    .replace(/(\bfloat\s+\w+\s*=\s*)CLOUD_HEIGHT\b/g,'$1float(CLOUD_HEIGHT)')
    .replace(/(\*\s*CLOUD_VOLUMETRIC_SCALE\s*\+\s*)(\d+)(?![.\w])/g,'$1$2.0')
    .replace(/(\bfloat\s+\w+\s*=\s*[^;\n]*\*\s*)CLOUD_THICKNESS\b/g,'$1float(CLOUD_THICKNESS)')
    .replace(/(\bvec[23]\s+\w+[ \t]*=[ \t]*)(textureSize\([^;]+\));/g,(_,a,b)=>a+a.trim().slice(0,4)+'('+b+');')
    .replace(/\b(float|int)\s+(\w+)[ \t]*=[ \t]*(?:textureSize\(([^)]+)\)\.([xy]));/g,'$1 $2 = $1(textureSize($3).$4);')
    .replace(/\b(frameMod|samples)[ \t]*\*[ \t]*(?=\d+\.)/g,'float($1) * ')
    .replace(/(?<![.\w])(\d+)[ \t]*\*[ \t]*(pi|tau)\b/g,'$1.0 * $2')
    .replace(/(\b\d+\.\d*[ \t]*\/[ \t]*)(samples|sampleCount|ATM_FOG_DISTANCE)\b/g,'$1float($2)')
    .replace(/(\bfogFactor[ \t]*\/[ \t]*)ATM_FOG_DISTANCE\b/g,'$1float(ATM_FOG_DISTANCE)')
    .replace(/\bi[ \t]*\+[ \t]*(dither\w*)\b/g,'float(i)+$1')
    .replace(/\b(visibility)[ \t]*>[ \t]*0\b(?!\.)/g,'$1>0.')
    .replace(/\bgl_Fog\.(start|end|density|scale)\b/g,(_,k)=>'maFog.'+({start:'x',end:'y',density:'z',scale:'w'})[k])
    .replace(/\bgl_Fog\.color\b/g,'vec4(maFogColor,1.)')
    .replace(/(\b\w+[ \t]*-[ \t]*)moonPhase\b/g,'$1float(moonPhase)')
    .replace(/\*[ \t]*(\d+)[ \t]*\*[ \t]*(pi|tau)\b/g,'* $1.0 * $2')
    .replace(/\b(BORDER_FOG_DISTANCE_\w+)[ \t]*\*[ \t]*fog\b/g,'float($1)*fog')
    .replace(/([+-][ \t]*)SEASON_TRANSITION_START\b/g,'$1float(SEASON_TRANSITION_START)')
    .replace(/\bint\((worldDay[ \t]*\*[ \t]*\d+)[ \t]*\+[ \t]*worldTimeSmooth[ \t]*\+[ \t]*(\w+[ \t]*\*[ \t]*\w+)\)[ \t]*%[ \t]*\((\w+[ \t]*\*[ \t]*\d+)\)/g,'float(int(float($1)+worldTimeSmooth+float($2)) % ($3))')
    .replace(/\bclamp\((\w+)[ \t]*-[ \t]*(\w+)[ \t]*\*[ \t]*(\d+),[ \t]*0,[ \t]*\2\)[ \t]*\/[ \t]*\2\b/g,'clamp($1-float($2*$3),0.,float($2))/float($2)')
    .replace(/^[ \t]*#(?:version|extension|pragma)\b.*$/gm,'')
    .replace(/\b(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?[fF]\b/g,'$1$2')
    .replace(/\b(?:noperspective|precise)\s+/g,'')
    .replace(/\buniform\s+(\w+)\s+(\w+)[ \t]*=[ \t]*[^;]+;/g,'uniform $1 $2;')
    .replace(/\b1[ \t]*-[ \t]*\([ \t]*(?=\w+[ \t]*\/[ \t]*\([ \t]*\d*\.)/g,'1.0-(')
    .replace(/(?<![.\w])(\d+)[ \t]*([+\-])[ \t]*(?=\w+[ \t]*[*\/][ \t]*\d*\.)/g,'$1.0 $2 ')
    .replace(/(\btexture(?:2D|3D|Cube)?Lod(?:ARB|EXT)?\([^;\n]*?,[ \t]*)(\d+)([ \t]*\))/g,'$1$2.0$3')
    .replace(/(\b\w+\.[xyzwrgba][ \t]*[><]=?[ \t]*-?\d+)(?![.\w])/g,'$1.0')
    .replace(/\bmod\([ \t]*(\w+)[ \t]*,[ \t]*(\d+)[ \t]*\)/g,'mod(float($1),$2.0)')
    .replace(/\((\w+[ \t]*[+\-][ \t]*\w+[ \t]*\*[ \t]*\d+)\)[ \t]*\*[ \t]*(?=\d+\.)/g,'float($1) * ')
    .replace(/\b(viewWidth|viewHeight)[ \t]*([-+])[ \t]*(\d+)(?![.\w])/g,'$1$2$3.0')
    .replace(/\bint\([ \t]*([A-Z][A-Z_0-9]+)[ \t]*([+\-])[ \t]*(\w+)[ \t]*\)/g,'int(float($1)$2float($3))')
    .replace(/(\b(?!UV\b)[A-Z][A-Z_\d]*)[ \t]*([*\/])[ \t]*(?=\d+\.)/g,(m,id,op)=>vectors.has(id)?m:'float('+id+') '+op+' ')
    .replace(/(\bfloat\s+\w+[ \t]*=[ \t]*)([A-Z][\w]*)([ \t]*;)/g,'$1float($2)$3')
    .replace(/\b(eyeBrightness(?:Smooth)?\.[xy])[ \t]*\//g,'float($1) /')
    .replace(/\bisEyeInWater[ \t]*==[ \t]*(\d+)\.0\b/g,'isEyeInWater == $1')
    .replace(/(\d+\.\d+[ \t]*-[ \t]*)isEyeInWater\b/g,'$1float(isEyeInWater)')
    .replace(/\b(step\([^\n;]+?\))[ \t]*==[ \t]*(\d+)(?![.\w])/g,'$1 == $2.0')
    .replace(/(\b\w+[ \t]*=[ \t]*)(cloudAlt\d+i)[ \t]*\+/g,'$1float($2) +')
    .replace(/(\b(?:max|min|clamp)\([^()\n;]*\))[ \t]*([+\-])[ \t]*(\d+)(?![\w.])/g,'$1 $2 $3.0')
    .replace(/\b(blockLightEmission|worldTime|worldDay)[ \t]*\/[ \t]*(?=\d+\.)/g,'float($1) /')
    .replace(/\bblockLightEmission(?=\s*[<>]=?\s*\d+\.)/g,'float(blockLightEmission)')
    .replace(/\b(frameTimeCounter|viewWidth|viewHeight|frameTime|sunAngle)[ \t]*([*\/+-])[ \t]*(\d+)(?![\w.])/g,'$1 $2 $3.0')
    .replace(/(\bfloat\s+\w+[ \t]*=[ \t]*)(\d+)[ \t]*([+-])[ \t]*(?=[A-Za-z_])/g,'$1$2.0 $3 ')
    .replace(/(\bfloat\s+\w+[ \t]*=[ \t]*[^;?\n]+\?[ \t]*)(\d+)([ \t]*:[ \t]*)(\d+)([ \t]*;)/g,'$1$2.0$3$4.0$5')
    .replace(/(\d+\.\d+[ \t]*[*\/][ \t]*)([A-Z][A-Z0-9_]+)\b/g,(m,prefix,id)=>vectors.has(id)?m:prefix+'float('+id+')')
    .replace(/(\b(?:uv|a)[ \t]*\*[ \t]*)(\d+)(?![.\w])/g,'$1$2.0')
    .replace(/(\bfloat\s+\w+[ \t]*=[ \t]*)(-?\d+)([ \t]*;)/g,'$1$2.0$3')
    .replace(/(\bfloat\s+\w+\s*=\s*)(-?\d+)\s*\*\s*([A-Z][A-Z_\d]*)(?=\s*;)/g,'$1$2.0 * float($3)')
    .replace(/\bmix\([ \t]*(\d+)[ \t]*,/g,'mix($1.0,')
    .replace(/(\b(?:tau|pi)[ \t]*\*[ \t]*)([A-Z]\w*)\b/g,(_,prefix,id)=>prefix+scalar(id))
    .replace(/\b([A-Z][A-Z_\d]+)[ \t]*\*[ \t]*\([ \t]*(pi|tau)\b/g,(_,id,angle)=>scalar(id)+' * ('+angle)
    .replace(/(\b\w+[ \t]*=[ \t]*)max\((heldBlockLightValue\w*),[ \t]*(heldBlockLightValue\w*)\)/g,'$1float(max($2,$3))')
    .replace(/(\b(?:heldLight|lViewPos)[ \t]*(?:=|>|<|\*)[ \t]*)(\d+)(?![.\w])/g,'$1$2.0')
    .replace(/(\b\w+Intensity[ \t]*[<>][ \t]*)(\d+)(?![\w.])/g,'$1$2.0')
    .replace(/\b0[ \t]*\+[ \t]*offset\.x\b/g,'offset.x')
    .replace(/\bscale[ \t]*\/[ \t]*textSize\b/g,'scale / float(textSize)')
    .replace(/(\.[xyzwrgba]{1,4}[ \t]*\*[ \t]*)([A-Z]\w*)\b/g,(_,prefix,id)=>prefix+scalar(id))
    .replace(/\b([A-Z][A-Z_0-9]*)[ \t]*([+-])[ \t]*(?=\d+\.)/g,(_,id,op)=>scalar(id)+op)
    .replace(/(\bceil\([^;\n]*?\)[ \t]*\+[ \t]*)(\d+)(?![.\w])/g,'$1$2.0')
    .replace(/\bisEyeInWater[ \t]*\*/g,'float(isEyeInWater) *')
    .replace(/^([ \t]*const float \w+ *=.*)$/gm,line=>line.replace(/\bSTAR_BRIGHTNESS\b/g,'float(STAR_BRIGHTNESS)'))
    .replace(/\bshadow2D\(/g,'maShadow(')
    .replace(/\babs\((moonPhase[ \t]*-[ \t]*\d+)\)[ \t]*\//g,'float(abs($1)) /')
    .replace(/(\bvec2\(cos\(n\).*?)\/ s;/g,'$1/ float(s);')
    .replace(/\bgradientNoise[ \t]*\+[ \t]*i\b/g,'gradientNoise + float(i)')
    .replace(/(float\(maxSamples\)\)\s*\+\s*)1\b(?!\.)/g,(_,a)=>a+'1.0')
    .replace(/(float\(\w+\)\s*[*+\/-]\s*)(\d+)(?![\w.])/g,'$1$2.0')
    .replace(/(float\(OSIEBCA\)\s*\*\s*)reduceAmount\b/g,'$1float(reduceAmount)')
    .replace(/\bfloat\(j \+ dither\)/g,'(float(j)+dither)')
    .replace(/(16\.0 - |30\.0\+)i\b/g,'$1float(i)')
    .replace(/\bi \* dismult( \+ 1\b(?!\.))?/g,(_,add)=>'float(i) * dismult'+(add?' + 1.0':''))
    .replace(/\(i \+ 8\) \* 0\.125/g,'float(i + 8) * 0.125')
    .replace(/float rotation = \(i - .*?;/g,m=>m.replace(/\bi\b/g,'float(i)').replace(/\b(11|21)\b/g,'$1.0'))
    .replace(/(mod\(float\(\w+\),\s*)(\d+)\)/g,'$1$2.0)')
    .replace(/(\d+\.\d+\s*\/\s*)repeat\b/g,'$1float(repeat)')
    .replace(/(\bvec2\(cos\(n\).*?)\/ s\)/g,'$1/float(s))')
    .replace(/\b(cloudAltitude)(?=\s*[*+-] )/g,'float($1)')
    .replace(/(stepMult \+ dither \+ )1\)/g,'$11.0)')
    .replace(/(#define\s+\w+\s+)(SSAO_I)\s*\*\s*(SSAO_I_FACTOR)\b/g,'$1(float($2)*float($3))')
    .replace(/(\btracePos\.y\s*-\s*)cloudAltitude\b/g,'$1float(cloudAltitude)')
    .replace(/\bvarying\b/g,vertex?'out':'in')
    .replace(/\battribute\b/g,'in')
    .replace(/\bsample\b/g,'maSample')
    .replace(/\btexture\b(?!\s*\()/g,'maAtlas')
    .replace(/\btexture(?:2D|3D|Cube)Lod(?:ARB|EXT)?\b/g,'textureLod')
    .replace(/\btexture(?:2D|3D|Cube)\b/g,'texture')
    .replace(/\btexture2DGradARB\b/g,'textureGrad')
    .replace(/\bgl_FragData\s*\[\s*(\d+)\s*\]/g,'maOut$1')
    .replace(/\bgl_FragColor\b/g,'maOut0')
    .replace(/\bgl_TextureMatrix\s*\[\s*0\s*\]/g,'mat4(1.)')
    .replace(/\bgl_TextureMatrix\s*\[\s*1\s*\]/g,'mat4(1./256.)')
    .replace(/\bftransform\s*\(\s*\)/g,'maPosition')
    .replace(/\bgl_MultiTexCoord0\b/g,'maUV')
    .replace(/\bgl_MultiTexCoord1\b/g,'maLight')
    .replace(/\bgl_Vertex\b/g,'maPosition')
    .replace(/\bgl_Color\b/g,'maColor')
    .replace(/\bgl_NormalMatrix\b/g,'mat3(1.)')
    .replace(/\bgl_Normal\b/g,'maNormal');
}

// Desktop GLSL permits uniform-dependent global initializers. Keep their #if guards and
// declaration order, but evaluate them inside the entry point on GLSL ES.
function deferGlobals(source) {
  let depth=0, invocations=[];
  const branch=[];
  const lines=source.replace(/\/\*[\s\S]*?\*\//g,m=>m.replace(/[^\n]/g,' ')).replace(/\/\/[^\n]*/g,'').split('\n');
  for (let i=0;i<lines.length;i++) {
    let line=lines[i];
    if (/^\s*#/.test(line)) {
      if (/^\s*#\s*if(?:n?def)?\b/.test(line)) branch.push(depth);
      else if (/^\s*#\s*(?:else|elif)\b/.test(line) && branch.length) depth=branch.at(-1);
      else if (/^\s*#\s*endif\b/.test(line)) branch.pop();
      continue;
    }
    if (/^\s*(?:void|float|int|bool|[biu]?vec[234]|mat[234])\s+\w+\s*\(/.test(line)) depth=0;
    if (depth===0) {
      if (/^\s*(float|int|bool|[iub]?vec[234]|mat[234])\s+\w+(?:\[\d+\])?\s*=[^;]*$/.test(line)) {
        for (let k=i+1;k<lines.length && !line.includes(';') && !lines[k].includes('#');k++) {
          line+=' '+lines[k].trim();
          lines[k]='';
        }
        lines[i]=line;
      }
      // Conditional terms embedded in an initializer must remain inside the same preprocessor branches.
      const partial=line.match(/^\s*((float|int|bool|[iub]?vec[234]|mat[234])\s+(\w+))\s*=\s*([^;]+)$/);
      if (partial) {
        const end=lines.findIndex((l,k)=>k>i && l.includes(';'));
        if (end>i && end-i<32) {
          const key='MA_INIT_'+i;
          lines[i]=partial[1]+';\n#define '+key+' '+partial[3]+' = maValue'+i+'();\n'+partial[2]+' maValue'+i+'(){return '+partial[4];
          lines[end]+='}';
          invocations.push('#ifdef '+key+'\n'+key+'\n#endif');
          i=end;
          continue;
        }
      }
      const multi=line.match(/^\s*(\w+)\s+(\w+)\s*=\s*([^;]+),\s*(\w+)\s*=(?!=)\s*([^;]+);\s*$/);
      if (multi && /^(?:float|vec[234])$/.test(multi[1])) {
        const [,type,id,a,id2,b]=multi;
        lines[i]=type+' '+id+', '+id2+';\n#define MA_INIT_'+i+' maSet'+i+'();\nvoid maSet'+i+'(){'+id+'='+a+';'+id2+'='+b+';}';
        invocations.push('#ifdef MA_INIT_'+i+'\nMA_INIT_'+i+'\n#endif');
        continue;
      }
      const init=line.match(/^\s*((?:float|int|bool|[iub]?vec[234]|mat[234])\s+(\w+)(?:\[\d+\])?)\s*=\s*([^;]+);\s*$/);
      if (init) {
        const key='MA_INIT_'+i;
        lines[i]=init[1]+';\n#define '+key+' maSet'+i+'();\nvoid maSet'+i+'(){ '+init[2]+' = '+init[3]+'; }';
        invocations.push('#ifdef '+key+'\n'+key+'\n#endif');
      }
    }
    for (const c of line) depth+=c==='{'?1:c==='}'?-1:0;
  }
  return lines.join('\n')+'\nvoid maInit(){\n'+invocations.join('\n')+'\n}\n';
}

// Each directive stays inside its original #if. The GLSL preprocessor selects the
// last active layout. Query the linked names instead of counting inactive writes.
function fragmentLayout(source,limit) {
  const layouts=[];
  const marked=source.replace(/\/\*\s*(DRAWBUFFERS|RENDERTARGETS)\s*:\s*([\d,\s]+?)\s*\*\//g,(_,kind,list)=>{
    if (layouts.length>=128) throw Error('输出布局过多');
    const slots=kind==='DRAWBUFFERS'?[...list.trim()]:list.split(',');
    layouts.push(slots.map(Number));
    return '\n#define MA_LAYOUT_'+(layouts.length-1)+'\n';
  });
  // Keep explicit desktop outputs as globals. Copy after the original main
  // returns, preserving early returns, local names and conditional declarations.
  const outputs=new Set();
  let frag=packSource(marked,false).replace(
    /\blayout\s*\(\s*location\s*=\s*(\d+)\s*\)\s*out\s+(?:(?:lowp|mediump|highp)\s+)?vec4\s+(\w+)\s*;/g,
    (_,slot,name)=>{
      outputs.add(Number(slot));
      return 'vec4 '+name+';\n#define MA_RESULT_'+Number(slot)+' '+name+'\n';
    });
  frag=frag.replace(/\bvoid\s+main\s*\(/g,outputs.size?'void maFragmentBody(':'void maPackFragment(');
  if (outputs.size) {
    frag+='\nvoid maPackFragment(){maFragmentBody();\n';
    for(const slot of outputs) frag+='#ifdef MA_RESULT_'+slot+'\nmaOut'+slot+'=MA_RESULT_'+slot+';\n#endif\n';
    frag+='}\n';
  }
  const highest=Math.max(-1,...new Set(Array.from(frag.matchAll(/\bmaOut(\d+)\b/g),m=>Number(m[1]))));
  if (highest<0 || highest>31) throw Error('没有有效的颜色输出');
  const indices=Array.from({length:highest+1},(_,i)=>i);
  const declare='vec4 '+indices.map(i=>'maOut'+i).join(',')+';\n';
  let footer='\n';
  const fallback=layouts.length? [0]:indices;
  for (let n=layouts.length-1;n>=-1;n--) {
    if (n>=0) footer+=(n===layouts.length-1?'#if':'#elif')+' defined(MA_LAYOUT_'+n+')\n';
    else if (layouts.length) footer+='#else\n';
    const ids=layouts[n]||fallback;
    if (ids.length>limit || ids.some(id=>id>31) || new Set(ids).size!==ids.length) {
      footer+='#error Unsupported_output_layout\n';
      continue;
    }
    const label='maTarget'+(n+1)+'_';
    for (let j=0;j<ids.length;j++) footer+='layout(location='+j+') out vec4 '+label+j+';\n';
    footer+='void maWrite(){'+ids.map((_,j)=>label+j+'=maOut'+j+';').join('')+'}\n';
  }
  if (layouts.length) footer+='#endif\n';
  return {frag,declare,footer,layouts:[fallback,...layouts]};
}

function packPair(vsh,fsh,terrainVS,limit=4) {
  const head='#version 300 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\nprecision highp sampler3D;\nprecision highp sampler2DShadow;\nuniform vec4 maFog; uniform vec3 maFogColor; uniform float maAirScale;\n#define MC_RENDER_STAGE_SKY 1\n#define MC_RENDER_STAGE_STARS 2\n#define MC_RENDER_STAGE_MOON 3\n#define MC_VERSION 12104\n#define IRIS_VERSION 0\n#define MC_GL_VERSION 330\n#define MC_RENDER_QUALITY 1.0\n';
  function terrainInputs(src) {
    return src.replace(/\bgl_ModelViewProjectionMatrix\b/g,'(maProjection*maCameraView)')
      .replace(/\bgl_ModelViewMatrix\b/g,'maCameraView')
      .replace(/\bgl_ProjectionMatrix\b/g,'maProjection')
      .replace(/\bgl_NormalMatrix\b/g,'mat3(maCameraView)')
      .replace(/\bgl_FogFragCoord\b/g,'maFogDepth')
      .replace(/\bftransform\s*\(\s*\)/g,'maClip');
  }
  let vertex=packSource(terrainVS?terrainInputs(vsh):vsh,true).replace(/\bvoid\s+main\s*\(/g,'void maPackVertex(');
  const {frag,declare,footer,layouts}=fragmentLayout(terrainVS?terrainInputs(fsh):
    fsh.replace(/\bgl_(?:ModelViewProjection|ModelView|Projection)Matrix\b/g,'mat4(1.)'),limit);
  const globals='vec4 maPosition,maUV,maLight,maColor;\nvec3 maNormal;\n';
  if (!terrainVS) {
    return {layouts,vs:head+globals+vertex.replace(/\bgl_(?:ModelViewProjection|ModelView|Projection)Matrix\b/g,'mat4(1.)')+'\n'+
      'void main(){ vec2 uv=vec2(gl_VertexID==1?2.:0.,gl_VertexID==2?2.:0.); maPosition=vec4(uv*2.-1.,0.,1.); maUV=vec4(uv,0.,1.); maColor=vec4(1.); maInit(); maPackVertex(); }',
      fs:head+'vec4 maShadow(sampler2DShadow t, vec3 p){return vec4(texture(t,p));}\n'+declare+'\n'+frag+footer+'\nvoid main(){maInit();maPackFragment();maWrite();}'};
  }
  // Retain instance placement, clipping and billboards. Simple terrain programs can then use the atlas directly.
  const base=terrainVS.replace(/^#version.*\n/,'').replace('void main()', 'void maSceneVertex()');
  // Iris stores the vector to the block center in 1/64-block units, and
  // the source emission (independent of received light) in the fourth lane.
  // Some packs declare the entity ID as a vertex input instead of a uniform.
  // Don't let WebGL alias it to the floating-point tangent attribute.
  vertex=vertex.replace(/\b(?:layout\s*\([^)]*\)\s*)?in\s+int\s+(blockEntityId|entityId)\s*;/g,'uniform int $1;');
  const mid=/\b(?:layout\s*\([^)]*\)\s*)?in\s+(?:(?:lowp|mediump|highp)\s+)?vec([34])\s+at_midBlock\s*;/g;
  const hasEmission=Array.from(vertex.matchAll(mid)).some(m=>m[1]==='4');
  vertex=vertex.replace(mid,(_,n)=>'\n#define at_midBlock '+(n==='4'?'maMidBlock':'maMidBlock.xyz')+'\n');
  const camera=(hasEmission?'#define IRIS_FEATURE_BLOCK_EMISSION_ATTRIBUTE 1\n':'')+
    'uniform mat4 maCameraView,maProjection; uniform vec3 maEye;\n';
  const vs=head+base+'\n'+camera+globals+'out float maFogDepth;vec4 maClip,maMidBlock;\n'+vertex+'\n'+`
    layout(location=4) in vec3 maFace;
    layout(location=8) in float maEmission;
    uniform highp sampler3D maLights;
    uniform highp sampler3D maDaylight;
    uniform float maScale,maSkyScale;
    uniform vec3 maVertexTint;
    void main(){
      maSceneVertex();
      maClip=gl_Position;
      maFogDepth=length(vWorld-maEye);
      maPosition=vec4(vWorld-maEye,1.); maUV=vec4(vUV,0.,1.); maColor=vec4(vCol*maVertexTint,1.);
      maNormal=dot(maFace,maFace)>.01?normalize(maFace):vec3(0.,1.,0.);
      vec3 local=uBlockMode>.5?aPos:fract(vWorld-maNormal*.001);
      maMidBlock=vec4((vec3(.5)-local)*64.,maEmission);
      vec3 samplePoint=(vWorld+maNormal*.48).xzy;
      float block=0.;
      if (maScale>0.) block=texture(maLights,(samplePoint/maScale+1.)/vec3(textureSize(maLights,0))).r;
      float sky=texture(maDaylight,(samplePoint/maSkyScale+1.)/vec3(textureSize(maDaylight,0))).r;
      maLight=vec4(vec2(max(block,maEmission/15.),sky)*240.+8.,0.,1.);
      maInit(); maPackVertex();
    }`;
  const fs=head+camera+'vec4 maShadow(sampler2DShadow t, vec3 p){return vec4(texture(t,p));}\n'+declare+'\n'+`
    in float maFogDepth;
    in vec3 vWorld; in float vY; in float vLayer;
    uniform float uCutLayer,uCut,uAlpha;
    uniform mat3 maView;
    `+frag+footer+`
    void main(){
      if (vLayer>=0. ? vLayer>=uCutLayer-.001 : vY>=uCut-.001) discard;
      maInit(); maPackFragment();
      if (maOut0.a<.05) discard;
      maOut0.a*=uAlpha;maWrite();
    }`;
  return {vs,fs,layouts};
}
