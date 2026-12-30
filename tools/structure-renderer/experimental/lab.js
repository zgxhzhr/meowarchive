function createPackLab(context) {
  const {gl,VS,program,loc,draw,maxDim}=context;
  const halfFloat=!!(gl.getExtension('EXT_color_buffer_float') || gl.getExtension('EXT_color_buffer_half_float'));
  const world=makeWorldBridge(context);
  let skylight;
  const noSky={width:1,depth:1,height:1,levels:new Uint8Array(1),scale:1};
  const emission=Uint8Array.from(context.model.states,s=>snapshotEmission(s,String(s.id).match(/[\w.-]+:[\w./-]+/)?.[0]||''));
  const lava=context.model.states.findIndex(s=>/\bminecraft:(?:flowing_)?lava\b/.test(s.id));
  function material(i) {
    if (!active) return;
    const fluid=i==='water'||i==='lava';
    gl.vertexAttrib4f(7,fluid?active.materials[i]:active.materials.ids[i]||0,i==='water'?1:0,0,1);
    gl.vertexAttrib1f(8,i==='lava'?(emission[lava]??15):emission[i]||0);
  }
  const motion=document.getElementById('motion');
  let seconds=0,lastT=0;
  const root=document.createElement('section');
  root.id='packLab';
  root.innerHTML='<div><b>光影包 <small>实验</small></b><button type="button" id="packPick">ZIP</button><button type="button" id="packDir">文件夹</button><button type="button" id="packOff" disabled>卸载</button></div>'+
    '<input hidden id="packFile" type="file" accept=".zip"><input hidden id="packFolder" type="file" webkitdirectory multiple><output id="packStatus">拖入本地 Minecraft 光影包，自动匹配当前维度。</output>'+
    '<details hidden><summary>兼容报告</summary><pre></pre></details>';
  document.getElementById('lighting').append(root);
  const panel=document.createElement('div');
  panel.hidden=true;
  panel.id='packOptions';
  root.append(panel);
  root.addEventListener('keydown',e=>{ if (e.key!=='Escape') e.stopPropagation(); });
  const input=root.querySelector('input'),off=root.querySelector('#packOff'),status=root.querySelector('output');
  const details=root.querySelector('details');
  root.querySelector('#packPick').onclick=()=>input.click();
  const folder=root.querySelector('#packFolder');
  root.querySelector('#packDir').onclick=()=>folder.click();
  folder.onchange=()=>{
    const files=Array.from(folder.files);folder.value='';
    if (files.length) load({name:files[0].webkitRelativePath.split('/')[0],files});
  };
  input.onchange=()=>{const file=input.files[0]; input.value=''; if (file) load(file);};
  window.addEventListener('dragover',e=>e.preventDefault());
  window.addEventListener('drop',e=>{
    e.preventDefault();
    const file=e.dataTransfer.files[0];
    if (file) {
      if (document.getElementById('lighting').hidden || document.getElementById('drawer').hidden)
        document.querySelector('[data-tool=light]').click();
      load(file);
    }
  });
  motion?.addEventListener('click',draw);
  let active=null,epoch=0,targets=null,frame=0,scene;
  function clear() {
    epoch++;
    if (active) for (const pass of active.passes) gl.deleteProgram(pass.id);
    if (active) for (const img of active.images.values()) img?.bitmap.close();
    active=null;
    release();
    off.disabled=true;
    details.hidden=true;
    panel.hidden=true;
    panel.replaceChildren();
  }
  const environment=document.getElementById('environment');
  let selected;
  environment.addEventListener('change',()=>{if (selected) load(selected.file,selected.settings);});
  off.onclick=()=>{ selected=null;clear(); status.textContent='已恢复默认渲染'; draw(); };

  function compile(pair,name) {
    const id=gl.createProgram(), shaders=[];
    try {
      for (const [type,src] of [[gl.VERTEX_SHADER,pair.vs],[gl.FRAGMENT_SHADER,pair.fs]]) {
        const sh=gl.createShader(type);
        shaders.push(sh);
        gl.shaderSource(sh,src);
        gl.compileShader(sh);
        if (!gl.getShaderParameter(sh,gl.COMPILE_STATUS)) {
          const log=gl.getShaderInfoLog(sh).replace(/\0/g,'').trim();
          const errors=[...new Set(Array.from(log.matchAll(/ERROR: \d+:(\d+)/g),m=>Number(m[1])))].slice(0,6);
          throw Error((shaders.length===1?'VS ':'FS ')+log.slice(0,340)+' '+errors.map(n=>(src.split('\n')[n-1]||'').trim().slice(0,116)).join(' | '));
        }
        gl.attachShader(id,sh);
      }
      for (const [a,key] of Object.entries({aPos:'pos',aUV:'uv',aCol:'col',aOff:'off'}))
        gl.bindAttribLocation(id,loc[key],a);
      gl.bindAttribLocation(id,5,'at_tangent');
      gl.bindAttribLocation(id,6,'mc_midTexCoord');
      gl.bindAttribLocation(id,7,'mc_Entity');
      gl.linkProgram(id);
      if (!gl.getProgramParameter(id,gl.LINK_STATUS)) throw Error(gl.getProgramInfoLog(id));
      const uniforms=[];
      for (let i=0;i<gl.getProgramParameter(id,gl.ACTIVE_UNIFORMS);i++) {
        const u=gl.getActiveUniform(id,i);
        uniforms.push({name:u.name,type:u.type,at:gl.getUniformLocation(id,u.name)});
      }
      const dest=pair.layouts.find((slots,i)=>gl.getFragDataLocation(id,'maTarget'+i+'_0')===0);
      if (!dest) throw Error('此配置未启用输出');
      return {id,name,uniforms,dest};
    } catch (e) {
      gl.deleteProgram(id);
      throw e;
    } finally {
      for (const sh of shaders) gl.deleteShader(sh);
    }
  }

  // Only decode samplers used by a linked program. The same PNG can serve
  // different buffer names at different stages without replacing the buffer.
  async function loadImages(pass,pack,paths,images,report) {
    const stage=pass.name.match(/^(gbuffers|prepare|deferred|composite|shadow)/)?.[1];
    for (const u of pass.uniforms) {
      if (u.type!==gl.SAMPLER_2D) continue;
      const slot=colorIndex(u.name);
      const key='texture.'+stage+'.';
      let path=paths.get(key+u.name) ?? (Number.isInteger(slot)?
        paths.get(key+'colortex'+slot) ?? paths.get(key+[...aliases.keys()][slot]):undefined)
        ?? paths.get('customTexture.'+u.name) ?? (u.name==='noisetex'?paths.get('texture.noise'):undefined);
      // Some packs include the PNG but omit the properties binding.
      if (!path && /(?:Tex|Texture)$/.test(u.name)) {
        const candidate='textures/'+u.name.replace(/(?:Tex|Texture)$/,'')+'.png';
        if (pack.entries.has(candidate)) {
          path=candidate;
          report.push('按文件名匹配 '+u.name+' ← '+path);
        }
      }
      if (!path) continue;
      if (!images.has(path)) {
        if (images.size>=16) continue;
        images.set(path,null);
        try {
          const bytes=await pack.read(path);
          if (!bytes || bytes.length<33) throw Error('没有可用的 PNG');
          const header=new DataView(bytes.buffer,bytes.byteOffset,bytes.byteLength);
          const width=header.getUint32(16),height=header.getUint32(20);
          const pixels=[...images.values()].reduce((sum,img)=>sum+(img?.pixels||0),0);
          if (header.getUint32(0)!==0x89504e47 || header.getUint32(4)!==0x0d0a1a0a ||
              header.getUint32(12)!==0x49484452 || !width || !height || Math.max(width,height)>4096 ||
              width*height+pixels>8388608) throw Error('无效或过大的 PNG');
          const meta=await pack.read(path+'.mcmeta');
          const opts=meta?JSON.parse(meta)?.texture:null;
          const bitmap=await createImageBitmap(new Blob([bytes],{type:'image/png'}),{premultiplyAlpha:'none',colorSpaceConversion:'none'});
          images.set(path,{bitmap,pixels:width*height,repeat:!opts?.clamp,linear:opts?.blur!==false});
        } catch(e) { report.push('纹理不可用 '+path+' · '+e.message); }
      }
      if (images.get(path)) {
        u.image=path;
        report.push('原包纹理 '+pass.name+'.'+u.name+' ← '+path);
      }
    }
  }

  async function load(file,settings=new Map(),path,retry='') {
    clear();
    selected={file,settings};
    const dimension=environment.value;
    const token=epoch,passes=[],report=[],images=new Map(),paths=new Map();
    off.disabled=false;
    status.textContent='正在检查 '+file.name;
    try {
      const pack=await readShaderPack(file,dimension);
      if (token!==epoch) return;
      report.push('维度目录 '+pack.world+' · '+[...pack.programs.values()].filter(s=>s.startsWith(pack.world+'/')).length+' 个专用程序');
      const names=[...pack.programs.keys()],custom=packUniforms(pack.props);
      const prepare=names.filter(n=>/^prepare\d*$/.test(n)).sort((a,b)=>a.localeCompare(b,'en',{numeric:true})).slice(0,4);
      const deferred=names.filter(n=>/^deferred\d*$/.test(n)).sort((a,b)=>a.localeCompare(b,'en',{numeric:true})).slice(0,6);
      const terrain=names.includes('gbuffers_terrain')?'gbuffers_terrain':'gbuffers_textured';
      const post=names.filter(n=>/^composite\d*$/.test(n)).sort((a,b)=>a.localeCompare(b,'en',{numeric:true}));
      const candidates=[...(dimension==='overworld'?['shadow']:[]),...prepare,terrain,'gbuffers_skybasic',...deferred,...(world.hasWater?['gbuffers_water']:[]),...post.slice(-10),'final'].filter(n=>pack.programs.has(n));
      if (pack.required) report.push('原包要求 '+pack.required);
      if ([...pack.entries.keys()].some(k=>k.endsWith('.csh'))) report.push('计算着色器未运行');
      let geometry=null,water=null,missingToneMap=false;
      const materials=packMaterials(await pack.read('block.properties'),context.model.states);
      const sources=new Map();
      // Menu-only settings can live in modules not included by the active passes.
      const menu=[];
      for (const key of pack.entries.keys()) {
        if (token!==epoch) return;
        if (/\.(?:glsl|vsh|fsh|inc|options)$/i.test(key)) {
          const src=await pack.read(key);
          for (const line of src.split('\n')) if (/^\s*(?:\/\/\s*)?(?:#\s*define|const\s+)/.test(line)) menu.push(line);
        }
      }
      sources.set('menu',menu.join('\n'));
      const effective=renderSettings(settings);
      if (retry) {
        effective.set('TAA','false');
        effective.set('TAA_DEFINE','0');
        report.push('TAA 自动回退 · '+retry);
      }
      const configure=(source,opts)=>{
        const result=applyPackOptions(source,effective,opts);
        return retry?result.replace(/^[ \t]*#\s*define[ \t]+TAA\b.*$/gm,''):result;
      };
      for (const id of unsupportedPackOptions) {
        if (settings.has(id) && settings.get(id)!==effective.get(id))
          report.push('保留设置但未启用 '+id+' · 当前渲染环境不支持');
      }
      const disabled=disabledPackPrograms(pack.props,findPackOptions(pack,sources).options,effective,pack.world,paths);
      for (const name of candidates) {
        if (disabled.has(name)) {report.push('按配置关闭 '+name);continue;}
        if (token!==epoch) return;
        const stem=pack.programs.get(name);
        let pass,usesToneMap=false;
        try {
          const v=await pack.expand(stem+'.vsh'), f=await pack.expand(stem+'.fsh');
          if (token!==epoch) return;
          sources.set(name,v+'\n'+f);
          usesToneMap=/\b\w*tonemap\w*\s*\(/i.test(f);
          const opts=findPackOptions(pack,new Map([[name,sources.get(name)]])).options;
          const liquid=name==='gbuffers_water';
          const fragment=configure(f,opts),vertex=configure(v,opts);
          const pair=packPair(vertex,fragment,name===terrain||liquid||name==='shadow'?VS:null,Math.min(gl.getParameter(gl.MAX_DRAW_BUFFERS),gl.getParameter(gl.MAX_COLOR_ATTACHMENTS)));
          pass=compile(pair,name);
          if (name==='shadow') {
            if (pass.uniforms.some(u=>/^shadow(?:tex|color)/.test(u.name))) throw Error('阴影阶段需要读取自身输出');
            pass.animated=pass.uniforms.some(u=>u.name==='frameTimeCounter');
            pass.loc={shadow:true,blockMode:gl.getUniformLocation(pass.id,'uBlockMode'),spin:gl.getUniformLocation(pass.id,'uSpin')};
          }
          pass.temporal=/\b(?:\w*TAA\b|temporalAA|temporalAntiAliasing)\s*\(/i.test(fragment.replace(/\/\*[\s\S]*?\*\/|\/\/[^\n]*/g,''));
          pass.jitter=/\b\w*jitter\w*\s*\(/i.test(vertex) && pass.uniforms.some(u=>/^(?:framemod\d+|taaOffset)$/i.test(u.name));
          await loadImages(pass,pack,paths,images,report);
          if (name==='final') pass.dest=[0];
          pass.toneMap=usesToneMap;
          pass.buffers=packBuffers(fragment,colorIndex);
          const missing=checkBindings(pass,name===terrain,custom);
          if (missing) throw Error('缺少输入 '+missing);
          if (liquid) {
            if (pass.dest[0]!== (geometry?.dest[0]??0)) throw Error('主颜色目标不一致');
            if (pass.uniforms.some(u=>pass.dest.slice(1).includes(colorIndex(u.name)))) throw Error('辅助纹理读写冲突');
            water=pass;
          }
          if (name===terrain) geometry=pass;
          passes.push(pass);
          report.push('运行 '+name+' · 输出 '+pass.dest.join(', '));
        } catch (e) {
          if (name.startsWith('composite') && usesToneMap) missingToneMap=true;
          if (pass) gl.deleteProgram(pass.id);
          report.push('跳过 '+name+' · '+e.message);
        }
        await new Promise(resolve=>setTimeout(resolve,0));
      }
      if (token!==epoch) return;
      const skipped=names.filter(n=>!candidates.includes(n));
      if (skipped.length) report.push('未接入 '+skipped.join(', '));
      // A failed tone mapper can leave the bloom pyramid in the final color slot.
      // Keep scene color for final instead of presenting that auxiliary buffer.
      if (missingToneMap && !passes.some(p=>p.name.startsWith('composite') && p.toneMap)) {
        for (let i=passes.length-1;i>=0;i--) if (passes[i].name.startsWith('composite')) {
          const [p]=passes.splice(i,1);
          gl.deleteProgram(p.id);
          report[report.findIndex(line=>line.startsWith('运行 '+p.name+' ·'))]='跳过 '+p.name+' · 色调映射不可用';
        }
      }
      const config=findPackOptions(pack,sources);
      if (!passes.length) throw Error('没有可运行的渲染阶段');
      const sky=passes.find(p=>p.name==='gbuffers_skybasic');
      const initial=passes.filter(p=>prepare.includes(p.name));
      const middle=passes.filter(p=>deferred.includes(p.name));
      const shadow=passes.find(p=>p.name==='shadow');
      const stages=passes.filter(p=>p!==shadow && p!==geometry && p!==water && p!==sky && !middle.includes(p) && !initial.includes(p));
      const primary=geometry?.dest[0]??0;
      if (!geometry && stages.length>1 && stages.some(p=>p.toneMap)) stages.unshift(linearize);
      const plan=bufferPlan(passes.filter(p=>p!==shadow),[...initial,...middle,...stages],primary,halfFloat);
      const temporal=temporalResolve(stages,plan.history,colorIndex);
      if (!retry && !temporal && (geometry?.jitter || water?.jitter) &&
          [...sources.values()].some(src=>/^[ \t]*#\s*define[ \t]+TAA\b/m.test(src))) {
        return load(file,settings,path,report.find(line=>/^跳过 composite/.test(line))||'缺少可用的历史帧合成阶段');
      }
      if (temporal) report.push('原包 TAA · '+temporal.name+' · 历史颜色 colortex'+temporal.slot);
      packOptionsUI(panel,config,settings,passes.map(p=>p.name),pack.labels,(next,at)=>load(file,next,at),path);
      report.push('颜色缓冲 · '+(plan.wide.size?'RGBA16F '+[...plan.wide].join(', '):halfFloat?'RGBA8':'设备不支持浮点输出，使用 RGBA8'));
      if (plan.mipped.size) report.push('按需生成多级纹理 · '+[...plan.mipped].join(', '));
      const needsShadow=passes.some(p=>p.uniforms.some(u=>/^shadow(?:tex|color)[01]$/.test(u.name)));
      const nativeShadow=needsShadow?shadow:null;
      if (geometry && gl.getAttribLocation(geometry.id,'maEmission')!==-1)
        report.push('逐状态发光等级 · '+emission.filter(value=>value>0).length+' 种发光状态 · '+(dimension==='overworld'?'天空光按遮光面和透光等级传播':'无天空光'));
      if (passes.some(pass=>pass.uniforms.some(u=>u.name==='lightmap' && !u.image)))
        report.push('模拟 16×16 光照贴图 · 方块光与天空光随环境合成');
      if (nativeShadow) report.push('原包阴影 · 不透明与透明深度分离 · '+shadow.dest.map(i=>'shadowcolor'+i).join(', '));
      const shaderText=needsShadow?[...sources.values()].join('\n'):'';
      const range=Number(settings.get('shadowDistance')??shaderText.match(/\bshadowDistance\s*=\s*(\d+\.?\d*)/)?.[1]??192);
      const warp=/shadowMapBias\s*=\s*1\.0\s*-\s*25\.6/.test(shaderText)?Math.min(.94,Math.max(0,1-25.6/range)):
        /\bSHADOW_DIST\b/.test(shaderText)?.8:0;
      active={dimension,images,initial,needsShadow,shadow:nativeShadow,warp,passes,geometry,water,materials,sky,custom,primary,plan,temporal,middle,shadows:pack.programs.has('shadow'),post:stages,config,settings};
      frame=0;
      status.textContent=file.name+' · '+(geometry?'原包地形':sky?'原包天空':'后处理')+' · '+passes.map(p=>p.name).join(' → ');
    } catch (e) {
      if (token!==epoch) return;
      off.disabled=false;
      status.textContent='使用默认渲染 · '+e.message;
    } finally {
      if (active?.passes!==passes) {
        for (const p of passes) gl.deleteProgram(p.id);
        for (const img of images.values()) img?.bitmap.close();
      }
    }
    if (world.hasWater) report.push(active?.water?'原包水面 · 材质编号 '+active.materials.water+'，使用不透明场景的颜色和深度。':'水面使用预览器近似。');
    report.push('实验模式 · 晴天、满月。按包声明保留历史颜色。光源位置、环境和缺失的材质输入使用近似值。');
    details.hidden=!report.length;
    details.querySelector('pre').textContent=report.join('\n');
    draw();
  }

  const aliases=new Map([['gcolor',0],['gdepth',1],['gnormal',2],['composite',3],['gaux1',4],['gaux2',5],['gaux3',6],['gaux4',7]]);
  const colorIndex=name=>aliases.get(name) ?? Number(name.match(/^colortex(\d+)$/)?.[1]);
  const known=new Set('inJungle lightningFlashOptifine thunderFactor eyeBrightness lightningBoltPosition inRainy inPaleGarden frameTimeSmooth maDaylight fovYInverse uWarp atlasSize relativeEyePosition moonPosition shadowLightPosition blindness darknessLightFactor heldItemId heldItemId2 heldBlockLightValue heldBlockLightValue2 tex shadowModelView shadowProjection shadowcolor0 shadowcolor1 shadowtex0 shadowtex1 maFog maFogColor maCameraView maProjection maEye taaOffset shadowFade gbufferPreviousModelView gbufferPreviousProjection worldTimeSmooth skyColor maxBlindnessDarkness inDry inSnowy renderStage moonPhase uWater uVP uBlockMode uSpin uCutLayer uCut uAlpha maScale maSkyScale maView maLights maHeights maAtlas lightmap gaux3 depthtex0 depthtex1 depthtex2 noisetex viewWidth viewHeight aspectRatio near far frameTimeCounter frameTime frameCounter pixelSizeX pixelSizeY worldTime sunAngle rainStrength wetness worldDay eyeAltitude inVanillaEnd worldAgeSmooth nightVision rainFactor cloudHeight fogColor cameraPosition previousCameraPosition inBasaltDeltas inCrimsonForest inNetherWastes inSoulValley inWarpedForest darknessFactor gbufferModelView gbufferModelViewInverse gbufferProjectionInverse eyeBrightnessM gbufferProjection sunPosition isDesert isMesa isCold isSwamp isMushroom isSavanna isJungle timeAngle timeBrightness blindFactor eyeBrightnessSmooth isEyeInWater screenBrightness'.split(' '));
  known.add('maVertexTint');
  known.add('entityColor');
  for (const name of ['gtexture','alphaTestRef','playerMood','time','cloudScale','cloudSpeed']) known.add(name);
  known.add('maAirScale');
  known.add('endFlashIntensity');
  known.add('endFlashPosition');
  for (const name of ['shadowProjectionInverse','shadowModelViewInverse','entityId','blockEntityId']) known.add(name);
  function checkBindings(pass,terrain,custom) {
    const missing=pass.uniforms.filter(u=>!u.image && !known.has(u.name) && !custom.has(u.name) && !Number.isInteger(colorIndex(u.name))).map(u=>u.name);
    if (pass.uniforms.some(u=>u.type===gl.SAMPLER_2D && !['maAtlas','maHeights'].includes(u.name)) &&
        pass.uniforms.filter(u=>u.type===gl.SAMPLER_2D).length+8>gl.getParameter(gl.MAX_COMBINED_TEXTURE_IMAGE_UNITS))
      missing.push('纹理单元不足');
    if (terrain && pass.uniforms.some(u=>!u.image && (pass.dest.includes(colorIndex(u.name)) || u.name.startsWith('depthtex'))))
      missing.push('材质读写同一缓冲区');
    return missing.join(', ');
  }
  const present=compile(packPair('varying vec2 uv;void main(){gl_Position=ftransform();uv=gl_MultiTexCoord0.xy;}',
    'varying vec2 uv;uniform sampler2D colortex0;void main(){gl_FragColor=vec4(texture2D(colortex0,uv).rgb,1.);}',null),'present');
  // Preview colors are already display-referred. A pack that applies its own
  // tone mapping expects a linear input, otherwise the scene is gamma-corrected twice.
  const linearize=compile(packPair('varying vec2 uv;void main(){gl_Position=ftransform();uv=gl_MultiTexCoord0.xy;}',
    'varying vec2 uv;uniform sampler2D colortex0;void main(){vec3 v=texture2D(colortex0,uv).rgb;gl_FragColor=vec4(pow(v,vec3(2.2)),1.);}',null),'linearize');
  linearize.dest=[0];
  function release() {
    if (!targets) return;
    gl.bindFramebuffer(gl.FRAMEBUFFER,null);
    gl.deleteFramebuffer(targets.fbo);
    if(targets.copyFbo) gl.deleteFramebuffer(targets.copyFbo);
    if(targets.compare) gl.deleteSampler(targets.compare);
    if(targets.trilinear) gl.deleteSampler(targets.trilinear);
    if(targets.sunFbo) gl.deleteFramebuffer(targets.sunFbo);
    if(targets.opaqueSunFbo) gl.deleteFramebuffer(targets.opaqueSunFbo);
    for (const tex of targets.all) gl.deleteTexture(tex);
    targets=null;
  }
  function allocate(w,h) {
    release();
    const all=[],fbo=gl.createFramebuffer();
    targets={w,h,all,fbo,verify:true};
    gl.activeTexture(gl.TEXTURE4);
    function texture(width=w,height=h,depth=false,pixels=null,repeat=false,wide=false) {
      const tex=gl.createTexture(),t=gl.TEXTURE_2D;
      all.push(tex);
      gl.bindTexture(t,tex);
      gl.texImage2D(t,0,depth?gl.DEPTH_COMPONENT24:wide?gl.RGBA16F:gl.RGBA8,width,height,0,depth?gl.DEPTH_COMPONENT:gl.RGBA,
                    depth?gl.UNSIGNED_INT:wide?gl.HALF_FLOAT:gl.UNSIGNED_BYTE,pixels);
      for (const key of [gl.TEXTURE_MIN_FILTER,gl.TEXTURE_MAG_FILTER]) gl.texParameteri(t,key,depth?gl.NEAREST:gl.LINEAR);
      for (const key of [gl.TEXTURE_WRAP_S,gl.TEXTURE_WRAP_T]) gl.texParameteri(t,key,repeat?gl.REPEAT:gl.CLAMP_TO_EDGE);
      return tex;
    }
    let seed=47;
    const noise=Uint8Array.from({length:128*128*4},()=>{seed=Math.imul(1664525,seed)+1013904223|0;return seed>>>24;});
    if (active.geometry || active.water || active.shadow) {
      const field=active.dimension==='overworld'
        ? (skylight??=packSkyLight(context.model,context.cubes,gl.getParameter(gl.MAX_3D_TEXTURE_SIZE)))
        : noSky;
      targets.skyField=field;
      const t=gl.TEXTURE_3D;
      targets.daylight=gl.createTexture();
      targets.all.push(targets.daylight);
      gl.bindTexture(t,targets.daylight);
      for(const k of [gl.TEXTURE_MIN_FILTER,gl.TEXTURE_MAG_FILTER]) gl.texParameteri(t,k,gl.LINEAR);
      for(const k of [gl.TEXTURE_WRAP_S,gl.TEXTURE_WRAP_T,gl.TEXTURE_WRAP_R]) gl.texParameteri(t,k,gl.CLAMP_TO_EDGE);
      gl.pixelStorei(gl.UNPACK_ALIGNMENT,1);
      gl.texImage3D(t,0,gl.R8,field.width,field.depth,field.height,0,gl.RED,gl.UNSIGNED_BYTE,field.levels);
      gl.pixelStorei(gl.UNPACK_ALIGNMENT,4);
      targets.uSkyScale=field.scale;
    }
    targets.noise=texture(128,128,false,noise,true);
    if (active.passes.some(pass=>pass.uniforms.some(u=>u.name==='lightmap' && !u.image)))
      targets.lightmap=texture(16,16);
    targets.images=new Map();
    for (const [path,img] of active.images) if (img) {
      const {bitmap,repeat,linear}=img;
      targets.images.set(path,texture(bitmap.width,bitmap.height,false,bitmap,repeat));
      if (!linear) for (const key of [gl.TEXTURE_MIN_FILTER,gl.TEXTURE_MAG_FILTER])
        gl.texParameteri(gl.TEXTURE_2D,key,gl.NEAREST);
    }
    targets.zero=texture(1,1,false,new Uint8Array(4));
    if (active.needsShadow) {
      targets.compare=gl.createSampler();
      gl.samplerParameteri(targets.compare,gl.TEXTURE_COMPARE_MODE,gl.COMPARE_REF_TO_TEXTURE);
      gl.samplerParameteri(targets.compare,gl.TEXTURE_COMPARE_FUNC,gl.LEQUAL);
      gl.samplerParameteri(targets.compare,gl.TEXTURE_MIN_FILTER,gl.LINEAR);
      gl.samplerParameteri(targets.compare,gl.TEXTURE_MAG_FILTER,gl.LINEAR);
      for (const axis of [gl.TEXTURE_WRAP_S,gl.TEXTURE_WRAP_T]) gl.samplerParameteri(targets.compare,axis,gl.CLAMP_TO_EDGE);
      targets.emptyDepth=texture(1,1,true,new Uint32Array([0xffffffff]));
    }
    targets.white=texture(1,1,false,new Uint8Array([255,255,255,255]));
    if (active.sky) targets.sky=texture();
    const {slots,wide,scratch,mipped}=active.plan;
    const color=high=>texture(w,h,false,null,false,high);
    if (world.hasWater) targets.behind=color(wide.has(active.primary));
    if (active.water) {
      targets.opaqueDepth=texture(w,h,true);
      targets.copyFbo=gl.createFramebuffer();
      gl.bindFramebuffer(gl.FRAMEBUFFER,targets.copyFbo);
      gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.COLOR_ATTACHMENT0,gl.TEXTURE_2D,targets.behind,0);
      gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.DEPTH_ATTACHMENT,gl.TEXTURE_2D,targets.opaqueDepth,0);
      if(gl.checkFramebufferStatus(gl.FRAMEBUFFER)!==gl.FRAMEBUFFER_COMPLETE) throw Error('水面深度缓冲区不可用');
    }
    targets.depth=texture(w,h,true);
    targets.count=Math.max(...active.passes.map(p=>p.dest.length));
    targets.colors=[];
    for (const i of slots) targets.colors[i]=color(wide.has(i));
    targets.spare=scratch.map((length,i)=>Array.from({length},()=>color(i===1)));
    targets.filtered=new Set();
    if (mipped.size) {
      const sampler=targets.trilinear=gl.createSampler();
      gl.samplerParameteri(sampler,gl.TEXTURE_MIN_FILTER,gl.LINEAR_MIPMAP_LINEAR);
      gl.samplerParameteri(sampler,gl.TEXTURE_MAG_FILTER,gl.LINEAR);
      for (const axis of [gl.TEXTURE_WRAP_S,gl.TEXTURE_WRAP_T]) gl.samplerParameteri(sampler,axis,gl.CLAMP_TO_EDGE);
    }
    gl.bindTexture(gl.TEXTURE_2D,null);
    gl.activeTexture(gl.TEXTURE0);
  }
  function attach(colors,depth) {
    gl.bindFramebuffer(gl.FRAMEBUFFER,targets.fbo);
    for (let i=0;i<targets.count;i++)
      gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.COLOR_ATTACHMENT0+i,gl.TEXTURE_2D,colors[i]||null,0);
    gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.DEPTH_ATTACHMENT,gl.TEXTURE_2D,depth,0);
    gl.drawBuffers(colors.map((_,i)=>gl.COLOR_ATTACHMENT0+i));
    if (gl.checkFramebufferStatus(gl.FRAMEBUFFER)!==gl.FRAMEBUFFER_COMPLETE) throw Error('设备无法创建光影缓冲区');
  }
  function bind(pass,lightVP=null,translucent=false) {
    const {w,h,colors,depth,noise,white}=targets;
    gl.useProgram(pass.id);
    let unit=8;
    const time=(scene.minutes+1080)%1440/1440;
    const angle=time*2*Math.PI, daylight=Math.max(0,Math.sin(angle));
    const previous=targets.previous||{eye:scene.cam.eye,view:scene.view,proj:scene.proj};
    const values={renderStage:1,fovYInverse:.5/Math.atan(1/scene.proj[5]),shadowFade:Math.min(1,Math.abs(Math.sin(angle))*12),moonPhase:0,timeAngle:time,timeBrightness:daylight,viewWidth:w,viewHeight:h,pixelSizeX:1/w,pixelSizeY:1/h,aspectRatio:w/h,
      near:.1,far:maxDim*12,maAirScale:scene.airScale,frameTimeCounter:seconds,frameTimeSmooth:1/60,frameTime:1/60,frameCounter:frame,
      worldTimeSmooth:time*24000,worldTime:Math.floor((scene.minutes+1080)%1440/1440*24000),sunAngle:(scene.minutes+1080)%1440/1440,
      worldDay:0,worldAgeSmooth:seconds,eyeAltitude:scene.cam.eye[1],cloudHeight:scene.cloudHeight,rainStrength:0,wetness:0,isEyeInWater:scene.medium||0,screenBrightness:1,uCutLayer:scene.cutLayer,uCut:scene.cut,uAlpha:scene.alpha};
    const nether=active.dimension==='the_nether',end=active.dimension==='the_end';
    values.inNetherWastes=Number(nether);
    values.inVanillaEnd=Number(end);
    values.biome=nether?8:end?9:1;
    // A structure snapshot contains no live sky flash event.
    values.endFlashIntensity=0;
    values.entityId=values.blockEntityId=-1;
    values.alphaTestRef=.1;
    values.playerMood=0;
    if(!active.custom.has('time')) values.time=seconds;
    if(!active.custom.has('cloudScale')) values.cloudScale=.3;
    if(!active.custom.has('cloudSpeed')) values.cloudSpeed=.005;
    if (lightVP) {
      values.uAlpha=1;
      values.renderStage=translucent?12:8;
    }
    const eyeLight=scene.eyeLight||[0,240];
    values['eyeBrightness.x']=eyeLight[0];
    values['eyeBrightness.y']=eyeLight[1];
    if (!active.custom.has('eyeBrightnessM')) values.eyeBrightnessM=eyeLight[1]/240;
    if (pass===active.water) values.renderStage=12;
    const computed=active.custom.frame(values);
    for (const {name,type,at,image} of pass.uniforms) {
      if (name==='uVP') gl.uniformMatrix4fv(at,false,lightVP||scene.vp);
      else if (name==='entityColor') gl.uniform4f(at,0,0,0,0);
      else if (lightVP && name==='maCameraView') gl.uniformMatrix4fv(at,false,targets.shadowView);
      else if (lightVP && name==='maProjection') gl.uniformMatrix4fv(at,false,targets.shadowProj);
      else if (name==='shadowModelViewInverse') gl.uniformMatrix4fv(at,false,inverseLightView(targets.shadowView||scene.view));
      else if (name==='shadowProjectionInverse') gl.uniformMatrix4fv(at,false,inverseLightProjection(targets.shadowProj||scene.proj));
      else if (name==='gbufferProjection'||name==='maProjection'||name==='gbufferPreviousProjection')
        gl.uniformMatrix4fv(at,false,name==='gbufferPreviousProjection'?previous.proj:scene.proj);
      else if (name==='maFog') gl.uniform4f(at,maxDim*3,maxDim*12,0,1/(maxDim*9));
      else if (name==='taaOffset') gl.uniform2f(at,0,0);
      else if (name==='endFlashPosition') gl.uniform3f(at,0,1,0);
      else if (name==='shadowProjection') gl.uniformMatrix4fv(at,false,targets.shadowProj||scene.proj);
      else if (name==='shadowModelView') gl.uniformMatrix4fv(at,false,targets.shadowView||scene.view);
      else if (name==='atlasSize') {
        if (type===gl.FLOAT_VEC2) gl.uniform2f(at,context.atlas.w,context.atlas.h);
        else gl.uniform2i(at,context.atlas.w,context.atlas.h);
      }
      else if (name==='sunPosition'||name==='moonPosition'||name==='shadowLightPosition') {
        const tilt=packSunTilt(active),m=scene.view,x=Math.cos(angle)*100;
        const y=Math.sin(angle)*Math.cos(tilt)*100,z=Math.sin(angle)*Math.sin(tilt)*100;
        const side=name==='moonPosition'||name==='shadowLightPosition'&&Math.sin(angle)<0?-1:1;
        gl.uniform3f(at,(m[0]*x+m[4]*y+m[8]*z)*side,(m[1]*x+m[5]*y+m[9]*z)*side,(m[2]*x+m[6]*y+m[10]*z)*side);
      } else if (name==='eyeBrightnessSmooth'||name==='eyeBrightness') gl.uniform2i(at,...eyeLight);
      else if (name==='gbufferModelViewInverse') {
        const v=scene.view;
        gl.uniformMatrix4fv(at,false,[v[0],v[4],v[8],0,v[1],v[5],v[9],0,v[2],v[6],v[10],0,0,0,0,1]);
      }
      else if (name==='gbufferModelView'||name==='maCameraView'||name==='gbufferPreviousModelView') {
        const v=name==='gbufferPreviousModelView'?previous.view:scene.view;
        gl.uniformMatrix4fv(at,false,[...v.subarray(0,12),0,0,0,1]);
      }
      else if (name==='gbufferProjectionInverse') {
        const m=scene.proj;
        gl.uniformMatrix4fv(at,false,[1/m[0],0,0,0,0,1/m[5],0,0,0,0,0,1/m[14],0,0,-1,m[10]/m[14]]);
      } else if (name==='cameraPosition' || name==='maEye') gl.uniform3fv(at,scene.cam.eye);
      else if (name==='previousCameraPosition') gl.uniform3fv(at,previous.eye);
      else if (name==='maVertexTint') gl.uniform3fv(at,pass===active.water?context.model.packWaterTint:[1,1,1]);
      else if (name==='skyColor'||name==='fogColor'||name==='maFogColor')
        gl.uniform3fv(at,nether?[.36,.108,.062]:end?[.059,.045,.08]:name==='skyColor'?[.48,.69,.95]:[.55,.65,.78]);
      else if (name==='maView') {
        const v=scene.view;
        gl.uniformMatrix3fv(at,false,[v[0],v[1],v[2],v[4],v[5],v[6],v[8],v[9],v[10]]);
      } else if (name==='maScale' || name==='maSkyScale') {
        const key=name==='maScale'?'uLightScale':'uSkyScale';
        if (!targets[key]) targets[key]=gl.getUniform(program,gl.getUniformLocation(program,key));
        gl.uniform1f(at,targets[key]);
      } else if (name==='maAtlas'||name==='tex'||(name==='gtexture' && !image)) gl.uniform1i(at,0);
      else if (name==='maDaylight') gl.uniform1i(at,4);
      else if (name==='maLights') gl.uniform1i(at,3);
      else if (name==='maHeights') gl.uniform1i(at,1);
      else if (type===gl.SAMPLER_2D||type===gl.SAMPLER_2D_SHADOW) {
        const slot=colorIndex(name);
        const ready=targets.ready.has(slot) || (targets.previous && active.plan.history.has(slot) && targets.history.has(slot));
        const tex=image?targets.images.get(image):name.startsWith('shadowtex')?
          (scene.enabled && ((name==='shadowtex1' && targets.opaqueShadow)||targets.shadow) || targets.emptyDepth):
          name.startsWith('shadowcolor')?(scene.enabled && targets.shadowColors?.[Number(name.slice(11))]||white):name.startsWith('depthtex')?
            (targets.copied && (pass===active.water || name!=='depthtex0') ? targets.opaqueDepth : depth):
          name==='noisetex'?noise:name==='lightmap'?targets.lightmap:
          pass===active.water && (slot===active.primary || (!ready && pass.dest.includes(slot))) ? targets.behind :
          ready ? colors[slot] : pass===present || pass.name==='final' || (pass.dest.includes(slot) && !active.plan.history.has(slot)) ? colors[active.primary] :
          name==='gaux3'?white:targets.zero;
        gl.activeTexture(gl.TEXTURE0+unit);
        gl.bindTexture(gl.TEXTURE_2D,tex);
        const mip=ready && tex===colors[slot] && pass.buffers?.mips.has(slot);
        if (mip && !targets.filtered.has(slot)) {
          gl.generateMipmap(gl.TEXTURE_2D);
          targets.filtered.add(slot);
        }
        gl.bindSampler(unit,type===gl.SAMPLER_2D_SHADOW?targets.compare:mip?targets.trilinear:null);
        gl.uniform1i(at,unit++);
      } else if (Object.hasOwn(values,name) || active.custom.has(name)) {
        const v=computed(name);
        if (type===gl.FLOAT) gl.uniform1f(at,v);
        else gl.uniform1i(at,v);
      }

    }
    gl.activeTexture(gl.TEXTURE0);
  }
  function clearAuxiliary(pass,i) {
    const slot=pass.dest[i];
    if (targets.previous && active.plan.history.has(slot) && targets.history.has(slot)) return;
    gl.clearBufferfv(gl.COLOR,i,[0,0,0,0]);
  }
  function runStages(stages) {
    const {colors,spare}=targets;
    gl.disable(gl.BLEND);
    gl.disable(gl.DEPTH_TEST);
    for (const pass of stages) {
      const outputs=pass.dest.map(slot=>spare[+active.plan.wide.has(slot)].pop());
      attach(outputs,null);
      bind(pass);
      gl.drawArrays(gl.TRIANGLES,0,3);
      if (targets.verify) {const error=gl.getError();if(error) throw Error(pass.name+' GL '+error);}
      pass.dest.forEach((slot,i)=>{
        spare[+active.plan.wide.has(slot)].push(colors[slot]);
        colors[slot]=outputs[i];
        targets.filtered.delete(slot);
        targets.ready.add(slot);
      });
    }
  }
  function fail(e) {
    clear();
    status.textContent='已恢复默认渲染 · '+e.message;
    gl.useProgram(program);
    gl.activeTexture(gl.TEXTURE0);
    requestAnimationFrame(draw);
  }
  const waterTiles=[];
  return {
    tick(t) {
      if (active && motion?.dataset.paused!=='true' && !document.hidden) {
        seconds+=Math.min(.1,(t-lastT)/1000);
        draw();
      }
      lastT=t;
    },
    world(info,drawShadow) {
      scene=info;
      // An orbit camera can sit far above the normal cloud deck. Keep the whole
      // model below it unless the pack user chose a particular layer altitude.
      scene.cloudHeight=192;
      if (active && info.mode==='orbit' && !active.settings.has('CLOUD_ALT1') &&
          !active.settings.has('CLOUD_ALT2') && !active.settings.has('CLOUD_UNBOUND_LAYER2_ALTITUDE')) {
        scene.cloudHeight=Math.max(192,Math.ceil(info.cam.eye[1])+64,context.size[1]+64);
      }
      scene.airScale=1;
      if (active && info.mode==='orbit' && !active.settings.has('ATM_FOG_DISTANCE') && !active.settings.has('ATM_FOG_MULT')
          && !active.settings.has('FOG_DENSITY') && !active.settings.has('FOG_DISTANCE')) {
        const {eye,at}=info.cam;
        const distance=Math.hypot(eye[0]-at[0],eye[1]-at[1],eye[2]-at[2]);
        scene.airScale=160/Math.max(160,distance);
      }
      if (active) {
        const [x,y,z]=info.cam.eye;
        const sample=(field,outside)=>{
          if (!field) return outside;
          const ix=Math.floor(x/field.scale)+1,iy=Math.floor(y/field.scale)+1,iz=Math.floor(z/field.scale)+1;
          if(ix<0||iy<0||iz<0||ix>=field.width||iy>=field.height||iz>=field.depth)return outside;
          return Math.round(field.levels[(iy*field.depth+iz)*field.width+ix]*240/255);
        };
        scene.eyeLight=[sample(context.model.packLights,0),active.dimension==='overworld'?sample(targets.skyField,240):0];
        const [w,h,d]=context.size,cell=(Math.floor(y)*d+Math.floor(z))*w+Math.floor(x);
        if (x>=0&&y>=0&&z>=0&&x<w&&y<Math.min(h,info.cutLayer)&&z<d) {
          for (const f of context.model.packFluids?.fields||[]) {
            if (f.cells.has(cell) && (f.cells.has(cell+f.layer) || y%1<f.amount(cell)/9)) scene.medium=f.name==='water'?1:2;
          }
        }
      }
      try {
        if (targets && !packHistoryValid(targets.previous,info)) targets.previous=null;
        const minute=Math.floor(info.minutes);
        if (targets?.lightmap && targets.lightMinute!==minute) {
          gl.activeTexture(gl.TEXTURE4);
          gl.bindTexture(gl.TEXTURE_2D,targets.lightmap);
          gl.texSubImage2D(gl.TEXTURE_2D,0,0,0,16,16,gl.RGBA,gl.UNSIGNED_BYTE,packLightmap(active.dimension,minute));
          gl.bindTexture(gl.TEXTURE_2D,null);
          gl.activeTexture(gl.TEXTURE0);
          targets.lightMinute=minute;
        }
        if (active?.initial.length && info.enabled) {
          runStages(active.initial);
          gl.enable(gl.DEPTH_TEST);
          gl.useProgram(program);
          attach((active.geometry?.dest||[0]).map(i=>targets.colors[i]),targets.depth);
          gl.drawBuffers([gl.COLOR_ATTACHMENT0]);
        }
        if (active?.sky && info.enabled) {
          attach([targets.sky],null);
          gl.disable(gl.DEPTH_TEST);
          gl.clear(gl.COLOR_BUFFER_BIT);
          bind(active.sky);
          gl.drawArrays(gl.TRIANGLES,0,3);
          gl.enable(gl.DEPTH_TEST);
          gl.useProgram(program);
          attach((active.geometry?.dest||[0]).map(i=>targets.colors[i]),targets.depth);
          gl.drawBuffers([gl.COLOR_ATTACHMENT0]);
        }
        const project=(vp,translucent)=>{
          const pass=active.shadow;
          if (pass) bind(pass,vp,translucent);
          drawShadow(vp,translucent,pass?.loc);
        };
        try {
          world.render(active,targets,info,seconds,project);
        } catch (error) {
          if (!active?.shadow || !targets || gl.isContextLost()) throw error;
          // A device may accept the shaders but lack memory for both shadow
          // layers. Drop only those maps and retry with a smaller depth pass.
          active.shadow=null;
          active.shadowFailure=true;
          gl.bindFramebuffer(gl.FRAMEBUFFER,targets.fbo);
          for (const key of ['sunFbo','opaqueSunFbo']) {
            if (targets[key]) gl.deleteFramebuffer(targets[key]);
            targets[key]=null;
          }
          const maps=new Set([targets.shadow,targets.opaqueShadow,...(targets.shadowColors||[])]);
          for (const tex of maps) if (tex) gl.deleteTexture(tex);
          targets.all=targets.all.filter(tex=>!maps.has(tex));
          targets.shadow=targets.opaqueShadow=targets.shadowColors=null;
          gl.getError();
          gl.useProgram(program);
          status.textContent=status.textContent.replace(' · shadow → ',' · ');
          const log=details.querySelector('pre');
          log.textContent=log.textContent.split('\n').filter(line=>!line.startsWith('运行 shadow ·') &&
            !line.startsWith('原包阴影 ·')).concat('阴影回退至单层深度 · '+error.message).join('\n');
          world.render(active,targets,info,seconds,project);
        }
      } catch(e) {
        fail(e);gl.viewport(0,0,gl.drawingBufferWidth,gl.drawingBufferHeight);
        world.render(null,null,info);
      }
    },
    captureWater() {
      if (!targets?.behind || !scene.enabled) return;
      if (active.water) {
        // A water shader must never sample a texture attached to its own draw framebuffer.
        gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER,targets.copyFbo);
        const {w,h}=targets;
        gl.blitFramebuffer(0,0,w,h,0,0,w,h,gl.COLOR_BUFFER_BIT|gl.DEPTH_BUFFER_BIT,gl.NEAREST);
        gl.bindFramebuffer(gl.FRAMEBUFFER,targets.fbo);
        targets.copied=true;
        return;
      }
      gl.activeTexture(gl.TEXTURE7);
      gl.bindTexture(gl.TEXTURE_2D,targets.behind);
      gl.copyTexSubImage2D(gl.TEXTURE_2D,0,0,0,0,0,targets.w,targets.h);
      gl.activeTexture(gl.TEXTURE0);
    },
    queueWater(m) {
      if (!targets?.copied) return false;
      waterTiles.push(m);
      return true;
    },
    material,
    water(on) { if (active && scene.enabled) world.water(on); },
    budget() {
      if (!active) return Infinity;
      const buffers=active.plan.cost+1+(world.hasWater?(active.plan.wide.has(active.primary)?2:1):0)+Number(!!active.water)+Number(!!active.sky);
      return Math.min(4000000,Math.floor(24000000/buffers));
    },
    begin(w,h) {
      waterTiles.length=0;
      if (!active) return;
      try {
        if (targets?.w!==w || targets?.h!==h) allocate(w,h);
        targets.ready=new Set([active.primary]);
        targets.filtered.clear();
        targets.copied=false;
        attach((active.geometry?.dest||[0]).map(i=>targets.colors[i]),targets.depth);
        gl.drawBuffers([gl.COLOR_ATTACHMENT0]);
        frame++;
      } catch (e) { fail(e); }
    },
    terrain(info) {
      if (!active) return;
      scene={...scene,...info};
      const pass=active.geometry;
      if (!pass) return;
      gl.drawBuffers(pass.dest.map((_,i)=>gl.COLOR_ATTACHMENT0+i));
      for (const i of pass.dest) {targets.ready.add(i);targets.filtered.delete(i);}
      for (let i=1;i<pass.dest.length;i++) clearAuxiliary(pass,i);
      bind(pass);
      return {blockMode:gl.getUniformLocation(pass.id,'uBlockMode'),spin:gl.getUniformLocation(pass.id,'uSpin')};
    },
    endTerrain() {
      if (!active) return;
      try {
        if (active.middle.length) {
          runStages(active.middle);
          attach([targets.colors[active.primary]],targets.depth);
          gl.enable(gl.DEPTH_TEST);
        }
        gl.drawBuffers([gl.COLOR_ATTACHMENT0]);
        gl.useProgram(program);
        if (scene.enabled) world.restore(targets);
      } catch(e) {fail(e);}
    },
    finish() {
      if (!active) return;
      try {
        if (waterTiles.length && active.water) {
          const pass=active.water;
          attach(pass.dest.map(i=>targets.colors[i]),targets.depth);
          for (let i=1;i<pass.dest.length;i++) if (!targets.ready.has(pass.dest[i]))
            clearAuxiliary(pass,i);
          bind(pass);
          gl.depthMask(scene.alpha===1);
          material('water');
          for (const m of waterTiles) {
            gl.bindVertexArray(m.vao);
            gl.drawElementsInstanced(gl.TRIANGLES,m.count,m.type,0,1);
          }
          gl.bindVertexArray(null);
          material(-1);
          gl.depthMask(false);
          for (const i of pass.dest) {targets.ready.add(i);targets.filtered.delete(i);}
          if (targets.verify && gl.getError()!==gl.NO_ERROR) throw Error('光影包水面绘制异常');
        }
        targets.filtered.delete(active.primary);
        runStages(active.post);
        gl.bindFramebuffer(gl.FRAMEBUFFER,null);
        bind(present);
        gl.drawArrays(gl.TRIANGLES,0,3);
        if (targets.verify && gl.getError()!==gl.NO_ERROR) throw Error('当前光影与 WebGL 设备不兼容');
        targets.history=targets.ready;
        const {mode,cutLayer,minutes,enabled,xray,showEntities,medium,skyType,view,proj}=scene;
        const previous=targets.previous;
        targets.previous={eye:Array.from(scene.cam.eye),view,proj,mode,cutLayer,minutes,enabled,xray,showEntities,medium,skyType};
        // Paused animations still need one sample cycle after a camera move.
        if (active.temporal && motion?.dataset.paused==='true') {
          if (!previous || view.some((v,i)=>v!==previous.view[i])) targets.settle=7;
          if (targets.settle>0) {targets.settle--;draw();}
        }
        targets.verify=false;
      } catch (e) { fail(e); }
      gl.useProgram(program);
      gl.enable(gl.DEPTH_TEST);
    }
  };
}
