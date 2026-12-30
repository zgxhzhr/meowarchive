// Exercise a standalone preview with user-provided ZIPs in a temporary Chrome profile.
'use strict';
const fs=require('node:fs');
const path=require('node:path');
const {pathToFileURL}=require('node:url');
const {openPage,findBrowser}=require('../test/browser-test.cjs');
const [page,...files]=process.argv.slice(2);
// Capture the two sides of the depth-only blit, then compare them on the
// GPU. WebGL cannot directly read a depth texture with readPixels.
function trackShadows() {
  const gl=document.getElementById('view').getContext('webgl2');
  const blit=gl.blitFramebuffer;
  gl.blitFramebuffer=function(...args) {
    if (args[8]===gl.DEPTH_BUFFER_BIT) {
      const texture=(fb,slot)=>gl.getFramebufferAttachmentParameter(fb,slot,gl.FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
      window.lightMaps=[texture(gl.READ_FRAMEBUFFER,gl.DEPTH_ATTACHMENT),
        texture(gl.DRAW_FRAMEBUFFER,gl.DEPTH_ATTACHMENT),texture(gl.READ_FRAMEBUFFER,gl.COLOR_ATTACHMENT0)];
    }
    return blit.apply(gl,args);
  };
}
function readShadows() {
  const gl=document.getElementById('view').getContext('webgl2'),t=gl.TEXTURE_2D;
  if (!window.lightMaps?.every(Boolean)) return null;
  const program=gl.createProgram(),n=512;
  function attach(type,source) {
    const shader=gl.createShader(type);
    gl.shaderSource(shader,'#version 300 es\n'+source);
    gl.compileShader(shader);
    gl.attachShader(program,shader);
    gl.deleteShader(shader);
  }
  attach(gl.VERTEX_SHADER,'void main(){gl_Position=vec4(gl_VertexID==1?3.:-1.,gl_VertexID==2?3.:-1.,0.,1.);}');
  attach(gl.FRAGMENT_SHADER,`precision highp float;
    uniform highp sampler2D fullMap,opaqueMap,transmission;
    out vec4 result;
    void main(){
      vec2 p=gl_FragCoord.xy/512.;
      float a=texture(fullMap,p).r,b=texture(opaqueMap,p).r;
      vec3 c=texture(transmission,p).rgb;
      result=vec4(float(b<1.),float(a<b),float(a<b && any(lessThan(c,vec3(.99)))),float(a>b));
    }`);
  gl.linkProgram(program);
  if (!gl.getProgramParameter(program,gl.LINK_STATUS)) throw Error(gl.getProgramInfoLog(program));
  const old=gl.getParameter(gl.CURRENT_PROGRAM),viewport=gl.getParameter(gl.VIEWPORT);
  const depth=gl.isEnabled(gl.DEPTH_TEST),blend=gl.isEnabled(gl.BLEND);
  const frame=gl.createFramebuffer(),tex=gl.createTexture();
  gl.bindFramebuffer(gl.FRAMEBUFFER,frame);
  gl.activeTexture(gl.TEXTURE8);
  gl.bindTexture(t,tex);
  gl.texStorage2D(t,1,gl.RGBA8,n,n);
  gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.COLOR_ATTACHMENT0,t,tex,0);
  gl.useProgram(program);
  ['fullMap','opaqueMap','transmission'].forEach((name,i)=>{
    gl.activeTexture(gl.TEXTURE8+i);
    gl.bindSampler(8+i,null);
    gl.bindTexture(t,window.lightMaps[i]);
    gl.uniform1i(gl.getUniformLocation(program,name),8+i);
  });
  gl.disable(gl.DEPTH_TEST);gl.disable(gl.BLEND);
  gl.viewport(0,0,n,n);
  gl.drawArrays(gl.TRIANGLES,0,3);
  const pixels=new Uint8Array(4*n*n),counts=[0,0,0,0];
  gl.readPixels(0,0,n,n,gl.RGBA,gl.UNSIGNED_BYTE,pixels);
  for(let i=0;i<pixels.length;i++) if (pixels[i]) counts[i%4]++;
  gl.bindFramebuffer(gl.FRAMEBUFFER,null);
  gl.deleteFramebuffer(frame);gl.deleteTexture(tex);
  gl.activeTexture(gl.TEXTURE0);
  gl.useProgram(old);gl.deleteProgram(program);
  gl.viewport(...viewport);
  if(depth) gl.enable(gl.DEPTH_TEST);
  if(blend) gl.enable(gl.BLEND);
  return [...counts,gl.getError()];
}
// Observe the actual texture bound at the temporal draw, independently of
// the preview's history flags. Test packs place history in output 1.
function trackTemporal(slot) {
  const gl=document.getElementById('view').getContext('webgl2');
  const original=gl.drawArrays,frames=[];
  let last,firstRead;
  gl.drawArrays=function(...args) {
    const p=gl.getParameter(gl.CURRENT_PROGRAM);
    if (p) {
      const loc=gl.getUniformLocation(p,'colortex'+slot);
      const fb=gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING);
      if (loc && fb && gl.getParameter(gl.DRAW_BUFFER1)===gl.COLOR_ATTACHMENT1) {
        const unit=gl.getParameter(gl.ACTIVE_TEXTURE);
        gl.activeTexture(gl.TEXTURE0+gl.getUniform(p,loc));
        const input=gl.getParameter(gl.TEXTURE_BINDING_2D);
        gl.activeTexture(unit);
        const output=gl.getFramebufferAttachmentParameter(gl.FRAMEBUFFER,gl.COLOR_ATTACHMENT1,gl.FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        if (input===output) throw Error('历史颜色读写冲突');
        // Some packs first update exposure in R and pass the old GBA
        // through to a later temporal filter in the same frame.
        if (firstRead===undefined) firstRead=input===last;
        else if (input!==last) throw Error('历史颜色中间阶段没有传递');
        last=output;
        if (gl.getUniformLocation(p,'gbufferPreviousProjection')) {
          frames.push(firstRead);
          firstRead=undefined;
        }
      }
    }
    return original.apply(this,args);
  };
  window.temporalProbe={frames,stop(){gl.drawArrays=original;}};
}
if (!files.length) throw Error('node test-local.cjs preview.html shader.zip [...]');
openPage(findBrowser(),pathToFileURL(path.resolve(page)).href,60000,async({evaluate,send,sleep,exceptions,consoleLines})=>{
  if (process.env.PACK_SMALL) await send('Emulation.setDeviceMetricsOverride',{width:800,height:520,mobile:false,deviceScaleFactor:1});
  for (let i=0;i<300;i++) {
    if (exceptions.length) throw Error(exceptions.join(' '));
    if (await evaluate("!!document.getElementById('packFile')").catch(()=>false)) break;
    await sleep(150);
  }
  const {root}=await send('DOM.getDocument',{});
  const directory=(await send('DOM.querySelector',{nodeId:root.nodeId,selector:'#packFolder'})).nodeId;
  const zip=(await send('DOM.querySelector',{nodeId:root.nodeId,selector:'#packFile'})).nodeId;
  await evaluate("document.getElementById('motion')?.click();document.querySelector('[data-tool=light]').click();document.querySelector('[data-hour=\"0\"]').click();document.querySelector('[data-tool=light]').click()");
  if (process.env.PACK_END) await evaluate("environment.value='the_end';environment.dispatchEvent(new Event('change'))");
  if (process.env.PACK_WATER) {
    await evaluate(`if (window.currentFlow) {
      for(let i=0;i<320;i++) currentFlow.tick();
      window.dispatchEvent(new Event('resize'));
    }`);
  }
  if (process.env.PACK_TIME) await evaluate("clock.value="+Number(process.env.PACK_TIME)+";clock.dispatchEvent(new Event('input'))");
  async function capture(name) {
    await sleep(150);
    if (process.env.PACK_SCREENSHOTS) fs.writeFileSync(path.join(process.env.PACK_SCREENSHOTS,name+'.png'),Buffer.from((await send('Page.captureScreenshot',{format:'png'})).data,'base64'));
  }
  await capture('plain');
  if (process.env.PACK_SHADOW_FAIL) await evaluate(`{
    const gl=document.getElementById('view').getContext('webgl2'),blit=gl.blitFramebuffer;
    gl.blitFramebuffer=function(...args){
      if(args[8]===gl.DEPTH_BUFFER_BIT) throw Error('模拟深度复制失败');
      return blit.apply(gl,args);
    };
  }`);
  if (process.env.PACK_SHADOW) await evaluate('('+trackShadows+')()');
  for (const [i,file] of files.entries()) {
    if (process.env.PACK_SHADOW) await evaluate('window.lightMaps=null');
    const nodeId=fs.statSync(file).isDirectory()?directory:zip;
    await send('DOM.setFileInputFiles',{nodeId,files:[path.resolve(file)]});
    let r;
    for (let j=0;j<180;j++) {
      await sleep(130);
      r=await evaluate("[packStatus.textContent,document.querySelector('#packLab pre').textContent,document.getElementById('view').getContext('webgl2').getError()]");
      if (!r[0].startsWith('正在检查') && !/^(拖入|已恢复默认渲染$)/.test(r[0])) break;
    }
    console.log(JSON.stringify(r));

    if (r[2] || !r[0].includes(' · ') || r[0].includes('默认渲染')) process.exitCode=1;
    if (process.env.PACK_WATER && !r[1].includes('运行 gbuffers_water ·')) throw Error('缺少原包水面');
    if (process.env.PACK_SHADOW_FAIL && !r[1].includes('阴影回退至单层深度 · 模拟深度复制失败'))
      throw Error('未触发局部阴影回退');
    if (process.env.PACK_SHADOW) {
      const counts=await evaluate('('+readShadows+')()');
      console.log('阴影采样',counts);
      if (!counts || !counts[0] || !counts[1] || !counts[2] || counts[3] || counts[4])
        throw Error('阴影纹理验证失败 '+counts);
    }
    if (process.env.PACK_TEMPORAL) {
      const match=r[1].match(/原包 TAA · (\w+) · 历史颜色 colortex(\d+)/);
      if (!match || match[2]!=='2') throw Error('历史缓冲不符合测试包声明 '+r[1]);
      await evaluate('('+trackTemporal+')('+match[2]+')');
      async function step(name,code,reuse) {
        const frames=await evaluate(`(async()=>{
          const frames=temporalProbe.frames;
          frames.length=0;
          const canvas=document.getElementById('view');
          const cut=document.getElementById('cut');
          function turn(x){
            canvas.dispatchEvent(new MouseEvent('mousedown',{clientX:30,clientY:40}));
            window.dispatchEvent(new MouseEvent('mousemove',{clientX:30+x,clientY:40,buttons:1}));
            window.dispatchEvent(new MouseEvent('mouseup'));
          }
          ${code}
          for(let j=0;j<11;j++) await new Promise(requestAnimationFrame);
          return frames.slice();
        })()`);
        console.log(name,frames.map(Number).join(''));
        if (frames.length<2 || frames[0]!==reuse || frames.slice(1).some(x=>!x))
          throw Error('历史颜色切换错误 '+name);
        await capture(name+'-'+i);
      }
      await step('static',"cut.value=Number(cut.max)-1;cut.dispatchEvent(new Event('input'))",false);
      await step('turn','turn(18)',true);
      await step('cut',"cut.value=Math.ceil(cut.max*.45);cut.dispatchEvent(new Event('input'))",false);
      await step('jump','turn(160)',false);
      await evaluate("temporalProbe.stop();cut.value=cut.max;cut.dispatchEvent(new Event('input'));window.recenter?.()");
    }
    if (process.env.PACK_SETTINGS) {
      await evaluate("document.querySelector('[data-tool=light]').click(); document.querySelector('#packOptions>button').click()");
      const picker=(await send('DOM.querySelector',{nodeId:root.nodeId,selector:'#packOptions input[type=file]'})).nodeId;
      await send('DOM.setFileInputFiles',{nodeId:picker,files:[path.resolve(process.env.PACK_SETTINGS)]});
      for(let k=0;k<40 && !await evaluate("packOptions.querySelector('small').textContent.includes('已读入')");k++) await sleep(100);
      const loaded=await evaluate("packOptions.querySelector('small').textContent");
      if (!/^已读入 [1-9]/.test(loaded)) throw Error(loaded);
      await evaluate("applyPack.click()");
      for(let k=0;k<180 && await evaluate("packStatus.textContent.startsWith('正在检查')");k++) await sleep(150);
      const status=await evaluate("packStatus.textContent");
      if (!status.includes(' · ') || status.includes('默认渲染')) throw Error(status+' '+await evaluate("document.querySelector('#packLab pre').textContent.slice(0,2700)"));
      console.log(loaded,status,await evaluate("document.querySelector('#packLab pre').textContent"));
      await evaluate("document.querySelector('[data-tool=light]').click()");
    }
    await capture('pack-'+i);
    if (process.env.PACK_END && !await evaluate("packStatus.textContent.includes('deferred1') && document.querySelector('#packLab pre').textContent.includes('维度目录 world1 ')"))
      throw Error('未运行末地 deferred1');
    if (process.env.PACK_OPTION) {
      if (!/^\w+$/.test(process.env.PACK_OPTION)) throw Error('无效的设置名');
      await evaluate("document.querySelector('[data-tool=light]').click(); document.querySelector('#packOptions>button').click()");
      await capture('menu-'+i);
      await evaluate("document.querySelector('[data-screen=\"screen.ATMOSPHERE_SETTINGS\"]')?.click()");
      await capture('atmosphere-'+i);
      const before=await evaluate(`(()=>{
        const search=packOptions.querySelector('input[type=search]');
        search.value='${process.env.PACK_OPTION}';search.dispatchEvent(new Event('input'));
        const c=document.querySelector('[data-option="${process.env.PACK_OPTION}"]');
        if (!c || c.disabled) return false;
        const old=c.value;c.value=c.type==='range'?c.max:c.options[c.options.length-1].value;
        c.dispatchEvent(new Event(c.type==='range'?'input':'change'));
        applyPack.click();return [old,c.value];
      })()`);
      if (!before) throw Error('未发现指定设置');
      await sleep(200);
      for(let k=0;k<120 && await evaluate("packStatus.textContent.startsWith('正在检查')");k++) await sleep(150);
      console.log('配置测试',before,await evaluate("packStatus.textContent"));
      if (process.env.PACK_WATER && !await evaluate("packStatus.textContent.includes('gbuffers_water')"))
        throw Error('应用设置后原包水面未运行');
      await evaluate("document.querySelector('[data-tool=light]').click()");
      await capture('custom-'+i);
    }
    if (process.env.PACK_ANIMATE) {
      await evaluate("document.getElementById('motion').click()");
      await capture('playing-'+i);
      await sleep(500);
      await capture('later-'+i);
      await evaluate("document.getElementById('motion').click()");
      const error=await evaluate("document.getElementById('view').getContext('webgl2').getError()");
      if (error) throw Error('动态渲染 WebGL 异常 '+error);
    }
    if (process.env.PACK_WORLDS) {
      for (const [id,world] of [['the_nether','world-1'],['the_end','world1'],['overworld','world0']]) {
        await evaluate(`document.getElementById('environment').value='${id}';document.getElementById('environment').dispatchEvent(new Event('change'));true`);
        for(let k=0;k<180 && await evaluate("packStatus.textContent.startsWith('正在检查')");k++) await sleep(150);
        if (process.env.PACK_WATER) await evaluate('if(window.currentFlow){for(let i=0;i<180;i++)currentFlow.tick();window.dispatchEvent(new Event("resize"))}');
        await capture(world+'-'+i);
        const [label,summary,err]=await evaluate("[packStatus.textContent,document.querySelector('#packLab pre').textContent,document.getElementById('view').getContext('webgl2').getError()]");
        console.log(world,label,summary.split('\n').filter(line=>line.includes('跳过')).map(line=>line.slice(0,450)));
        if (!summary.includes('维度目录 '+world+' ') || label.includes('默认渲染') || err ||
            (process.env.PACK_WATER && !summary.includes('运行 gbuffers_water ·'))) throw Error('维度切换失败 '+label+' GL '+err);
      }
    }
    await evaluate("document.getElementById('packOff').click()");
    await sleep(150);
    if (!await evaluate("packStatus.textContent==='已恢复默认渲染' && !document.getElementById('view').getContext('webgl2').getError()"))
      throw Error('卸载光影包后未恢复正常渲染');
    if (exceptions.length) throw Error(exceptions.join(' '));
  }
  await capture('restored');
  if (consoleLines.length) console.log(consoleLines.slice(-3));
}).catch(e=>{console.error(e);process.exitCode=1});
