// Browser regression test with an in-memory pack. No installed shaders needed.
'use strict';
const assert=require('node:assert/strict');
const path=require('node:path');
const {pathToFileURL}=require('node:url');
const {openPage,findBrowser}=require('../test/browser-test.cjs');
const url=pathToFileURL(path.resolve(process.argv[2]||'previews/water-lab-shaders.html')).href;

function probe(allowFloat) {
  const proto=WebGL2RenderingContext.prototype;
  const get=proto.getExtension,draw=proto.drawArrays;
  window.samples=[];
  proto.getExtension=function(name) {
    if (!allowFloat && /^EXT_color_buffer_(half_)?float$/i.test(name)) return null;
    return get.call(this,name);
  };
  proto.drawArrays=function(...args) {
    draw.apply(this,args);
    if (this.canvas.id!=='view' || !window.packStatus?.textContent.includes('→ final') ||
        this.getParameter(this.DRAW_FRAMEBUFFER_BINDING) || samples.length>=3) return;
    const pixel=new Uint8Array(4);
    this.readPixels(16,16,1,1,this.RGBA,this.UNSIGNED_BYTE,pixel);
    samples.push([...pixel,this.getError()]);
  };
}

function loadProbePack(brokenTAA=false) {
  const data=new DataTransfer();
  function add(name,source) {
    const file=new File([source],name);
    Object.defineProperty(file,'webkitRelativePath',{value:'probe/shaders/'+name});
    data.items.add(file);
  }
  function stage(name,program) {
    add(name+'.vsh','void main(){gl_Position=ftransform();}');
    add(name+'.fsh',program);
  }
  // Alternate 0 and 4. At LOD 1 the mean is 2 for HDR and 0.5 after clamping.
  // Accumulate an independent channel in an 8-bit history target across frames.
  stage('composite',`
    /* const int colortex0Format = RGBA16F; */
    const bool colortex2Clear=false;
    uniform sampler2D colortex2;
    /* DRAWBUFFERS:02 */
    void main(){
      gl_FragData[0]=vec4(mod(floor(gl_FragCoord.x),2.)*4.,-1.,0.,1.);
      gl_FragData[1]=vec4(texture2D(colortex2,vec2(.5)).r+.125);
    }`);
  stage('composite1',`
    uniform sampler2D colortex0;
    /* DRAWBUFFERS:0 */
    void main(){gl_FragColor=texelFetch(colortex0,ivec2(gl_FragCoord.xy),0);}`);
  stage('final',`
    const bool colortex0MipmapEnabled=true;
    uniform sampler2D colortex0;
    uniform sampler2D colortex2;
    void main(){
      // A pixel center on level zero avoids accidentally passing with bilinear filtering alone.
      vec2 uv=vec2(16.5)/vec2(textureSize(colortex0,0));
      vec2 v=textureLod(colortex0,uv,1.).rg;
      gl_FragColor=vec4(v.x*.25,(v.y+1.)*.5,texture2D(colortex2,vec2(.5)).r,1.);
    }`);
  if (brokenTAA) {
    add('shaders.properties','uniform.float.framemod8=frameCounter % 8');
    add('gbuffers_terrain.vsh',`
      #define TAA
      uniform float framemod8;
      float jitter(float x) { return x*.001; }
      void main() {
        gl_Position=ftransform();
        #ifdef TAA
          gl_Position.x+=jitter(framemod8);
        #endif
      }`);
    add('gbuffers_terrain.fsh','void main(){gl_FragColor=vec4(1.);}');
    stage('composite2',`
      #define TAA
      #ifdef TAA
        #error intentional_missing_temporal_feature
      #endif
      void main(){gl_FragColor=vec4(1.);}`);
  }
  const input=document.getElementById('packFolder');
  Object.defineProperty(input,'files',{value:data.files,configurable:true});
  input.dispatchEvent(new Event('change'));
}

openPage(findBrowser(),'about:blank',60000,async({send,evaluate,sleep,exceptions})=>{
  await send('Emulation.setDeviceMetricsOverride',{width:640,height:480,mobile:false,deviceScaleFactor:1});
  for (const hdr of [true,false]) {
    const {identifier}=await send('Page.addScriptToEvaluateOnNewDocument',{source:'('+probe+')('+hdr+')'});
    await send('Page.navigate',{url});
    for (let i=0;i<150;i++) {
      if (await evaluate("!!document.getElementById('packFolder') && window.samples?.length===0").catch(()=>false)) break;
      await sleep(80);
    }
    await evaluate('('+loadProbePack+')()');
    for (let i=0;i<70;i++) {
      await sleep(80);
      if (await evaluate("window.dispatchEvent(new Event('resize'));samples.length>=2")) break;
    }
    const [status,report,samples]=await evaluate("[packStatus.textContent,document.querySelector('#packLab pre').textContent,samples]");
    console.log(status,samples);
    assert.equal(exceptions.length,0,exceptions.join('\n'));
    assert.ok(samples.length>=2,report);
    const wide=report.includes('RGBA16F');
    if (!hdr) assert.equal(wide,false);
    for (let i=0;i<2;i++) {
      const expected=[wide?128:32,wide?0:128,32*(i+1),255,0];
      assert.ok(expected.every((v,j)=>Math.abs(samples[i][j]-v)<=1),report);
    }
    await evaluate('('+loadProbePack+')(true)');
    for (let i=0;i<70 && await evaluate("packStatus.textContent.startsWith('正在检查')");i++) await sleep(80);
    const [label,info]=await evaluate("[packStatus.textContent,document.querySelector('#packLab pre').textContent]");
    assert.match(info,/TAA 自动回退/);
    assert.match(label,/gbuffers_terrain.*composite2.*final/);
    await send('Page.removeScriptToEvaluateOnNewDocument',{identifier});
  }
}).catch(e=>{console.error(e);process.exitCode=1});
