// 旧快照没有发光属性，只识别已知原版状态。显式的 0 也要保留。
function snapshotEmission(state, name) {
  if (Number.isInteger(state.emission)) return Math.max(0,Math.min(15,state.emission));
  if (!name.startsWith('minecraft:')) return 0;
  const id=name.slice(10), props=state.id || '';
  const value=key=>Number(props.match(new RegExp('[\\[, ]'+key+'=(\\d+)'))?.[1] || 0);
  const lit=props.includes('lit=true');
  if (/^(lantern|glowstone|sea_lantern|shroomlight|jack_o_lantern|lit_pumpkin|lava|flowing_lava|fire|beacon|end_portal|end_gateway|conduit|lit_redstone_lamp|[a-z]+_froglight)$/.test(id)) return 15;
  if (/^(wall_torch|torch|end_rod)$/.test(id)) return 14;
  if (/^soul_(lantern|torch|wall_torch|fire)$/.test(id)) return 10;
  if (/^(redstone_lamp|campfire)$/.test(id)) return lit ? 15 : 0;
  if (id==='soul_campfire') return lit ? 10 : 0;
  if (id==='lit_furnace' || (lit && /^(furnace|smoker|blast_furnace)$/.test(id))) return 13;
  if (id==='redstone_torch' || id==='redstone_wall_torch') return props.includes('lit=false') ? 0 : 7;
  if (lit && /(^|_)candle(_cake)?$/.test(id)) return Math.min(12,3*(value('candles') || 1));
  if (id==='light') return Math.min(15,value('level'));
  if (id==='respawn_anchor') return Math.floor(Math.min(4,value('charges'))*15/4);
  if (id==='sea_pickle') return props.includes('waterlogged=true') ? Math.min(15,3+3*value('pickles')) : 0;
  if (id==='cave_vines' || id==='cave_vines_plant') return props.includes('berries=true') ? 14 : 0;
  if (id==='nether_portal' || id==='portal') return 11;
  if (id==='glow_lichen') return 7;
  if (id==='magma_block' || id==='magma') return 3;
  if (/^(small_amethyst_bud|medium_amethyst_bud|large_amethyst_bud|amethyst_cluster)$/.test(id))
    return {small_amethyst_bud:1,medium_amethyst_bud:2,large_amethyst_bud:4,amethyst_cluster:5}[id];
  return 0;
}

// 在快照上按亮度从高到低传播。纹理轴为 X、Z、Y，与 grid 的连续存储顺序相同。
function buildBlockLight({size,grid,states},names,cubes,limit) {
  const emission=Uint8Array.from(states,(s,i)=>snapshotEmission(s,names[i]));
  if (!emission.some(Boolean)) return null;
  const opacity=Uint8Array.from(states,(s,i)=>Number.isInteger(s.lightBlock)
      ? Math.max(1,Math.min(15,s.lightBlock)) : cubes[i] ? 15 : 1);
  const faces=Uint8Array.from(states,s=>s.lightFaces & 63);
  const [w,h,d]=size;
  // 给外表面留一层空气。超大结构降低光照分辨率，限制临时数组和显存占用。
  let scale=Math.max(1,Math.ceil(Math.max(w,h,d)/(limit-2)));
  const dim=n=>Math.ceil(n/scale)+2;
  while (dim(w)*dim(d)*dim(h)>16777216) scale++;
  const width=dim(w), depth=dim(d), height=dim(h), stride=width*depth;
  const levels=new Uint8Array(stride*height), cost=new Uint8Array(levels.length);
  const blocked=new Uint8Array(levels.length);
  for (let i=0,y=0;y<h;y++) for (let z=0;z<d;z++) {
    const row=(1+Math.floor(y/scale))*stride+(1+Math.floor(z/scale))*width+1;
    for (let x=0;x<w;x++,i++) {
      const id=grid[i];
      if (id<0) continue;
      const j=row+Math.floor(x/scale);
      levels[j]=Math.max(levels[j],emission[id]);
      cost[j]=Math.max(cost[j],opacity[id]);
      if (scale===1) blocked[j]=faces[id];
    }
  }
  const queues=Array.from({length:16},()=>[]);
  const step=[-stride,stride,-width,width,-1,1];
  // 源方块直接向外发光，即使自身不透光。相邻光源取较亮者，不叠加。
  function spread(i,level) {
    const x=i%width, z=Math.floor(i/width)%depth;
    for (let dir=0;dir<6;dir++) {
      if ((blocked[i] & (1<<dir)) || (dir===2 && z===0) || (dir===3 && z===depth-1)
          || (dir===4 && x===0) || (dir===5 && x===width-1)) continue;
      const j=i+step[dir];
      if (j<0 || j>=levels.length || (blocked[j] & (1<<(dir^1)))) continue;
      const next=level-Math.max(scale,cost[j]);
      if (next<=levels[j]) continue;
      levels[j]=next;
      if (next>scale) queues[next].push(j);
    }
  }
  for (let i=0;i<levels.length;i++) if (levels[i]>scale) queues[levels[i]].push(i);
  for (let level=15;level>scale;level--) {
    const queue=queues[level];
    for (const i of queue) if (levels[i]===level) spread(i,level);
    queues[level]=null;
  }
  for (let i=0;i<levels.length;i++) levels[i]*=17;
  return {levels,width,depth,height,scale};
}

// 上传 GPU 后释放模型数组和像素。
function renderStructure(model, pixels) {
  // UV 在文件里保留四位小数，大图集上舍入可能越过相邻贴图的边界。
  // 仅校正量化误差内的整像素边缘，向面内收 0.02 像素。遮挡检查与绘制共用校正后的 UV。
  function inset(q) {
    if (!q) return;
    for (let i=0; i<q.length; i+=23) for (let j=i+3; j<=i+4; j++) {
      const scale=j===i+3 ? model.atlas.w : model.atlas.h;
      const mid=(q[j]+q[j+5]+q[j+10]+q[j+15])*0.25;
      for (let k=j; k<j+20; k+=5) {
        const edge=Math.round(q[k]*scale)/scale;
        if (Math.abs(q[k]-edge)<=0.0000501 && Math.abs(mid-edge)*scale>0.02)
          q[k]=edge+Math.sign(mid-edge)*0.02/scale;
      }
    }
  }
  for (const st of model.states) {inset(st.q);inset(st.qAlpha)}
  for (const q of [model.extra,model.extraAlpha,model.entityExtra,model.entityAlpha]) inset(q);
  if(model.terrainTiles) model.terrainCounts=readTerrainJson(model);
  const terrainCounts=model.terrainCounts;
  const {grid} = model;

  const canvas = document.getElementById('view');
  // 桌面模式和内嵌浏览器可能报告鼠标为主指针。混合设备还会按实际输入切换。
  const media=query=>!!window.matchMedia?.(query).matches;
  const mobileDevice=navigator.userAgentData?.mobile || /Android|iPhone|iPad|iPod|Mobile/i.test(navigator.userAgent)
      || (navigator.platform==='MacIntel' && navigator.maxTouchPoints>1);
  let isTouch=!!mobileDevice || media('(pointer: coarse)')
      || ((navigator.maxTouchPoints>0 || media('(any-pointer: coarse)')) && !media('(hover: hover)'));
  const largeScene=model.blockCount>250000;
  const gl = canvas.getContext('webgl2', {
    antialias: !(isTouch && largeScene && window.devicePixelRatio>=2), alpha:false
  });
  if (!gl) {
    canvas.outerHTML = '<p style="padding:32px;line-height:1.8">当前浏览器不支持 WebGL2，请在系统浏览器（Chrome / Edge / Safari）中打开本文件。</p>';
    return;
  }
  const size = model.size;
  const maxDim = Math.max(size[0], size[1], size[2]);
  const center = [size[0] / 2, size[1] / 2, size[2] / 2];

  // 仅完整、六面不透明的单位立方体可遮挡相邻面。镂空材质和自定义几何保留原模型。
  function cubeFaces(st, transparent=false, cutout=false) {
    const q=transparent ? st.qAlpha : st.q, {w,h}=model.atlas;
    // 双层透明立方体的内壁略微内缩，朝向与外壁相反。仅接受六组完整配对。
    const paired=transparent && q?.length===12*23;
    if (!q || q.length<138 || (transparent ? (!paired && q.length!==138) || st.q?.length : st.translucent || st.qAlpha?.length)) return null;
    const dirs = [];
    let covered=0, inside=0;
    for (let i=0; i<q.length; i+=23) {
      let insetAxis=-1;
      if (paired) {
        for (let axis=0; axis<3; axis++) {
          const j=i+axis, p=q[j];
          if (p>0 && p<1 && Math.min(p,1-p)<=0.0005 &&
              q[j+5]===p && q[j+10]===p && q[j+15]===p) insetAxis=axis;
        }
      }
      let mask=0, first, left=w, top=h, right=0, bottom=0;
      for (let j=i; j<i+20; j+=5) {
        // 仅在判断接触边界时取整，保留原始顶点、内外纹理和光照。
        const x=insetAxis===0 ? Math.round(q[j]) : q[j];
        const y=insetAxis===1 ? Math.round(q[j+1]) : q[j+1];
        const z=insetAxis===2 ? Math.round(q[j+2]) : q[j+2];
        if ((x!==0 && x!==1) || (y!==0 && y!==1) || (z!==0 && z!==1)) return null;
        const corner=x+2*y+4*z;
        if (j===i) first=corner;
        if (j===i+10 && ![3,5,6].includes(first^corner)) return null;
        mask |= 1<<corner;
        const u=Math.floor(q[j+3]*w), v=Math.floor(q[j+4]*h);
        left=Math.min(left,u); right=Math.max(right,u);
        top=Math.min(top,v); bottom=Math.max(bottom,v);
      }
      const dir=[85,170,51,204,15,240].indexOf(mask);
      if ((right-left+1)*(bottom-top+1)>65536 || dir<0 || left<0 || top<0 || right>=w || bottom>=h) return null;
      // 草方块等带染色覆盖层。只有六个方向各有完整底面才可遮挡，覆盖层随底面一起画。
      if (q.length>138) {
        const axis=dir>>1, u=i+(axis+1)%3, v=i+(axis+2)%3;
        const winding=(q[u+5]-q[u])*(q[v+10]-q[v])-(q[v+5]-q[v])*(q[u+10]-q[u]);
        const facing=winding*(dir%2 ? 1 : -1);
        if (insetAxis>=0) {
          if (axis!==insetAxis || facing>=0 || (inside & (1<<dir))) return null;
          inside|=1<<dir;
          dirs.push(dir);
          continue;
        }
        if (facing<=0) return null;
      }
      if (!(covered & (1<<dir))) {
        let solid=true;
        if (!transparent && !cutout) for (let y=top; solid && y<=bottom; y++) for (let x=left; x<=right; x++) {
          if (pixels[(y*w+x)*4+3]!==255) { solid=false; break; }
        }
        if (solid) covered|=1<<dir;
      }
      dirs.push(dir);
    }
    return covered===63 && (!paired || inside===63) ? dirs : null;
  }

  const VS = `#version 300 es
  in vec3 aPos; in vec2 aUV; in vec3 aCol; in vec3 aOff;
  uniform mat4 uVP; uniform float uCutLayer; uniform float uBlockMode; uniform vec2 uSpin;
  uniform vec2 uStarRotation;
  out vec3 vWorld;
  centroid out vec2 vUV; out vec3 vCol; out float vY; out float vLayer;
  void main() {
    if (uBlockMode < -2.5) {
      vec3 dir=aPos;
      dir.yz=mat2(uStarRotation.x,uStarRotation.y,-uStarRotation.y,uStarRotation.x)*dir.yz;
      gl_Position=uVP*vec4(dir,0.);
      gl_Position.z=0.;
      vWorld=dir; vLayer=-3.; vY=0.; vUV=aUV; vCol=vec3(1.);
      return;
    }
    if (uBlockMode < -1.5) {
      vec2 pos=vec2(gl_VertexID==1 ? 3. : -1.,gl_VertexID==2 ? 3. : -1.);
      vWorld=vec3(pos,0.); vLayer=-2.; vY=0.; vUV=vec2(0.); vCol=vec3(1.);
      gl_Position=vec4(pos,0.,1.);
      return;
    }
    vec3 p = aPos;
    if (uBlockMode > 1.5) {
      // 录制时已包含展示生物的缩放和俯角，仅绕局部方块中心的 Y 轴旋转。
      p.xz = mat2(uSpin.x, -uSpin.y, uSpin.y, uSpin.x) * (p.xz - 0.5) + 0.5;
    }
    p += aOff;
    vY = p.y; vUV = aUV; vCol = aCol;
    vWorld=p;
    vLayer = uBlockMode > 0.5 ? aOff.y : -1.0;
    gl_Position = vLayer >= uCutLayer ? vec4(2,2,2,1) : uVP * vec4(p, 1.0);
  }`;

  const FS = `#version 300 es
  precision highp float;
  in vec3 vWorld; uniform float uCutLayer;
  uniform vec4 uSun;
  uniform int uEnvironment, uSkyMode;
  uniform bool uSourceSky, uSourceLight;
  uniform vec3 uSkyColor, uFogColor;
  uniform float uStars, uAurora;
  uniform vec3 uCamera;
  uniform float uFogRange;
  uniform bool uCave;
  uniform sampler2D uBody;
  uniform float uBodyRadius;
  uniform vec3 uAmbient, uDirect, uSky; uniform mat3 uRays;
  uniform sampler2D uHeights; uniform float uSkyScale;
  uniform highp sampler3D uBlockLight;
  uniform float uLightScale;
  float localLight(vec3 normal) {
    if (uLightScale<=0.) return 0.;
    vec3 dim=vec3(textureSize(uBlockLight,0));
    vec3 p=vWorld.xzy/uLightScale+1.;
    if (any(lessThan(p,vec3(.5))) || any(greaterThan(p,dim-.5))) return 0.;
    // 面外半格平滑采样，面内取本格亮度，让不透光的发光方块也能照亮自身。
    float outside=texture(uBlockLight,(p+normal.xzy*.5)/dim).r;
    float inside=texelFetch(uBlockLight,ivec3(floor(p-normal.xzy*.02)),0).r;
    return max(inside,outside);
  }
  // 从当前建筑的列顶高度估计天空可见度。层切时不让被切掉的楼层继续遮光。
  float occlusion(vec3 p) {
    ivec2 at=ivec2(floor(p.xz/uSkyScale)), dim=textureSize(uHeights,0);
    if (any(lessThan(at,ivec2(0))) || any(greaterThanEqual(at,dim))) return 0.;
    float roof=min(texelFetch(uHeights,at,0).r,uCutLayer);
    return smoothstep(.05,1.1,roof-p.y);
  }
  centroid in vec2 vUV; in vec3 vCol; in float vY; in float vLayer;
  uniform sampler2D uTex; uniform float uCut; uniform float uAlpha;
  out vec4 fragColor;
  // 对球面方位求连续光带。主带下缘较锐、上侧漫散，低空两层随距离收窄。
  vec4 auroraLight(vec3 ray, float t) {
    vec2 d=ray.xz/max(length(ray.xz),.001);
    float a=t*.025;
    vec2 axis=vec2(cos(a+.68),sin(a+.68));
    float x=dot(d,axis), z=dot(d,vec2(axis.y,-axis.x));
    float fold=sin(3.1*x-1.8*z+t*.061);
    float arc=.28+.105*fold+.054*sin(2.4*z+t*.1)+.016*sin(6.*x+z+t*.086);
    float teal=smoothstep(-.85,.91,x+.23*sin(z*4.+t*.075));
    float width=.095+.105*teal+.024*sin(3.*z+t*.09);
    float h=(ray.y-arc)/width;
    float mainBand=exp(-h*h*mix(6.,.62,smoothstep(-.42,.36,h)));
    float edge=exp(-26.*h*h);
    float back=ray.y-(.095-.029*sin(x*3.+t*.056)+.012*fold);
    float low=ray.y-(.038+.012*sin(z*6.+t*.09));
    float thin=.26*exp(-abs(back)*175.)+.20*exp(-abs(low)*230.);
    float veil=.15*exp(-abs(back-.045)*14.)+.048*exp(-abs(low-.024)*19.);
    float alpha=(.25+.49*teal)*mainBand+.055*edge;
    vec3 color=mix(vec3(.006,.44,.66),vec3(.0,.96,.72),teal);
    vec3 light=color*alpha+mix(vec3(.01,.32,.8),vec3(.0,.54,.58),.5+.5*sin(4.*x+t*.1))*(thin+veil);
    float fade=smoothstep(-.02,.025,ray.y)*(1.-smoothstep(.76,.98,ray.y));
    return vec4(light,min(.91,alpha+thin+veil))*fade;
  }
  void main() {
    const vec3 caveFog=vec3(.082,.075,.103);
    if (vLayer < -2.5) {
      // 对方形星点按像素覆盖率抗锯齿，细小星点随分辨率变暗。
      vec2 span=max(fwidth(vUV),vec2(.001));
      vec2 hi=min(vUV+.5*span,vec2(1.)), lo=max(vUV-.5*span,vec2(-1.));
      vec2 coverage=max(hi-lo,vec2(0.))/span;
      float transmission=1.;
      if (uAurora>0.) transmission-=auroraLight(normalize(vWorld),uAurora).a;
      fragColor=vec4(vec3(coverage.x*coverage.y*uStars*transmission),0.);
      return;
    }
    if (vLayer < -1.5) {
      if(uCave) {fragColor=vec4(caveFog,1.);return;}
      vec3 ray=normalize(uRays*vec3(vWorld.xy,1.));
      if (uSkyMode==1) {
        // 顶部在近地平线处转暗，洞内保留暖色散射光，不向结构添加遮挡物。
        float ceiling=smoothstep(.01,.40,ray.y);
        float floorFade=smoothstep(0.,.85,-ray.y);
        vec3 fog=mix(vec3(.36,.108,.062),vec3(.115,.035,.028),floorFade);
        if (uSourceSky) fog=uFogColor*(1.-.5*floorFade);
        fragColor=vec4(mix(fog,uSourceSky ? uFogColor*.25 : vec3(.069,.024,.022),ceiling),1.);
        return;
      }
      if (uSkyMode==2) {
        // 将视线投到立方体天空，避免球面取整产生密集的斜纹和碎点。
        vec3 a=abs(ray);
        vec3 cell=floor(ray*(160./max(a.x,max(a.y,a.z)))+.5);
        vec3 p=fract(cell*vec3(.1031,.11369,.13787));
        p+=dot(p,p.yzx+19.19);
        float grain=fract((p.x+p.y)*p.z);
        fragColor=vec4((uSourceSky ? uFogColor*.62 : vec3(.059,.045,.080))*(.88+.24*grain),1.);
        return;
      }
      vec3 axis=normalize(uSun.xyz);
      float sun=max(0.,dot(ray,axis));
      vec3 horizon=mix(vec3(.08,.13,.24),vec3(.77,.88,.98),uSky.x);
      horizon=mix(horizon,vec3(1.,.57,.32),uSky.y*(.62+.38*sun));
      vec3 zenith=mix(vec3(.013,.027,.09),vec3(.18,.48,.84),uSky.x);
      if (uSourceSky) {
        horizon=uFogColor;
        zenith=uSkyColor;
      }
      vec3 sky=mix(horizon,zenith,smoothstep(0.,.86,ray.y));
      if (uAurora>0.) sky=mix(horizon,zenith,smoothstep(.0,.45,ray.y));
      sky*=1.-.56*smoothstep(0.,1.,-ray.y);
      if (uAurora>0. && ray.y>-.02) {
        vec4 light=auroraLight(ray,uAurora);
        sky=sky*(1.-light.a)+light.rgb;
      }
      vec3 glow=mix(vec3(1.,.86,.54),vec3(.58,.75,1.),uSky.z);
      // 以天体方向为中心投影方形贴图。黑底用加色混合，透明像素不影响天空。
      if (sun>.9 && uBodyRadius>=0.) {
        vec3 right=normalize(cross(axis,vec3(0.,1.,0.)));
        vec3 up=cross(right,axis);
        vec2 offset=vec2(dot(ray,right),-dot(ray,up))/sun;
        float edge=max(abs(offset.x),abs(offset.y));
        if (uBodyRadius>0.) {
          if (edge<uBodyRadius) {
            vec4 body=texture(uBody,.5+.5*offset/uBodyRadius);
            sky+=body.rgb*body.a;
          }
        } else {
          sky+=glow*(.16*pow(sun,48.)+step(edge,.065));
        }
      }
      fragColor=vec4(sky,1.);
      return;
    }
    if (vLayer >= 0.0) {
      if (vLayer >= uCutLayer - 0.001) discard;
    } else if (vY >= uCut - 0.001) discard;
    vec4 c = texture(uTex, vUV);
    vec3 rgb=c.rgb*vCol;
    vec3 normal;
    if (uSun.w>0.) normal=normalize(cross(dFdx(vWorld),dFdy(vWorld)));
    if (c.a < 0.05) discard;
    if (uSun.w>0.) {
      vec3 p=vWorld+normal*.04;
      float shade=uEnvironment==0 ? .45*occlusion(p)+.35*occlusion(p+uSun.xyz*1.4)+.2*occlusion(p+uSun.xyz*4.) : 0.;
      float direct=max(dot(normal,uSun.xyz),0.)*(1.-shade);
      vec3 skyLight=uAmbient*(1.-.24*shade)+uDirect*direct;
      float light=localLight(normal);
      vec3 warm=vec3(1.28,1.12,.92)*light*light;
      // 半透明表面会逐层混合，避免日照先把浅色纹理截成纯白。
      if (c.a<1.) skyLight=min(skyLight,vec3(1.));
      rgb*=max(skyLight,warm)+.23*min(skyLight,warm);
      if (uEnvironment==1) {
        float distanceFog=smoothstep(.24,1.,length(vWorld-uCamera)/uFogRange);
        rgb=mix(rgb,uSourceLight ? uFogColor : vec3(.36,.108,.062),.48*distanceFog);
      }
    }
    if(uCave) rgb=mix(rgb,caveFog,smoothstep(24.,112.,length(vWorld-uCamera)));
    fragColor = vec4(rgb, c.a * uAlpha);
  }`;

  function compile(type, src) {
    const s = gl.createShader(type);
    gl.shaderSource(s, src);
    gl.compileShader(s);
    if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) {
      throw new Error(gl.getShaderInfoLog(s));
    }
    return s;
  }
  const program = gl.createProgram();
  gl.attachShader(program, compile(gl.VERTEX_SHADER, VS));
  gl.attachShader(program, compile(gl.FRAGMENT_SHADER, FS));
  gl.linkProgram(program);
  gl.useProgram(program);
  const loc = {
    pos: gl.getAttribLocation(program, 'aPos'),
    uv: gl.getAttribLocation(program, 'aUV'),
    col: gl.getAttribLocation(program, 'aCol'),
    off: gl.getAttribLocation(program, 'aOff'),
    blockMode: gl.getUniformLocation(program, 'uBlockMode'),
    spin: gl.getUniformLocation(program, 'uSpin'),
    cutLayer: gl.getUniformLocation(program, 'uCutLayer'),
    vp: gl.getUniformLocation(program, 'uVP'),
    tex: gl.getUniformLocation(program, 'uTex'),
    cut: gl.getUniformLocation(program, 'uCut'),
    sky: gl.getUniformLocation(program,'uSky'),
    rays: gl.getUniformLocation(program,'uRays'),
    sun: gl.getUniformLocation(program,'uSun'),
    environment: gl.getUniformLocation(program,'uEnvironment'),
    skyMode: gl.getUniformLocation(program,'uSkyMode'),
    sourceSky: gl.getUniformLocation(program,'uSourceSky'),
    sourceLight: gl.getUniformLocation(program,'uSourceLight'),
    skyColor: gl.getUniformLocation(program,'uSkyColor'),
    fogColor: gl.getUniformLocation(program,'uFogColor'),
    starRotation: gl.getUniformLocation(program,'uStarRotation'),
    aurora: gl.getUniformLocation(program,'uAurora'),
    stars: gl.getUniformLocation(program,'uStars'),
    camera: gl.getUniformLocation(program,'uCamera'),
    fogRange: gl.getUniformLocation(program,'uFogRange'),
    cave: gl.getUniformLocation(program,'uCave'),
    body: gl.getUniformLocation(program,'uBody'),
    radius: gl.getUniformLocation(program,'uBodyRadius'),
    ambient: gl.getUniformLocation(program,'uAmbient'),
    direct: gl.getUniformLocation(program,'uDirect'),
    heights: gl.getUniformLocation(program,'uHeights'),
    alpha: gl.getUniformLocation(program, 'uAlpha')
  };

  // 交错布局：每个顶点 xyz、uv、rgb，一次上传。
  // 局部模型和实例坐标各取包围盒，再相加得到整批顶点在世界空间的范围。
  function bounds(data,stride) {
    const b=[Infinity,Infinity,Infinity,-Infinity,-Infinity,-Infinity];
    for (let i=0; i<data.length; i+=stride) for (let j=0; j<3; j++) {
      const v=data[i+j];
      if (v<b[j]) b[j]=v;
      if (v>b[j+3]) b[j+3]=v;
    }
    return b;
  }
  // perVertex 为真时 offsets 按面片逐顶点重复存储（divisor=0），顶点位置仍是局部坐标，
  // 由顶点着色器加上 aOff。这样合并批次与实例化批次的 aOff.y（方块层号）完全一致，
  // 剖切、透视和包围盒剔除无需额外分支。
  function makeMesh(q, offsets, buffers, perVertex) {
    const n=q.length/23, vertices=new Float32Array(n*32);
    const index=n<16384 ? new Uint16Array(n*6) : new Uint32Array(n*6);
    for (let k=0; k<n; k++) {
      const base=k*23;
      for (let v=0; v<4; v++) {
        const j=k*32+v*8;
        for (let l=0; l<5; l++) vertices[j+l]=q[base+v*5+l];
        for (let l=0; l<3; l++) vertices[j+5+l]=q[base+20+l];
      }
      const i=k*6, a=k*4;
      index[i]=index[i+3]=a;
      index[i+1]=a+1;
      index[i+2]=index[i+4]=a+2;
      index[i+5]=a+3;
    }
    const mesh={count:n*6,vao:gl.createVertexArray(),offsets:perVertex ? 1 : offsets.length/3,translucent:false};
    const box=bounds(vertices,8);
    mesh.box=bounds(offsets,3).map((v,i)=>v+box[i]);
    mesh.type=index.BYTES_PER_ELEMENT===2 ? gl.UNSIGNED_SHORT : gl.UNSIGNED_INT;
    gl.bindVertexArray(mesh.vao);
    function upload(target,data) {
      const buffer=gl.createBuffer();
      if (buffers) buffers.push(buffer);
      gl.bindBuffer(target,buffer);
      gl.bufferData(target,data,gl.STATIC_DRAW);
      return buffer;
    }
    function attr(location,size,start,stride=32,type=gl.FLOAT) {
      gl.enableVertexAttribArray(location);
      gl.vertexAttribPointer(location,size,type,false,stride,start);
    }
    upload(gl.ARRAY_BUFFER,vertices);
    attr(loc.pos,3,0);
    attr(loc.uv,2,12);
    attr(loc.col,3,20);
    upload(gl.ELEMENT_ARRAY_BUFFER,index);
    if (perVertex) {
      // 每个面片的四个顶点复制同一份偏移，一次实例化绘制整批（drawElementsInstanced 的 count=1）。
      const expanded=new Float32Array(n*12);
      for (let k=0; k<n; k++) for (let v=0; v<4; v++) {
        const j=k*12+v*3, o=k*3;
        expanded[j]=offsets[o]; expanded[j+1]=offsets[o+1]; expanded[j+2]=offsets[o+2];
      }
      mesh.offsetBuffer=upload(gl.ARRAY_BUFFER,expanded);
      attr(loc.off,3,0,0,gl.FLOAT);
    } else {
      mesh.offsetBuffer=upload(gl.ARRAY_BUFFER,offsets);
      attr(loc.off,3,0,0,offsets instanceof Uint16Array ? gl.UNSIGNED_SHORT : gl.FLOAT);
      gl.vertexAttribDivisor(loc.off,1);
    }
    gl.bindVertexArray(null);
    return mesh;
  }

  // 剖切与透视共用外露面，穿入实体时保留外壳背面。
  // 稀少的不透明模型合并为一批，最多展开 32768 个面，限制额外显存。
  const origin=new Float32Array(3);
  let small=null, used=0;
  function mergeSmall(q,a) {
    const length=q.length*a.length/3;
    if (length>128*23 || used+length>32768*23) return false;
    if (!small) small=new Float32Array(1024*23);
    if (used+length>small.length) {
      const next=new Float32Array(small.length*2);
      next.set(small);
      small=next;
    }
    for (let i=0; i<a.length; i+=3) {
      small.set(q,used);
      for (let j=used; j<used+q.length; j+=23) for (let k=j; k<j+20; k+=5) {
        small[k]+=a[i]; small[k+1]+=a[i+1]; small[k+2]+=a[i+2];
      }
      used+=q.length;
    }
    return true;
  }
  // 着色渐变等按坐标变色的方块会把状态拆成大量变体，每个变体的实例数很少。
  // 逐变体、逐朝向建立实例化批次会让 draw call 达到数万次；这里把实例数不超过
  // CUBE_MERGE_LIMIT 的可见面批次展开合并进共享缓冲，用一次绘制提交整批。
  // 合并只改变提交方式，几何、UV、颜色、aOff.y（方块层号）都与实例化路径相同。
  const CUBE_MERGE_LIMIT=64;       // 单批实例数上限，超过仍走实例化，避免无谓展开显存
  const CUBE_MERGE_CHUNK=32768;    // 每个合并网格最多展开的面数，控制单个网格的显存
  const CUBE_MERGE_BUDGET=262144;  // 全部合并展开的面数预算，超出后回退到实例化批次
  const cubePools=new Map();
  let cubeMerged=0;
  function flushCubePool(pool,batch) {
    if (!pool.count) return;
    const m=makeMesh(pool.quads.subarray(0,pool.count*23),pool.offsets.subarray(0,pool.count*3),null,true);
    m.merged=true;
    batch.push(m);
    pool.quads=pool.offsets=null;
    pool.count=0;
  }
  function mergeCubeBatch(face,out,batch) {
    const copies=out.length/3, per=face.length/23, total=copies*per;
    if (copies>CUBE_MERGE_LIMIT || cubeMerged+total>CUBE_MERGE_BUDGET) return false;
    let pool=cubePools.get(batch);
    if (!pool) cubePools.set(batch,pool={quads:null,offsets:null,count:0});
    if (pool.count+total>CUBE_MERGE_CHUNK) {
      flushCubePool(pool,batch);
      if (total>CUBE_MERGE_CHUNK) return false;
    }
    if (!pool.quads || (pool.count+total)*23>pool.quads.length) {
      let size=pool.quads ? pool.quads.length : 1024*23;
      while (size<(pool.count+total)*23) size*=2;
      const quads=new Float32Array(size), offsets=new Float32Array(size/23*3);
      if (pool.quads) {
        quads.set(pool.quads.subarray(0,pool.count*23));
        offsets.set(pool.offsets.subarray(0,pool.count*3));
      }
      pool.quads=quads; pool.offsets=offsets;
    }
    for (let i=0; i<out.length; i+=3) {
      pool.quads.set(face,pool.count*23);
      for (let k=0; k<per; k++) {
        const o=(pool.count+k)*3;
        pool.offsets[o]=out[i]; pool.offsets[o+1]=out[i+1]; pool.offsets[o+2]=out[i+2];
      }
      pool.count+=per;
    }
    cubeMerged+=total;
    return true;
  }
  // 同一平面两侧的明暗和 UV 可能不同。将成对的反向面与真正的单面几何分开绘制。
  // 仅按方块状态分组一次，整座建筑的附加几何和实例坐标都不参与匹配。
  function faceGroups(q) {
    if (q.length<46) return [[q,false]];
    const pending=new Map(), paired=new Uint8Array(q.length/23);
    let matched=0;
    for (let i=0; i<q.length; i+=23) {
      const points=[];
      for (let j=i; j<i+20; j+=5) points.push(q[j]+','+q[j+1]+','+q[j+2]);
      const first=points.indexOf(points.slice().sort()[0]);
      const [a,b,c,d]=points.slice(first).concat(points.slice(0,first));
      if (a===b || a===c || a===d || b===c || b===d || c===d) continue;
      const reverse=pending.get([a,d,c,b].join('|'));
      if (reverse && reverse.length) {
        paired[reverse.pop()]=paired[i/23]=1;
        matched+=46;
      } else {
        const key=[a,b,c,d].join('|');
        if (!pending.has(key)) pending.set(key,[]);
        pending.get(key).push(i/23);
      }
    }
    if (!matched || matched===q.length) return [[q,matched>0]];
    const fronts=new Float32Array(matched), singles=new Float32Array(q.length-matched);
    let f=0, s=0;
    for (let i=0; i<q.length; i+=23) {
      if (paired[i/23]) { fronts.set(q.slice(i,i+23),f); f+=23; }
      else { singles.set(q.slice(i,i+23),s); s+=23; }
    }
    return [[fronts,true],[singles,false]];
  }

  const meshes = [], surface = [];
  // 普通玻璃的透明像素在 q，染色玻璃通常在 qAlpha。只合并同材质且接触范围相同的面。
  // 窗格的连接状态可能不同，比较边界上的四个角，保留没有接上的端面。
  function glassFaces(st) {
    const id = String(st.id || '');
    const match = /^(?:Block\{)?(minecraft:(?:[a-z_]+_)?glass(?:_pane)?)(?=[}\[@]|$)/.exec(id);
    if (!match) return null;
    const material = match[1] + (id.match(/(?:color=|@)[a-z0-9_]+/) || [''])[0];
    const groups = new Map(), edges = new Set();
    for (const q of [st.q,st.qAlpha]) {
      if (!q) continue;
      const alpha = q === st.qAlpha;
      for (let i=0; i<q.length; i+=23) {
        let dir = -1, patch = '';
        for (let axis=0; axis<3; axis++) {
          const j=i+axis, p=q[j];
          if ((p!==0 && p!==1) || q[j+5]!==p || q[j+10]!==p || q[j+15]!==p) continue;
          dir=axis*2+p;
          const corners=[];
          for (let k=i; k<i+20; k+=5) corners.push(q[k+(axis+1)%3]+','+q[k+(axis+2)%3]);
          patch=corners.sort().join('|');
          edges.add(dir+':'+patch);
          break;
        }
        const key=alpha+':'+dir+':'+patch;
        if (!groups.has(key)) groups.set(key,{dir,patch,alpha,face:[]});
        groups.get(key).face.push(...q.slice(i,i+23));
      }
    }
    return {material,edges,groups};
  }
  const glass = model.states.map(st => st.cullBackFaces === true ? null : glassFaces(st));
  function transparentShell(state, q, a, dirs, pane) {
    if (pane) {
      for (const {face,dir,alpha,patch} of pane.groups.values()) shellFace(state,face,a,dir,alpha,patch);
    } else if (dirs.length===12) {
      const first=meshes.length;
      // 先画内壁，再画外壁。两层共用邻接剔除和剖切补面规则。
      for (const inner of [true,false]) dirs.forEach((dir,j) => {
        const start=j*23;
        if ((q[start+(dir>>1)]!==dir%2)===inner)
          shellFace(state,q.slice(start,start+23),a,dir,true);
      });
      for (let k=first;k<meshes.length;k++) meshes[k].pairedShell=true;
    } else {
      dirs.forEach((dir,j) => shellFace(state,q.slice(j*23,j*23+23),a,dir,true));
    }
  }

  // 内部顶面只在剖切层出现。dir=-1 为窗格内部的可见侧壁。
  function shellFace(state, face, a, dir, alpha, patch) {
    const [w,h,d]=size, stride=w*d;
    const delta=[-1,1,-stride,stride,-w,w];
    const offsets=new Float32Array(a.length);
    const axis=dir>>1, edge=dir<0 ? -1 : dir%2 ? size[axis]-1 : 0;
    const levels=new Uint32Array(h+1), caps=new Map();
    const opposite=(dir^1)+':'+patch;
    let n=0;
    for (let k=0; k<a.length; k+=3) {
      const x=a[k], y=a[k+1], z=a[k+2];
      if (dir>=0 && a[k+axis]!==edge) {
        const other=grid[y*stride+z*w+x+delta[dir]];
        const joined = patch!==undefined
          ? glass[other]?.material===glass[state].material && glass[other].edges.has(opposite)
          : other===state;
        if (joined) {
          if (dir===3) {
            if (!caps.has(y+1)) caps.set(y+1,[]);
            caps.get(y+1).push(x,y,z);
          }
          continue;
        }
      }
      offsets[n++]=x; offsets[n++]=y; offsets[n++]=z;
      levels[y+1]++;
    }
    if (n) {
      for (let y=1; y<=h; y++) levels[y]+=levels[y-1];
      const m=makeMesh(face,offsets.subarray(0,n));
      m.levels=levels;
      m.translucent=alpha;
      m.cull=true;
      meshes.push(m);
      surface.push(m);
    }
    for (const [layer,coords] of caps) {
      const cap=makeMesh(face,new Float32Array(coords));
      cap.translucent=alpha;
      cap.cull=true;
      cap.capLayer=layer;
      meshes.push(cap);
    }
  }
  const cubes = model.states.map(st => st.cullBackFaces === true ? null : cubeFaces(st));
  const cooling=model.motion?.fluids?.water && model.motion.fluids.lava
    ? {blocks:new Map(),models:coolingModels(model,cubes,pixels)} : null;
  const registryName=id=>String(id || '').match(/[\w.-]+:[\w./-]+/)?.[0] || String(id || '');
  const names=model.states.map(st=>registryName(st.id));
  // 导出器写入的中文名/英文名；旧导出没有这两个字段时前端仍只显示注册名。
  const displayNames=new Map();
  function rememberName(id,zh,en) {
    if (!id) return;
    const value=displayNames.get(id) || {zh:'',en:''};
    if (!value.zh && zh) value.zh=String(zh).trim();
    if (!value.en && en) value.en=String(en).trim();
    displayNames.set(id,value);
  }
  for (const st of model.states || []) rememberName(registryName(st.id), st.name, st.englishName);
  for (const e of model.entities || []) rememberName(registryName(e.type), e.name, e.englishName);
  const exterior=[], interfaces=[], tops=new Map();
  function visibleFaces(state,q,a,dirs) {
    const [w,h,d]=size, stride=w*d;
    const delta=[-1,1,-stride,stride,-w,w];
    const out=new Float32Array(a.length);
    // 同一临时数组两端分别存外露面和异材质交界面，不为相同材料的内面分配显存。
    const faces=Array.from({length:6},()=>[]);
    dirs.forEach((dir,j)=>faces[dir].push(...q.subarray(j*23,j*23+23)));
    tops.set(state,faces[3]);
    for (let dir=0; dir<6; dir++) {
      const axis=dir>>1, edge=dir%2 ? size[axis]-1 : 0;
      let n=0, tail=out.length;
      for (let k=0; k<a.length; k+=3) {
        const x=a[k], y=a[k+1], z=a[k+2];
        const other=a[k+axis]===edge ? -1 : grid[y*stride+z*w+x+delta[dir]];
        if (other>=0 && cubes[other]) {
          if (names[other]===names[state]) continue;
          tail-=3;
          out[tail]=x; out[tail+1]=y; out[tail+2]=z;
        } else {
          out[n++]=x; out[n++]=y; out[n++]=z;
        }
      }
      const face=faces[dir];
      if (n) bucketFaces(face,out.subarray(0,n),dir,exterior);
      if (tail<out.length) bucketFaces(face,out.subarray(tail),dir,interfaces);
    }
  }
  // 大批次如果横跨整座建筑，单个包围盒几乎总在视野内。沿最长轴稳定划分，
  // 保留每个子批次的层序。小批次继续合并绘制，限制远景的提交次数。
  function spatialBatches(a,quads,emit,depth=0) {
    const count=a.length/3;
    if (count<256 || count*quads<=(quads===1?4096:2048) || depth>=7) return emit(a);
    const b=bounds(a,3);
    let axis=0;
    for (let j=1;j<3;j++) if (b[j+3]-b[j]>b[axis+3]-b[axis]) axis=j;
    if (b[axis+3]-b[axis]<24) return emit(a);
    const mid=(b[axis+3]+b[axis])*.5;
    let split=0;
    for (let k=axis;k<a.length;k+=3) if (a[k]<mid) split+=3;
    if (!split || split===a.length) return emit(a);
    const out=new Float32Array(a.length);
    let lo=0,hi=split;
    for (let k=0;k<a.length;k+=3) {
      const left=a[k+axis]<mid, start=left?lo:hi;
      if (left) lo+=3; else hi+=3;
      out[start]=a[k];out[start+1]=a[k+1];out[start+2]=a[k+2];
    }
    spatialBatches(out.subarray(0,split),quads,emit,depth+1);
    spatialBatches(out.subarray(split),quads,emit,depth+1);
  }
  function bucketFaces(face,out,dir,batch) {
    spatialBatches(out,face.length/23,part=>uploadFaces(face,part,dir,batch));
  }
  function uploadFaces(face,out,dir,batch) {
    if (mergeCubeBatch(face,out,batch)) return;
    const n=out.length, axis=dir>>1;
    // 依外法线方向分桶。相机移动后按坐标截取朝向相机的实例前缀，无需重传。
    const edgeCount=size[axis], counts=new Uint32Array(edgeCount+1);
    const bucket=k=>dir%2 ? out[k+axis] : edgeCount-1-out[k+axis];
    for (let k=0; k<n; k+=3) counts[bucket(k)+1]++;
    for (let k=1; k<=edgeCount; k++) counts[k]+=counts[k-1];
    // 格坐标是非负整数。常规尺寸用 16 位坐标，保留超大结构的浮点路径。
    const sorted=size.every(dim=>dim<=65536) ? new Uint16Array(n) : new Float32Array(n);
    for (let k=0; k<n; k+=3) {
      let l=3*counts[bucket(k)]++;
      sorted[l]=out[k]; sorted[l+1]=out[k+1]; sorted[l+2]=out[k+2];
    }
    const m=makeMesh(face,sorted);
    m.dir=dir;
    m.counts=counts;
    batch.push(m);
  }
  for (let i=0; i<model.states.length; i++) {
    const st=model.states[i], a=model.instances[i];
    // 上传后会释放顶点，只保留每种状态的局部边界，台阶和花草按模型高度拾取。
    const box=[Infinity,Infinity,Infinity,-Infinity,-Infinity,-Infinity];
    for (const q of [st.q,st.qAlpha]) {
      if (!q) continue;
      for (let j=0; j<q.length; j+=23) for (let v=j; v<j+20; v+=5) {
        for (let axis=0; axis<3; axis++) {
          box[axis]=Math.min(box[axis],q[v+axis]);
          box[axis+3]=Math.max(box[axis+3],q[v+axis]);
        }
      }
    }
    st.pickBox=Number.isFinite(box[0]) ? box : [0,0,0,1,1,1];
    if (!a.length) continue;
    const shell=glass[i] ? null : cubeFaces(st,true);
    if (glass[i] || shell) {
      transparentShell(i,st.qAlpha,a,shell,glass[i]);
      st.q=st.qAlpha=null;
      continue;
    }
    if (cubes[i]) {
      visibleFaces(i,st.q,a,cubes[i]);
      st.q=st.qAlpha=null;
      continue;
    }
    // 坐标按层排列。剖切时直接截断实例数，不再把上方所有方块送进 GPU。
    function layerCounts(part) {
      const levels=new Uint32Array(size[1]+1);
      for (let k=1;k<part.length;k+=3) levels[part[k]+1]++;
      for (let y=1;y<levels.length;y++) levels[y]+=levels[y-1];
      return levels;
    }
    let allLevels;
    for (const q of [st.q,st.qAlpha]) {
      if (!q || !q.length) continue;
      const groups=/^Block\{minecraft:chorus_(flower|plant)\}/.test(st.id)
          ? [[q,true]] : faceGroups(q);
      for (const [faces,cull] of groups) {
        const parts=[];
        if (q===st.q) spatialBatches(a,faces.length/23,part=>parts.push(part));
        const offsets=parts.length>1 ? new Float32Array(a.length) : a;
        const ranges=[];
        if (parts.length>1) {
          // 各分区共用一份模型和坐标缓冲，相邻的可见区间仍能一次提交。
          let start=0;
          for (const part of parts) {
            offsets.set(part,start);
            ranges.push({first:start/3,levels:layerCounts(part),
              box:bounds(part,3).map((v,j)=>v+box[j])});
            start+=part.length;
          }
        }
        const m=makeMesh(faces,offsets);
        m.translucent=q!==st.q;
        m.cull=cull || st.cullBackFaces === true;
        if (ranges.length) m.ranges=ranges;
        else m.levels=(allLevels??=layerCounts(a));
        meshes.push(m);
        if (ranges.length || m.translucent || m.cull || !mergeSmall(faces,a)) surface.push(m);
      }
    }
    st.q=st.qAlpha=null;
  }
  for (const [batch,pool] of cubePools) flushCubePool(pool,batch);
  cubePools.clear();
  const section=meshes.concat(exterior);
  const through=section.concat(interfaces);
  surface.push(...exterior);
  const amounts=terrainCounts || model.instances.map(a=>a.length/3);
  for (const i of model.hidden) amounts[grid[i]-model.states.length]++;
  model.instances=null;
  // 额外几何不按方块分层，仍按顶点位置裁切。
  glass.length=0; // 释放已上传的窗格面和连接索引。
  if (used) surface.push(makeMesh(small.subarray(0,used),origin));
  small=null;
  // 绝对坐标的额外几何
  const extraMeshes = [];
  for (const group of [[model.extra, false], [model.extraAlpha, true]]) {
    if (!group[0] || !group[0].length) continue;
    const mesh = makeMesh(group[0], origin);
    mesh.translucent = group[1];
    extraMeshes.push(mesh);
  }
  // 生物实体单独一份网格，默认不显示，由工具栏开关控制
  const entityMeshes = [];
  for (const group of [[model.entityExtra, false], [model.entityAlpha, true]]) {
    if (!group[0] || !group[0].length) continue;
    const mesh = makeMesh(group[0], origin);
    mesh.translucent = group[1];
    entityMeshes.push(mesh);
  }

  // 1.14.4 固定管线实体兜底：离屏渲染图作为始终朝向相机的公告板
  const entitySprites = model.entitySprites || [];
  // 常显装饰（画作贴片）排在前面，关闭生物时仅绘制这部分索引。
  entitySprites.sort((a,b) => Number(!!b[9]) - Number(!!a[9]));
  const spriteDecorations = entitySprites.filter(s => !!s[9]).length;
  const decorationKeys = new Set();
  for (const s of entitySprites) if (s[9]) decorationKeys.add(s[0]+','+s[1]+','+s[2]);
  let spriteVao = null, spriteVbo = null, spriteData = null;
  if (entitySprites.length) {
    spriteData = new Float32Array(entitySprites.length * 6 * 8);
    spriteVao = gl.createVertexArray();
    spriteVbo = gl.createBuffer();
    gl.bindVertexArray(spriteVao);
    gl.bindBuffer(gl.ARRAY_BUFFER, spriteVbo);
    gl.bufferData(gl.ARRAY_BUFFER, spriteData.byteLength, gl.DYNAMIC_DRAW);
    gl.enableVertexAttribArray(loc.pos);
    gl.vertexAttribPointer(loc.pos, 3, gl.FLOAT, false, 32, 0);
    gl.enableVertexAttribArray(loc.uv);
    gl.vertexAttribPointer(loc.uv, 2, gl.FLOAT, false, 32, 12);
    gl.enableVertexAttribArray(loc.col);
    gl.vertexAttribPointer(loc.col, 3, gl.FLOAT, false, 32, 20);
    gl.bindVertexArray(null);
  }

  // 展示生物属于方块本身，不受工具栏「生物」开关控制。
  const displays = [];
  for (const group of model.motion?.spawners || []) {
    const offsets = new Float32Array(group.offsets);
    group.angle = 0;
    for (const q of [group.q, group.qAlpha]) {
      if (!q?.length) continue;
      inset(q);
      const mesh = makeMesh(q, offsets);
      // 旋转过程中四角可能越出未旋转的包围盒。
      const centers=bounds(offsets,3);
      const radius=Math.hypot(...[0,2].map(j=>Math.max(
          centers[j]+.5-mesh.box[j],mesh.box[j+3]-centers[j+3]-.5)));
      for (const axis of [0,2]) {
        mesh.box[axis]=centers[axis]+.5-radius;
        mesh.box[axis+3]=centers[axis+3]+.5+radius;
      }
      mesh.translucent = q===group.qAlpha;
      mesh.group = group;
      displays.push(mesh);
    }
    group.q = group.qAlpha = group.offsets = null;
  }
  model.extra=model.extraAlpha=model.entityExtra=model.entityAlpha=model.entitySprites=null;
  // 第五字段标记的额外几何恢复为普通状态索引，供拾取和碰撞使用。
  const recorded = new Set(model.hidden);
  for (let i of model.hidden) grid[i]-=model.states.length;
  model.hidden=null;
  const region=terrainCounts ? terrainRenderer(model,cubes,cubeFaces,recorded,names,makeMesh,gl,outside) : null;

  // 只在切层变化时扫描切面一层。补上被上层遮住的顶面，复用每种材料的 VAO。
  const caps=new Map();
  let capKey='';
  function updateCaps() {
    const key=cutLayer+':'+xray;
    if (key===capKey) return;
    capKey=key;
    for (const m of caps.values()) m.offsets=0;
    if (!cutLayer || cutLayer>=size[1]) return;
    const w=size[0], stride=w*size[2], start=(cutLayer-1)*stride;
    const groups=new Map();
    for (let i=0;i<stride;i++) {
      const cell=start+i, id=grid[cell], above=grid[cell+stride];
      if (!tops.has(id) || !cubes[above] || recorded.has(cell) || recorded.has(cell+stride)) continue;
      if (xray && names[id]!==names[above]) continue; // 交界面已在透视批次中
      if (!groups.has(id)) groups.set(id,[]);
      groups.get(id).push(i%w,cutLayer-1,Math.floor(i/w));
    }
    for (const [id,coords] of groups) {
      let m=caps.get(id);
      if (!m) {
        const buffers=[];
        m=makeMesh(tops.get(id),origin,buffers);
        m.offsetBuffer=buffers[buffers.length-1];
        m.box=[0,0,0,...size];
        caps.set(id,m);
        section.push(m);
        through.push(m);
      }
      gl.bindBuffer(gl.ARRAY_BUFFER,m.offsetBuffer);
      gl.bufferData(gl.ARRAY_BUFFER,new Float32Array(coords),gl.DYNAMIC_DRAW);
      m.offsets=coords.length/3;
    }
  }

  // 图集
  const texture = gl.createTexture();
  gl.bindTexture(gl.TEXTURE_2D, texture);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, model.atlas.w, model.atlas.h, 0,
                gl.RGBA, gl.UNSIGNED_BYTE, pixels);
  pixels=null;

  // ===== 相机 =====
  // 竖屏时水平视野更窄，初始距离相应拉远，保证整个结构能完整入画
  const initAspect = (canvas.clientWidth || window.innerWidth || 1)
      / (canvas.clientHeight || window.innerHeight || 1);
  let yaw = -0.7, pitch = 0.6, dist = maxDim * Math.max(1.9, 1.25 / initAspect);
  // 带极光的结构从略低的视角打开，让光幕和主体同时入镜。地形仍使用原有取景。
  const scenicView=!region && model.sky?.profile?.aurora===true;
  const fieldOfView=scenicView ? 70*Math.PI/180 : Math.PI/4;
  if (scenicView) {
    pitch=-.22;
    dist*=.68;
  }
  const target = center.slice();
  if(region) {
    const start=terrainView(model);
    if(start) {
      target.splice(0,3,...start.target);
      dist=start.dist; yaw=start.yaw; pitch=start.pitch;
    } else {
      pitch=.68;
      const src=model.meta?.terrainSource;
      // 开放地表始终以俯视沙盘打开，狭长群系将镜头收至目标区域，周边地貌仍可拉远查看。
      if(src?.coverage!=null && src.coverage<60) {
        target[1]=Math.min(size[1]-1,src.focusY??target[1]);
        dist=maxDim*Math.max(.7,Math.sqrt(src.coverage/60)*1.4)*Math.max(1,.85/initAspect);
        pitch=.88;
      } else {
        target[1]=size[1]*.33;
        dist=maxDim*Math.max(1.96,1.45/initAspect);
      }
    }
  }

  // 自由视角：眼睛坐标 + 朝向角，与轨道相机来回切换
  let mode = 'orbit';
  const eye = [0, 0, 0];
  let fy = 0, fp = 0;
  let locked = false, mouseReleased = false, releasedLockAt = 0;
  let rafId = 0;
  let lastT = 0;
  const keys = new Set();
  // 自由视角飞行速度倍率，滚轮调节
  let flySpeed = 1.0;
  // 移动端自由视角虚拟摇杆
  let joyId = null, joyActive = false, joyX = 0, joyY = 0;

  function mat4() { return new Float32Array(16); }
  function perspective(out, fovy, aspect, near, far) {
    const f = 1 / Math.tan(fovy / 2), nf = 1 / (near - far);
    out.fill(0);
    out[0] = f / aspect; out[5] = f; out[10] = (far + near) * nf;
    out[11] = -1; out[14] = 2 * far * near * nf;
    return out;
  }
  function lookAt(out, eye, at, up) {
    let zx = eye[0] - at[0], zy = eye[1] - at[1], zz = eye[2] - at[2];
    let len = Math.hypot(zx, zy, zz) || 1;
    zx /= len; zy /= len; zz /= len;
    let xx = up[1] * zz - up[2] * zy, xy = up[2] * zx - up[0] * zz, xz = up[0] * zy - up[1] * zx;
    len = Math.hypot(xx, xy, xz) || 1;
    xx /= len; xy /= len; xz /= len;
    const yx = zy * xz - zz * xy, yy = zz * xx - zx * xz, yz = zx * xy - zy * xx;
    out[0] = xx; out[1] = yx; out[2] = zx; out[3] = 0;
    out[4] = xy; out[5] = yy; out[6] = zy; out[7] = 0;
    out[8] = xz; out[9] = yz; out[10] = zz; out[11] = 0;
    out[12] = -(xx * eye[0] + xy * eye[1] + xz * eye[2]);
    out[13] = -(yx * eye[0] + yy * eye[1] + yz * eye[2]);
    out[14] = -(zx * eye[0] + zy * eye[1] + zz * eye[2]);
    out[15] = 1;
    return out;
  }
  function multiply(out, a, b) {
    for (let i = 0; i < 4; i++) {
      for (let j = 0; j < 4; j++) {
        out[i * 4 + j] = a[j] * b[i * 4] + a[4 + j] * b[i * 4 + 1]
            + a[8 + j] * b[i * 4 + 2] + a[12 + j] * b[i * 4 + 3];
      }
    }
    return out;
  }

  function orbitEye() {
    const cp = Math.cos(pitch), sp = Math.sin(pitch);
    return [
      target[0] + dist * cp * Math.sin(yaw),
      target[1] + dist * sp,
      target[2] + dist * cp * Math.cos(yaw)
    ];
  }

  function viewDir() {
    const cp = Math.cos(fp), sp = Math.sin(fp);
    return [-cp * Math.sin(fy), sp, -cp * Math.cos(fy)];
  }

  // 轨道模式下眼睛绕着 target 转；自由模式下眼睛自己走，只能靠视线方向取景
  function camera() {
    if (mode === 'free') {
      const d = viewDir();
      return {eye: eye, at: [eye[0] + d[0], eye[1] + d[1], eye[2] + d[2]]};
    }
    return {eye: orbitEye(), at: target};
  }

  function setMode(next) {
    if (next === mode) return;
    hoverPoint=null;
    clearSelection();
    if (next === 'free') {
      const e = orbitEye();
      eye[0] = e[0]; eye[1] = e[1]; eye[2] = e[2];
      let dx = target[0] - e[0], dy = target[1] - e[1], dz = target[2] - e[2];
      const len = Math.hypot(dx, dy, dz) || 1;
      dx /= len; dy /= len; dz /= len;
      fp = Math.asin(Math.max(-1, Math.min(1, dy)));
      fy = Math.atan2(-dx, -dz);
      mode = 'free';
      mouseReleased = false;
      updateModeLabel();
      updateModeTitle();
      speedLabel.style.display = isTouch ? 'none' : 'inline';
      updateSpeedLabel();
    } else {
      mode = 'orbit';
      keys.clear();
      mouseReleased = false;
      if (document.pointerLockElement) document.exitPointerLock();
      updateModeLabel();
      updateModeTitle();
      speedLabel.style.display = 'none';
    }
    updateStick();
    draw();
  }

  function moveFree(dt) {
    let speed = (region ? 12 : maxDim * 0.55) * flySpeed * dt;
    const shift = keys.has('ShiftLeft') || keys.has('ShiftRight');
    const moving = keys.has('KeyW') || keys.has('KeyA') || keys.has('KeyS') || keys.has('KeyD');
    if (shift && moving) speed *= 3;
    const d = viewDir();
    const rx = Math.cos(fy), rz = -Math.sin(fy);
    let mx = 0, my = 0, mz = 0;
    if (keys.has('KeyW') || keys.has('ArrowUp')) { mx += d[0]; my += d[1]; mz += d[2]; }
    if (keys.has('KeyS') || keys.has('ArrowDown')) { mx -= d[0]; my -= d[1]; mz -= d[2]; }
    if (keys.has('KeyD') || keys.has('ArrowRight')) { mx += rx; mz += rz; }
    if (keys.has('KeyA') || keys.has('ArrowLeft')) { mx -= rx; mz -= rz; }
    my+=liftDirection;
    if (keys.has('Space')) my += 1;
    if (shift && !moving) my -= 1;
    // 摇杆：向上推沿视线方向前进（抬头/低头时自然升降），左右为平移
    if (joyActive) {
      mx += d[0] * -joyY + rx * joyX;
      my += d[1] * -joyY;
      mz += d[2] * -joyY + rz * joyX;
    }
    const len = Math.hypot(mx, my, mz);
    if (len < 1e-4) return;
    const analog = joyActive ? Math.min(1, len) : 1;
    speed *= analog;
    const step = [mx / len * speed, my / len * speed, mz / len * speed];
    if (noclip) {
      eye[0] += step[0]; eye[1] += step[1]; eye[2] += step[2];
      return;
    }
    moveCamera(eye,step);
  }

  function cutPlane() {
    if (cutLayer <= 0) return -1;
    return cutLayer >= size[1] ? 1.0e9 : cutLayer;
  }

  // 相机有少量厚度，避免近平面穿墙。旧导出没有碰撞数据时退回模型范围。
  const radius=.12, fullBox=[0,0,0,1,1,1];
  const before=[0,0,0], after=[0,0,0];
  const cameraShapes=model.states.map((st,i)=>{
    const id=names[i];
    if (st.translucent || /(?:^|[:_/])(?:glass_pane|thin_glass|door|trap_?door|fence_gate)$/.test(id)) return [];
    const boxes=st.collision===true ? fullBox :
        Array.isArray(st.collision) && st.collision.length%6===0 && st.collision.every(Number.isFinite)
        ? st.collision : st.pickBox;
    // 栅栏等形状会越过所在格，在相邻格中也要检测。
    for (let j=0;j<boxes.length;j+=6) for (let k=0;k<3;k++) {
      before[k]=Math.max(before[k],boxes[j+k+3]-1);
      after[k]=Math.max(after[k],-boxes[j+k]);
    }
    return boxes;
  });

  // 扫过整段路径，逐轴截到最近表面。允许沿墙滑动，关穿墙时已在墙内也能离开。
  function moveCamera(p,step) {
    if (!cutLayer) {
      for (let a=0;a<3;a++) p[a]+=step[a];
      return;
    }
    const span=Math.max(...step.map(Math.abs));
    const diagonal=step.filter(n=>Math.abs(n)>1e-7).length>1;
    const parts=diagonal ? Math.min(256,Math.max(1,Math.ceil(span/.25))) : 1;
    const delta=step.map(n=>n/parts);
    const lo=[0,0,0], hi=[0,0,0], cell=[0,0,0];
    for (let part=0;part<parts;part++) for (let axis=0;axis<3;axis++) {
      const d=delta[axis];
      if (!d) continue;
      const u=(axis+1)%3, v=(axis+2)%3;
      let end=p[axis]+d;
      for (let k=0;k<3;k++) {
        const b=k===axis ? end : p[k];
        lo[k]=Math.max(0,Math.floor(Math.min(p[k],b)-radius-before[k]));
        hi[k]=Math.min((k===1 ? cutLayer : size[k])-1,Math.floor(Math.max(p[k],b)+radius+after[k]));
      }
      for (cell[1]=lo[1];cell[1]<=hi[1];cell[1]++)
      for (cell[2]=lo[2];cell[2]<=hi[2];cell[2]++)
      for (cell[0]=lo[0];cell[0]<=hi[0];cell[0]++) {
        const index=(cell[1]*size[2]+cell[2])*size[0]+cell[0];
        const boxes=cooling?.blocks.has(index) ? fullBox : cameraShapes[grid[index]];
        if (!boxes) continue;
        for (let j=0;j<boxes.length;j+=6) {
          if (p[u]<=cell[u]+boxes[j+u]-radius || p[u]>=cell[u]+boxes[j+3+u]+radius ||
              p[v]<=cell[v]+boxes[j+v]-radius || p[v]>=cell[v]+boxes[j+3+v]+radius) continue;
          if (d>0) {
            const face=cell[axis]+boxes[j+axis]-radius;
            if (p[axis]<=face && face<end) end=face;
          } else {
            const face=cell[axis]+boxes[j+3+axis]+radius;
            if (p[axis]>=face && face>end) end=face;
          }
        }
      }
      p[axis]=end;
    }
  }

  // 背面可见性与相机通行规则分开。进入完整立方体后要能看见内壁。
  function insideCube(p) {
    const x=Math.floor(p[0]), y=Math.floor(p[1]), z=Math.floor(p[2]);
    return x>=0 && x<size[0] && y>=0 && y<cutLayer && z>=0 && z<size[2] &&
        !!cubes[grid[(y*size[2]+z)*size[0]+x]];
  }

  // 同一刷新周期内的旋转、缩放、摇杆和剖切请求合为一次绘制。
  let interacting=false, settle=0;
  function draw() {
    if (!rafId) rafId=requestAnimationFrame(frame);
  }
  function motion() {
    // 只有真实操作才延长低分辨率窗口，动画帧不会阻止静止后恢复清晰度。
    if (isTouch || largeScene) {
      interacting=true;
      clearTimeout(settle);
      settle=setTimeout(()=>{interacting=false;draw()},180);
    }
    if (hoverPoint && !locked && !dragging && !rightLook) hoverAt(hoverPoint);
    draw();
  }
  function frame(t) {
    rafId=0;
    if (mode==='free' && (keys.size || joyActive || liftDirection)) {
      moveFree(lastT ? Math.min((t-lastT)/1000,0.1) : 0.016);
      lastT=t;
      motion();
    } else lastT=0;
    const fast=interacting && (isTouch || largeScene);
    if (animateDisplays?.(t)) draw();
    render(fast);
  }

  let cutLayer = size[1];
  let xray = false;
  let noclip = false;
  let showEntities = false;
  function render(fast) {
    const cw=canvas.clientWidth, ch=canvas.clientHeight;
    if (!cw || !ch) return;
    // 高分屏仅在操作时限制像素量。停止后恢复原有清晰度，拾取始终使用 CSS 坐标。
    const budget=fast ? (isTouch ? 520000 : 1600000) : (isTouch && largeScene ? 1600000 : Infinity);
    const dpr=Math.min(window.devicePixelRatio||1,fast ? 1.25 : 2,Math.sqrt(budget/(cw*ch)));
    const w=Math.max(1,Math.floor(cw*dpr));
    const h=Math.max(1,Math.floor(ch*dpr));
    if (canvas.width !== w || canvas.height !== h) {
      canvas.width = w; canvas.height = h;
    }
    gl.viewport(0, 0, w, h);
    applyLighting();
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    gl.enable(gl.DEPTH_TEST);
    gl.depthFunc(gl.LEQUAL);
    gl.disable(gl.CULL_FACE);

    const proj = perspective(mat4(), fieldOfView, cw / ch, 0.1, maxDim * 12);
    const cam = camera();
    gl.uniform3fv(loc.camera,cam.eye);
    const underground=region && model.meta?.terrainSource?.view==='cave' && mode==='free'
        && dimension===0 && sunlight.checked && cam.eye.every((v,i)=>v>=0 && v<size[i]) && cam.eye[1]<cutLayer;
    gl.uniform1i(loc.cave,underground?1:0);
    if (dimension===1) {
      // 远距离总览时降低雾的密度，避免整座结构沉入雾中。
      const [x,y,z]=cam.eye;
      const reach=Math.hypot(x-center[0],y-center[1],z-center[2]);
      gl.uniform1f(loc.fogRange,Math.max(96,maxDim*1.45,reach*2.15));
    }
    updateEntitySprites(cam);
    const view = lookAt(mat4(), cam.eye, cam.at, [0, 1, 0]);
    const vp = multiply(mat4(), proj, view);
    gl.uniformMatrix4fv(loc.vp, false, vp);
    if (sunlight.checked) {
      gl.uniformMatrix3fv(loc.rays,false,[
        view[0]/proj[0],view[4]/proj[0],view[8]/proj[0],
        view[1]/proj[5],view[5]/proj[5],view[9]/proj[5],
        -view[2],-view[6],-view[10]
      ]);
      gl.uniform1f(loc.blockMode,-2);
      gl.disable(gl.DEPTH_TEST);
      gl.drawArrays(gl.TRIANGLES,0,3);
      if (!underground && followSource && skyType===0 && sampleSky(minutes).stars>0)
        drawStarField(sampleSky(minutes).starAngle);
      gl.enable(gl.DEPTH_TEST);
    }
    drawOutline(vp,cw,ch);
    // 视锥的六个平面。包围盒整体在任一平面外时才跳过，允许跨边界的模型。
    let plane=0;
    for (let i=0; i<3; i++) for (let s=-1; s<=1; s+=2) {
      for (let j=0; j<16; j+=4) planes[plane++]=vp[j+3]+s*vp[j+i];
    }
    // 满层时不裁切：模型覆盖层常比方块高一点点（如 y=4.0006），
    // 直接用 size[1] 当切面会把最顶上那层贴图整片丢掉
    gl.uniform1f(loc.cut, cutPlane());
    gl.uniform1f(loc.cutLayer, cutLayer);
    gl.uniform1i(loc.tex, 0);
    gl.activeTexture(gl.TEXTURE0);
    gl.bindTexture(gl.TEXTURE_2D, texture);

    // 不透明 / 镂空：直接写深度
    gl.disable(gl.BLEND);
    gl.depthMask(true);
    if (xray) {
      // 透视模式：全部半透明且不写深度，建筑内部的方块也能透出来看
      gl.enable(gl.BLEND);
      gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
      gl.depthMask(false);
      gl.uniform1f(loc.alpha, 0.22);
    } else {
      gl.uniform1f(loc.alpha, 1.0);
    }
    if(!region) updateCaps();
    const base = xray ? through : cutLayer<size[1] ? section : surface;
    const batch = region ? base.concat(region(cutLayer,xray,isTouch)) : base;
    const insideSolid=!xray && insideCube(cam.eye);
    drawPass(false,batch,cam.eye,insideSolid);
    // 半透明：最后画，关掉深度写入；透视模式下也要一起变淡，别留一层实心壳
    gl.enable(gl.BLEND);
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
    gl.depthMask(false);
    gl.uniform1f(loc.alpha, xray ? 0.22 : 1.0);
    drawPass(true,batch,cam.eye);
    drawMarks(vp);
    gl.depthMask(true);
    gl.disable(gl.BLEND);
    countFrame(performance.now());
  }

  function updateEntitySprites(cam) {
    if (!spriteVao || (!showEntities && !spriteDecorations)) return;
    let fx = cam.at[0] - cam.eye[0], fz = cam.at[2] - cam.eye[2];
    const fl = Math.hypot(fx, fz) || 1;
    fx /= fl; fz /= fl;
    const rx = -fz, rz = fx;
    let p = 0;
    function put(x, y, z, u, v) {
      spriteData[p++] = x; spriteData[p++] = y; spriteData[p++] = z;
      spriteData[p++] = u; spriteData[p++] = v;
      spriteData[p++] = 1; spriteData[p++] = 1; spriteData[p++] = 1;
    }
    for (const s of entitySprites) {
      const cx=s[0], y=s[1], cz=s[2], hw=s[3]/2, hh=s[4];
      const xl=cx-rx*hw, zl=cz-rz*hw, xr=cx+rx*hw, zr=cz+rz*hw;
      put(xl, y, zl, s[5], s[8]); put(xr, y, zr, s[7], s[8]); put(xr, y+hh, zr, s[7], s[6]);
      put(xl, y, zl, s[5], s[8]); put(xr, y+hh, zr, s[7], s[6]); put(xl, y+hh, zl, s[5], s[6]);
    }
    gl.bindBuffer(gl.ARRAY_BUFFER, spriteVbo);
    gl.bufferSubData(gl.ARRAY_BUFFER, 0, spriteData);
  }

  const planes=new Float32Array(24);
  function outside(b) {
    for (let i=0; i<24; i+=4) {
      let d=planes[i+3];
      for (let k=0; k<3; k++) {
        const v=planes[i+k];
        d+=v*b[v<0 ? k : k+3];
      }
      if (d < -0.001) return true;
    }
    return false;
  }
  function drawRanges(m) {
    let first=0,end=0;
    function submit() {
      if (end<=first) return;
      if (first!==(m.first||0)) {
        gl.bindBuffer(gl.ARRAY_BUFFER,m.offsetBuffer);
        gl.vertexAttribPointer(loc.off,3,gl.FLOAT,false,0,first*12);
        m.first=first;
      }
      gl.drawElementsInstanced(gl.TRIANGLES,m.count,m.type,0,end-first);
    }
    for (const part of m.ranges) {
      const n=part.levels[cutLayer];
      if (!n || outside(part.box)) continue;
      if (part.first!==end) {
        submit();
        first=part.first;
      }
      end=part.first+n;
    }
    submit();
  }
  function drawPass(translucent,batch,eye,insideSolid=false) {
    gl.uniform1f(loc.blockMode, 1.0);
    let culling=false, shellDepth=false;
    for (const m of batch) {
      if (!cutLayer || (m.capLayer && m.capLayer!==cutLayer)) continue;
      if (m.counts && (m.box[1]>cutLayer || (m.box[1]===cutLayer && m.dir!==3))) continue;
      if (m.translucent !== translucent || outside(m.box)) continue;
      let count=m.levels ? m.levels[cutLayer] : m.offsets;
      if (m.counts && !insideSolid) {
        const axis=m.dir>>1, d=m.dir%2 ? eye[axis] : size[axis]-eye[axis];
        if (d<1) continue;
        count=m.counts[Math.min(size[axis],Math.floor(d))-1];
      }
      // 向上的面按高度升序排列，截到切面即可，避免提交已切掉的屋顶。
      if (m.dir===3 && cutLayer<size[1]) count=Math.min(count,m.counts[cutLayer-1]);
      if (!count) continue;
      // 双层壳的近壁遮住远壁，防止另一侧的阶梯穿过表面。透视模式仍可看穿。
      const depth=!!m.pairedShell && !xray;
      if (depth!==shellDepth) {
        gl.depthMask(depth);
        shellDepth=depth;
      }
      const cull=!!m.cull;
      if (cull!==culling) {
        if (cull) gl.enable(gl.CULL_FACE);
        else gl.disable(gl.CULL_FACE);
        culling=cull;
      }
      gl.bindVertexArray(m.vao);
      if (m.ranges) drawRanges(m);
      else gl.drawElementsInstanced(gl.TRIANGLES, m.count, m.type, 0, count);
    }
    if (shellDepth) gl.depthMask(false);
    if (culling) gl.disable(gl.CULL_FACE);
    if (displays.length) {
      gl.uniform1f(loc.blockMode, 2.0);
      for (const m of displays) {
        if (m.translucent !== translucent || outside(m.box)) continue;
        const angle = m.group.angle;
        gl.uniform2f(loc.spin, Math.cos(angle), Math.sin(angle));
        gl.bindVertexArray(m.vao);
        gl.drawElementsInstanced(gl.TRIANGLES, m.count, m.type, 0, m.offsets);
      }
    }
    gl.uniform1f(loc.blockMode, 0.0);
    for (const m of extraMeshes) {
      if (m.translucent !== translucent || m.box[1]>=cutPlane() || outside(m.box)) continue;
      m.ensure?.();
      if (!m.count) continue;
      gl.bindVertexArray(m.vao);
      gl.drawElementsInstanced(gl.TRIANGLES, m.count, m.type, 0, 1);
    }
    if (showEntities) {
      for (const m of entityMeshes) {
        if (!m.count || m.translucent !== translucent || m.box[1]>=cutPlane() || outside(m.box)) continue;
        gl.bindVertexArray(m.vao);
        gl.drawElementsInstanced(gl.TRIANGLES, m.count, m.type, 0, 1);
      }
    }
    if (translucent && spriteVao) {
      // 生物关闭时只绘制排在前面的常显装饰（画作）贴片，其余贴片随开关隐藏。
      const count = showEntities ? entitySprites.length : spriteDecorations;
      if (count > 0) {
        gl.bindVertexArray(spriteVao);
        gl.drawArrays(gl.TRIANGLES, 0, count * 6);
      }
    }
    gl.bindVertexArray(null);
  }

  // ===== 交互 =====
  let dragging = 0, lastX = 0, lastY = 0, moved = 0;
  let lastTouchTime = 0;
  let hoverPoint=null, hoverFrame=0, rightLook=false, lockWanted=false;
  function hoverAt(e) {
    if (!drawer.hidden) return;
    hoverPoint={clientX:e.clientX,clientY:e.clientY};
    if (hoverFrame) return;
    hoverFrame=requestAnimationFrame(()=>{
      hoverFrame=0;
      if (hoverPoint && !dragging && !locked && !rightLook) pick(hoverPoint,false);
    });
  }
  canvas.addEventListener('mouseleave',()=>{ if (!rightLook) hoverPoint=null; });
  function endRightLook() {
    if (!rightLook) return;
    rightLook=false;
    lockWanted=false;
    if (document.pointerLockElement===canvas) document.exitPointerLock();
    else if (hoverPoint) hoverAt(hoverPoint);
  }
  canvas.addEventListener('contextmenu', e => e.preventDefault());
  canvas.addEventListener('mousedown', e => {
    if (Date.now() - lastTouchTime < 700) return;
    if (mode === 'free') {
      if (e.button===0) clearTimeout(followTimer);
      if (e.button===2 && !locked && !rightLook) {
        e.preventDefault();
        hoverPoint={clientX:e.clientX,clientY:e.clientY};
        rightLook=true;
        clearSelection();
        lockPointer();
      }
      return;
    }
    dragging = e.button === 2 || e.shiftKey ? 2 : 1;
    lastX = e.clientX; lastY = e.clientY; moved = 0;
  });
  canvas.addEventListener('click', e => {
    if (mode==='free' && !locked && !rightLook && e.detail<2 && Date.now()-lastTouchTime>=700) pick(e);
  });
  canvas.addEventListener('dblclick', e => {
    if (mode!=='free' || locked || isTouch) return;
    e.preventDefault();
    clearSelection();
    lockPointer();
  });
  window.addEventListener('mouseup', e => {
    if (e.button===2) endRightLook();
    if (mode==='orbit' && e.target===canvas && moved>=4) hoverAt(e);
    if (mode === 'orbit' && e.button===0 && dragging === 1 && moved < 4) pick(e);
    dragging = 0;
  });
  window.addEventListener('mousemove', e => {
    if (mode === 'free') {
      if (rightLook && !(e.buttons&2) && !locked) endRightLook();
      if (!locked && !rightLook) {
        if (e.target===canvas && !e.buttons) hoverAt(e);
        return;
      }
      fy -= e.movementX * 0.0025;
      fp = Math.max(-1.54, Math.min(1.54, fp - e.movementY * 0.0025));
      motion();
      return;
    }
    if (!dragging) {
      if (e.target===canvas && !e.buttons && Date.now()-lastTouchTime>=700) hoverAt(e);
      return;
    }
    const dx = e.clientX - lastX, dy = e.clientY - lastY;
    moved += Math.abs(dx) + Math.abs(dy);
    lastX = e.clientX; lastY = e.clientY;
    if (dragging === 1) {
      yaw -= dx * 0.006;
      pitch = Math.max(-1.5, Math.min(1.5, pitch + dy * 0.006));
    } else {
      // 右键/Shift 拖动平移取景中心
      const eye0 = orbitEye();
      let fx = target[0] - eye0[0], fy0 = target[1] - eye0[1], fz = target[2] - eye0[2];
      const fl = Math.hypot(fx, fy0, fz) || 1;
      fx /= fl; fy0 /= fl; fz /= fl;
      let rx = -fz, rz = fx;
      const rl = Math.hypot(rx, rz) || 1;
      rx /= rl; rz /= rl;
      const scale = dist * 0.0016;
      target[0] -= (rx * dx - fx * dy) * scale;
      target[2] -= (rz * dx - fz * dy) * scale;
    }
    motion();
  });
  canvas.addEventListener('wheel', e => {
    e.preventDefault();
    if (mode === 'free') {
      // 自由视角：滚轮调飞行速度（锁定鼠标时也能用），想挪位置用 WASD
      flySpeed = Math.max(.01, Math.min(8, flySpeed * Math.exp(-e.deltaY * 0.0015)));
      updateSpeedLabel();
      return;
    }
    dist = Math.max((savedView || region) ? 1 : maxDim * 0.25, Math.min(maxDim * 8, dist * Math.exp(e.deltaY * 0.0012)));
    motion();
  }, {passive: false});

  // ===== 触摸交互（移动端） =====
  let touchCount = 0, tLastX = 0, tLastY = 0, tMoved = 0, tStartT = 0;
  let tPinchDist = 0, tMidX = 0, tMidY = 0, tTapOkay = false;
  // 只统计落在画布上的触点，避免左下摇杆的手指干扰视角手势
  function canvasTouches(e) {
    const out = [];
    for (const t of e.touches) if (t.target === canvas) out.push(t);
    return out;
  }
  function pinchInfo(list) {
    const a = list[0], b = list[1];
    return {
      dist: Math.hypot(b.clientX - a.clientX, b.clientY - a.clientY) || 1,
      mx: (a.clientX + b.clientX) / 2,
      my: (a.clientY + b.clientY) / 2
    };
  }
  // 双指拖动平移取景中心（和右键拖动一致）
  function panBy(dx, dy) {
    const eye0 = orbitEye();
    let fx = target[0] - eye0[0], fy0 = target[1] - eye0[1], fz = target[2] - eye0[2];
    const fl = Math.hypot(fx, fy0, fz) || 1;
    fx /= fl; fy0 /= fl; fz /= fl;
    let rx = -fz, rz = fx;
    const rl = Math.hypot(rx, rz) || 1;
    rx /= rl; rz /= rl;
    const scale = dist * 0.0016;
    target[0] -= (rx * dx - fx * dy) * scale;
    target[2] -= (rz * dx - fz * dy) * scale;
  }
  canvas.addEventListener('touchstart', e => {
    e.preventDefault();
    lastTouchTime = Date.now();
    const own = canvasTouches(e);
    if (own.length === 1) {
      const t = own[0];
      touchCount = 1;
      tLastX = t.clientX; tLastY = t.clientY;
      tMoved = 0;
      tStartT = performance.now();
      tTapOkay = mode === 'orbit';
    } else if (own.length >= 2) {
      touchCount = 2;
      tTapOkay = false;
      tMoved = 100;
      const p = pinchInfo(own);
      tPinchDist = p.dist; tMidX = p.mx; tMidY = p.my;
    }
  }, {passive: false});
  canvas.addEventListener('touchmove', e => {
    e.preventDefault();
    lastTouchTime = Date.now();
    const own = canvasTouches(e);
    if (own.length === 1 && touchCount === 1) {
      const t = own[0];
      const dx = t.clientX - tLastX, dy = t.clientY - tLastY;
      tMoved += Math.abs(dx) + Math.abs(dy);
      tLastX = t.clientX; tLastY = t.clientY;
      if (mode === 'free') {
        fy -= dx * 0.004;
        fp = Math.max(-1.54, Math.min(1.54, fp - dy * 0.004));
      } else {
        yaw -= dx * 0.008;
        pitch = Math.max(-1.5, Math.min(1.5, pitch + dy * 0.008));
      }
      motion();
    } else if (own.length >= 2 && mode === 'orbit') {
      const p = pinchInfo(own);
      if (tPinchDist > 0) {
        dist = Math.max((savedView || region) ? 1 : maxDim * 0.25, Math.min(maxDim * 8, dist * (tPinchDist / p.dist)));
      }
      const dx = p.mx - tMidX, dy = p.my - tMidY;
      tPinchDist = p.dist; tMidX = p.mx; tMidY = p.my;
      panBy(dx, dy);
      motion();
    }
  }, {passive: false});
  canvas.addEventListener('touchend', e => {
    e.preventDefault();
    lastTouchTime = Date.now();
    const own = canvasTouches(e);
    if (own.length === 0) {
      // 单指轻点：拾取方块
      if (tTapOkay && touchCount === 1 && tMoved < 12
              && performance.now() - tStartT < 500) {
        for (const t of e.changedTouches) {
          if (t.target === canvas) { pick(t); break; }
        }
      }
      touchCount = 0;
      tTapOkay = false;
    } else if (own.length === 1) {
      // 双指松开一指：继续用单指旋转，避免视角跳变
      const t = own[0];
      touchCount = 1;
      tLastX = t.clientX; tLastY = t.clientY;
      tMoved = 100;
      tTapOkay = false;
    }
  }, {passive: false});
  canvas.addEventListener('touchcancel', e => {
    touchCount = 0;
    tTapOkay = false;
  });

  // ===== 自由视角虚拟摇杆 =====
  const stick = document.getElementById('stick');
  const knob = document.getElementById('knob');
  const flight=document.getElementById('flight');
  const rise=document.getElementById('rise'), sink=document.getElementById('sink');
  const slower=document.getElementById('slower'), faster=document.getElementById('faster');
  const resetSpeed=document.getElementById('resetSpeed');
  const rates=[.01,.02,.05,.1,.15,.2,.25,.35,.5,.75,1,1.5,2,3,4,6,8];
  let liftDirection=0;
  function changeSpeed(sign) {
    const steps=sign>0 ? rates : rates.slice().reverse();
    flySpeed=steps.find(speed=>sign*(speed-flySpeed)>1e-6) ?? flySpeed;
    updateSpeedLabel();
  }
  slower.onclick=()=>changeSpeed(-1);
  faster.onclick=()=>changeSpeed(1);
  resetSpeed.onclick=()=>{flySpeed=1; updateSpeedLabel();};
  function updateLift() {
    liftDirection=Number(rise.classList.contains('held'))-Number(sink.classList.contains('held'));
    if (liftDirection) motion();
  }
  for (const button of [rise,sink]) {
    function press(id) {
      if (flight.hidden || button.holdId!=null) return;
      button.holdId=id;
      button.classList.add('held');
      updateLift();
    }
    function release(id) {
      if (button.holdId!==id) return;
      button.holdId=null;
      button.classList.remove('held');
      updateLift();
    }
    if (window.PointerEvent) {
      button.addEventListener('pointerdown',e=>{
        if (e.button!==0) return;
        e.preventDefault();
        if (button.hasPointerCapture?.(e.pointerId)===false) {
          try { button.setPointerCapture(e.pointerId); } catch (_) { /* 触点已结束 */ }
        }
        press(e.pointerId);
      });
      for (const event of ['pointerup','pointercancel','lostpointercapture']) {
        button.addEventListener(event,e=>release(e.pointerId));
      }
    } else {
      button.addEventListener('touchstart',e=>{
        e.preventDefault();
        press(e.changedTouches[0].identifier);
      },{passive:false});
      for (const event of ['touchend','touchcancel']) {
        button.addEventListener(event,e=>{for (const touch of e.changedTouches) release(touch.identifier);});
      }
    }
  }
  function resetFlight() {
    resetJoy();
    for (const b of [rise,sink]) {
      b.holdId=null;
      b.classList.remove('held');
    }
    liftDirection=0;
    lastT=0;
  }
  document.addEventListener('visibilitychange',()=>{
    if (document.hidden) { keys.clear(); resetFlight(); }
  });
  function resetJoy() {
    joyId = null; joyActive = false; joyX = 0; joyY = 0;
    knob.style.transform = '';
  }
  function updateStick() {
    const show = isTouch && mode === 'free';
    stick.style.display = show ? 'block' : 'none';
    flight.hidden=!show;
    document.body.classList.toggle('flying',show);
    if (!show) resetFlight();
  }
  function setJoy(cx, cy) {
    const rect = stick.getBoundingClientRect();
    const ox = rect.left + rect.width / 2, oy = rect.top + rect.height / 2;
    let dx = cx - ox, dy = cy - oy;
    const max = rect.width * 0.34;
    const len = Math.hypot(dx, dy);
    if (len > max) { dx = dx / len * max; dy = dy / len * max; }
    joyX = dx / max; joyY = dy / max;
    knob.style.transform = 'translate(' + dx + 'px,' + dy + 'px)';
  }
  stick.addEventListener('touchstart', e => {
    e.preventDefault();
    if (joyId !== null) return;
    const t = e.changedTouches[0];
    joyId = t.identifier;
    joyActive = true;
    setJoy(t.clientX, t.clientY);
    motion();
  }, {passive: false});
  stick.addEventListener('touchmove', e => {
    e.preventDefault();
    for (const t of e.changedTouches) {
      if (t.identifier === joyId) { setJoy(t.clientX, t.clientY); break; }
    }
    if (joyActive) motion();
  }, {passive: false});
  function endJoy(e) {
    e.preventDefault();
    for (const t of e.changedTouches) {
      if (t.identifier === joyId) { resetJoy(); break; }
    }
  }
  stick.addEventListener('touchend', endJoy, {passive: false});
  stick.addEventListener('touchcancel', endJoy, {passive: false});

  // ===== 自由视角切换 =====
  function lockPointer() {
    lockWanted=true;
    try {
      const pending = canvas.requestPointerLock();
      // 浏览器可能因为用户手势/沙箱拒绝，别让它冒成未捕获异常
      if (pending && typeof pending.catch === 'function') pending.catch(() => {});
    } catch (err) {
    }
  }

  document.addEventListener('pointerlockerror',()=>{
    if (mode!=='free' || locked) return;
    mouseReleased=true;
    updateModeLabel();
    updateModeTitle();
  });
  const modeBtn = document.getElementById('mode');
  function updateModeLabel() {
    if (mode === 'orbit') modeBtn.textContent = '轨道视角';
    else if (isTouch || locked || !mouseReleased) modeBtn.textContent = '自由视角';
    else modeBtn.textContent = '按住右键环视';
  }
  function updateModeTitle() {
    if (mode === 'orbit') {
      modeBtn.title = isTouch ? '点击进入自由视角' : '点击或按 F 进入自由视角';
    } else if (isTouch) {
      modeBtn.title = '拖动屏幕环视，左下摇杆移动';
    } else if (mouseReleased) {
      modeBtn.title = '悬停查看信息，按住右键环视；双击或按 F 恢复鼠标锁定，Esc 退出自由视角';
    } else {
      modeBtn.title = 'WASD 移动，空格上升，鼠标环视，Shift 加速，滚轮调速；Esc 释放鼠标，再按退出；F 释放或锁定鼠标';
    }
  }
  function escapeFreeView() {
    if (mode !== 'free') return;
    rightLook=false;
    lockWanted=false;
    if (locked || document.pointerLockElement === canvas) {
      if (document.pointerLockElement) document.exitPointerLock();
    } else {
      setMode('orbit');
    }
  }
  function toggleFreeView() {
    if (mode === 'orbit') {
      setMode('free');
      if (!isTouch) lockPointer();
    } else if (isTouch || locked || document.pointerLockElement===canvas) {
      escapeFreeView();
    } else {
      lockPointer();
    }
  }
  const xrayBtn = document.getElementById('xray');
  function toggleXray() {
    xray = !xray;
    xrayBtn.setAttribute('aria-pressed',String(xray));
    draw();
  }
  xrayBtn.addEventListener('click', toggleXray);
  const noclipBtn = document.getElementById('noclip');
  function toggleNoclip() {
    noclip = !noclip;
    noclipBtn.setAttribute('aria-pressed',String(noclip));
  }
  noclipBtn.addEventListener('click', toggleNoclip);
  const showEntBtn = document.getElementById('showEnt');
  function toggleShowEntities() {
    showEntities = !showEntities;
    showEntBtn.setAttribute('aria-pressed',String(showEntities));
    showEntBtn.querySelector('span').textContent=showEntities ? '隐藏实体' : '显示实体';
    draw();
  }
  showEntBtn.addEventListener('click', toggleShowEntities);
  function togglePause() {
    const button = document.getElementById('motion');
    if (button) button.click();
  }
  const speedLabel = document.getElementById('speedLabel');
  function updateSpeedLabel() {
    resetSpeed.textContent=Number(flySpeed.toFixed(2))+'×';
    slower.disabled=flySpeed<=rates[0];
    faster.disabled=flySpeed>=rates[rates.length-1];
    speedLabel.innerHTML = '速度 ' + flySpeed.toFixed(2)
        + '× <span class="key">滚轮</span> 变速 <span class="key">Shift</span> + WASD 加速 / 单独下降';
  }
  updateModeLabel();
  updateModeTitle();
  modeBtn.addEventListener('click', toggleFreeView);
  document.addEventListener('pointerlockchange', () => {
    const wasLocked = locked;
    locked = document.pointerLockElement === canvas;
    if (locked && (!lockWanted || mode!=='free')) {
      document.exitPointerLock();
      return;
    }
    if (locked) {
      if (!rightLook) openTool('');
      if (!rightLook) hoverPoint=null;
      mouseReleased=false;
      clearSelection();
    }
    else if (wasLocked && mode === 'free') {
      rightLook=false;
      lockWanted=false;
      if (hoverPoint) hoverAt(hoverPoint);
      mouseReleased = true;
      releasedLockAt = performance.now();
    }
    if (mode === 'free') {
      updateModeLabel();
      updateModeTitle();
    }
  });
  // Keep visible key hints and keyboard actions on the same buttons.
  const toolKeys=new Map();
  for (const button of document.querySelectorAll('#tools [aria-keyshortcuts]'))
    toolKeys.set('Key'+button.getAttribute('aria-keyshortcuts'),button);
  window.addEventListener('keydown', e => {
    if (e.code==='Escape' && !drawer.hidden) { openTool(''); return; }
    if (e.target===search || e.target.tagName==='SELECT' || e.isComposing) return;
    if (e.target.closest?.('#drawer, #tools, #finder') && (e.code==='Space' || e.code.startsWith('Arrow'))) return;
    if (e.code === 'Escape') {
      if (e.repeat || mode !== 'free') return;
      const now = performance.now();
      // 浏览器原生 Esc 退出鼠标锁定后可能再派发一次 keydown，不能把它当成第二次 Esc。
      if (!locked && !document.pointerLockElement
          && releasedLockAt && now - releasedLockAt < 250) return;
      escapeFreeView();
      return;
    }
    if (!e.ctrlKey && !e.metaKey && !e.altKey) {
      if (e.code === 'KeyF') { if (!e.repeat && !(isTouch && mode==='free')) toggleFreeView(); return; }
      const button=toolKeys.get(e.code);
      if (button) { if (!e.repeat) button.click(); return; }
      if (e.code === 'KeyP') { if (!e.repeat) togglePause(); return; }
      if (e.code === 'KeyQ') { nudgeCut(-1); return; }
      if (e.code === 'KeyE') { nudgeCut(1); return; }
    }
    if (mode !== 'free') return;
    if (e.code === 'Space' || e.code.startsWith('Arrow')) e.preventDefault();
    if (e.code === 'ControlLeft' || e.code === 'ControlRight'
        || e.code === 'AltLeft' || e.code === 'AltRight'
        || e.code === 'MetaLeft' || e.code === 'MetaRight') return;
    if (keys.has(e.code)) return;
    keys.add(e.code);
    motion();
  });
  window.addEventListener('keyup', e => keys.delete(e.code));
  window.addEventListener('blur', () => {
    keys.clear();
    resetFlight();
    dragging=0;
    hoverPoint=null;
    endRightLook();
  });

  const cutEl = document.getElementById('cut');
  const cutLabel = document.getElementById('cutLabel');
  cutEl.max = String(size[1]);
  cutEl.value = String(size[1]);
  cutLayer = size[1];
  function refreshCut() {
    cutLayer = parseInt(cutEl.value, 10) || 0;
    cutLabel.textContent = cutLayer >= size[1] ? '全部'
        : (cutLayer + ' / ' + size[1]);
    motion();
  }
  cutEl.addEventListener('input', refreshCut);
  function nudgeCut(delta) {
    const next = Math.max(0, Math.min(size[1], cutLayer + delta));
    if (next === cutLayer) return;
    cutEl.value = String(next);
    refreshCut();
  }

  // ===== 拾取 =====
  const panel = document.getElementById('panel');
  const panelBody = document.getElementById('panelBody');
  const outline = document.querySelector('#outline path');
  const detailsLink = document.getElementById('detailsLink');
  // 部署时填入已确认的 HTTPS 详情接口。留空时仅在本页展示信息。
  const itemEndpoint = '';
  function detailURL(hit) {
    if (!itemEndpoint) return null;
    let url;
    try { url=new URL(itemEndpoint); } catch { return null; }
    if (url.protocol!=='https:' || url.username || url.password) return null;
    url.searchParams.set('type',hit.type);
    url.searchParams.set('id',hit.id);
    return url.href;
  }
  let selected = null, followTimer = 0;

  function clearSelection(cancelLink=true) {
    if (cancelLink) clearTimeout(followTimer);
    selected = null;
    panel.style.display = 'none';
    outline.removeAttribute('d');
  }
  document.getElementById('dismiss').addEventListener('click', () => clearSelection());

  // 旧导出没有实体边界。按类型提供近似范围，新导出直接使用实际顶点范围。
  function legacyBounds(entity) {
    const [x,y,z]=entity.pos;
    if (entity.type==='minecraft:painting') {
      const alongZ=Math.abs(x-Math.round(x))<0.04;
      const dx=alongZ ? 0.035 : 0.5, dz=alongZ ? 0.5 : 0.035;
      return [x-dx,y-0.5,z-dz,x+dx,y+0.5,z+dz];
    }
    const [r,h]=entity.type==='minecraft:end_crystal' ? [0.9,2] :
      entity.type==='minecraft:turtle' ? [0.6,0.45] : [0.35,1.9];
    return [x-r,y,z-r,x+r,y+h,z+r];
  }
  const entities=(model.entities || []).map((e,i)=>({
    key:'entity:'+i, type:'entity', id:e.type, pos:e.pos, nbt:e.nbt,
    box:e.box || legacyBounds(e),
    decoration:e.type==='minecraft:painting'
      || decorationKeys.has(e.pos[0]+','+e.pos[1]+','+e.pos[2])
  }));

  // 射线与包围盒的交段。近平面以内和剖切层以上都不参与拾取。
  function intersect(origin,dir,box,far) {
    let near=0.1;
    for (let i=0; i<3; i++) {
      const lo=box[i], hi=i===1 ? Math.min(box[i+3],cutPlane()) : box[i+3];
      if (hi<lo) return null;
      if (Math.abs(dir[i])<1e-10) {
        if (origin[i]<lo || origin[i]>hi) return null;
        continue;
      }
      const a=(lo-origin[i])/dir[i], b=(hi-origin[i])/dir[i];
      near=Math.max(near,Math.min(a,b));
      far=Math.min(far,Math.max(a,b));
      if (near>far) return null;
    }
    return near;
  }

  // 逐格走到下一条网格边界，墙后的实体不能抢走前方方块的点击。
  function pick(e,activate=true) {
    const rect=canvas.getBoundingClientRect();
    const nx=2*(e.clientX-rect.left)/rect.width-1, ny=1-2*(e.clientY-rect.top)/rect.height;
    const {eye,at}=camera(), view=lookAt(mat4(),eye,at,[0,1,0]);
    const f=Math.tan(fieldOfView/2);
    const dir=[0,4,8].map(i=>f*(nx*rect.width/rect.height*view[i]+ny*view[i+1])-view[i+2]);
    let hit=null, far=maxDim*12;
    for (const entity of entities) {
      if ((!showEntities && !entity.decoration) || !entity.box.length || entity.box[1]>=cutPlane()) continue;
      const t=intersect(eye,dir,entity.box,far);
      if (t!==null && t<far) { hit=entity; far=t; }
    }
    let t=intersect(eye,dir,[0,0,0,...size],far);
    if (t!==null) {
      const cell=eye.map((v,i)=>Math.floor(v+dir[i]*(t+1e-6)));
      const step=dir.map(Math.sign);
      const delta=dir.map(d=>d ? Math.abs(1/d) : Infinity);
      const next=dir.map((d,i)=>d ? (cell[i]+(d>0?1:0)-eye[i])/d : Infinity);
      while (t<far) {
        const [x,y,z]=cell;
        if (x<0 || y<0 || z<0 || x>=size[0] || y>=cutLayer || z>=size[2]) break;
        const index=(y*size[2]+z)*size[0]+x;
        const rock=cooling?.blocks.get(index);
        if (rock) {
          const id='minecraft:'+rock;
          hit={key:'reaction:'+index,type:'block',id,state:id+'（流体反应）',pos:cell.slice(),box:[x,y,z,x+1,y+1,z+1]};
          break;
        }
        const state=model.states[grid[index]];
        const missing=!state && model.templateSource?.missingBlocks?.[index];
        if (typeof missing==='string' && t>0) {
          const id=missing.split('[')[0];
          // 无模型时仅估计拾取高度，避免脚下的薄毯挡住前方的空位。
          const height=/(?:^|[:_])(?:rug|carpet|mat)$/.test(id) ? 1/16 : 1;
          const box=[x,y,z,x+1,y+height,z+1];
          if (intersect(eye,dir,box,far)!==null) {
            hit={key:'block:'+index,type:'block',id,state:missing,missing:true,pos:cell.slice(),box};
            break;
          }
        }
        if (state) {
          const box=state.pickBox.map((v,i)=>v+cell[i%3]);
          const distance=intersect(eye,dir,box,far);
          if (distance!==null && distance<far) {
            const id=state.id.match(/[\w.-]+:[\w./-]+/)?.[0] || state.id;
            hit={key:'block:'+index,type:'block',id,state:state.id,pos:cell.slice(),box,
                 nbt:model.blockEntities?.[cell.join(',')]};
            break;
          }
        }
        t=Math.min(...next);
        for (let i=0; i<3; i++) if (next[i]===t) {
          cell[i]+=step[i];
          next[i]+=delta[i];
        }
      }
    }
    if (!hit) return clearSelection(activate);
    const same=hit.key===selected?.key;
    if (!same) showHit(hit);
    if (activate && (!isTouch || same) && !detailsLink.hidden) {
      // 释放状态下给浏览器留出双击锁定的时间，避免一次双击同时打开详情。
      if (mode==='free' && !isTouch) {
        clearTimeout(followTimer);
        const link=detailsLink.cloneNode(false);
        link.removeAttribute('id');
        followTimer=setTimeout(()=>link.click(),400);
      } else detailsLink.click();
    }
  }

  function showHit(hit) {
    selected=hit;
    const href=detailURL(hit);
    detailsLink.hidden=!href;
    if (href) detailsLink.href=href;
    else detailsLink.removeAttribute('href');
    panel.querySelector('h2').textContent=hit.missing ? '缺失方块 · 模板记录' : hit.type==='block' ? '方块' : '实体';
    const label=idText(hit.id), raw=hit.state || hit.id;
    const head=label===hit.id ? raw : label+(hit.state && hit.state!==hit.id ? '\n'+hit.state : '');
    panelBody.textContent=head+'\n坐标 ('+hit.pos.join(', ')+')'
      +(hit.missing ? '\n导出时未注册此方块，选框仅示意模板位置。' : '')
      +(hit.nbt ? '\n\nNBT\n'+hit.nbt : '');
    panel.style.display='block';
    panel.scrollTop=0;
    draw();
  }

  // 用与 WebGL 同一视投影矩阵把选框投到 CSS 像素，裁掉穿过相机近平面的线段。
  function drawOutline(vp,w,h) {
    if (!selected) return;
    const box=selected.box;
    if (box[1]>=cutPlane() || (selected.type==='entity' && !showEntities && !selected.decoration)) {
      clearSelection();
      return;
    }
    const points=[];
    for (let i=0; i<8; i++) {
      const x=box[i&1?3:0], y=Math.min(cutPlane(),box[i&2?4:1]), z=box[i&4?5:2];
      points.push([0,1,2,3].map(j=>vp[j]*x+vp[j+4]*y+vp[j+8]*z+vp[j+12]));
    }
    const project=p=>((1+p[0]/p[3])*w/2).toFixed(1)+' '+((1-p[1]/p[3])*h/2).toFixed(1);
    let path='';
    for (let i=0; i<8; i++) for (const bit of [1,2,4]) {
      if (i&bit) continue;
      let a=points[i], b=points[i|bit];
      const da=a[2]+a[3], db=b[2]+b[3];
      if (da<0 && db<0) continue;
      if (da<0 || db<0) {
        const p=a.map((v,j)=>v+(b[j]-v)*da/(da-db));
        if (da<0) a=p; else b=p;
      }
      path+='M'+project(a)+'L'+project(b);
    }
    if (outline.getAttribute('d')!==path) outline.setAttribute('d',path);
  }

  // ===== 抬头信息 =====
  function escapeHtml(text) {
    return String(text).replace(/[&<>"]/g, function (c) {
      return {'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;'}[c];
    });
  }
  function clip(text, max) {
    return text.length > max ? text.slice(0, max) + '…' : text;
  }
  (function initHud() {
    const actual = model.blockCount;
    const plan = size[0] * size[1] * size[2];
    document.getElementById('hud').innerHTML =
      '<b>' + escapeHtml(model.id) + '</b> <span id="fps" title="实际绘制帧率，静止时按需刷新" style="display:inline-block;min-width:6em;text-align:center;font:12px monospace;color:#95dfc4">— FPS</span><br>' +
      '<span class="meta">尺寸 ' + size[0] + ' × ' + size[1] + ' × ' + size[2] +
      ' · 方块 ' + actual + ' / ' + plan + ' · 状态 ' + model.states.length + '</span>';
    document.getElementById('stat').textContent = '';
    // 群系/维度：色卡与定义摘要；结构页这两项不存在
    let extra = '';
    if (model.colors) {
      extra += '<div class="chips">';
      for (const name in model.colors) {
        extra += '<span class="chip"><i style="background:' + model.colors[name] +
            '"></i>' + escapeHtml(name) + '</span>';
      }
      extra += '</div>';
    }
    const terrainSource = model.meta && model.meta.terrainSource;
    if (model.terrainMissing) {
      extra += '<div class="kv"><span>地形</span><b>没有取到切片，只有定义</b></div>';
    } else if (terrainSource && terrainSource.label) {
      const dimension = terrainSource.dimension ? ' · ' + terrainSource.dimension : '';
      extra += '<div class="kv"><span>' + (region ? '地貌来源' : '切片来源') + '</span><b>' +
          escapeHtml(terrainSource.label + dimension) + '</b></div>';
      if(Number.isFinite(terrainSource.coverage)) {
        extra+='<div class="kv"><span>目标群系抽样</span><b>中心 64×64 占 '+Number(terrainSource.centerCoverage)+
          '% · 全区占 '+terrainSource.coverage+'%</b></div>';
      }
      if(terrainSource.lowerSurfaceClipped)
        extra+='<div class="kv"><span>地形范围</span><b>高差过大，部分低谷超出下界</b></div>';
      if(terrainSource.previewEntities>0)
        extra+='<div class="kv"><span>生物展示</span><b>另含 '+Number(terrainSource.previewEntities)+' 只模拟生物</b></div>';
    }
    if (model.meta) {
      extra += '<hr>';
      for (const name in model.meta) {
        if (name === 'terrainSource') continue;
        const value = model.meta[name];
        const text = typeof value === 'string' ? value : JSON.stringify(value);
        extra += '<div class="kv"><span>' + escapeHtml(name) + '</span><b>' +
            escapeHtml(clip(text || '', 260)) + '</b></div>';
      }
    }
    if (extra) {
      document.getElementById('hud').innerHTML += extra;
    }
  })();

  // 只统计真正画完的帧。静止时停止计时，不额外请求动画帧。
  const fpsLabel=document.getElementById('fps');
  let fpsStart=null,fpsLast=0,fpsFrames=0,fpsTimer=0;
  function idleFps() {
    fpsTimer=0;
    const wait=1200-(performance.now()-fpsLast);
    if (!document.hidden && wait>0) {
      fpsTimer=setTimeout(idleFps,Math.ceil(wait));
      return;
    }
    fpsStart=null;
    fpsLabel.textContent='— FPS';
  }
  function countFrame(now) {
    if (document.hidden) return;
    if (fpsStart===null || now-fpsLast>=1200) {
      fpsStart=now;
      fpsFrames=0;
    } else {
      fpsFrames++;
      const elapsed=now-fpsStart;
      if (elapsed>=500) {
        fpsLabel.textContent=Math.round(fpsFrames*1000/elapsed)+' FPS';
        fpsStart=now;
        fpsFrames=0;
      }
    }
    fpsLast=now;
    if (!fpsTimer) fpsTimer=setTimeout(idleFps,1200);
  }
  document.addEventListener('visibilitychange',()=>{
    if (document.hidden) {
      clearTimeout(fpsTimer);
      idleFps();
    }
  });

  // 统计按注册名归并状态。第五字段隐藏的格子也计入，不能仅统计可见面。
  const byId=new Map(), mobs=new Map(), rowsByState=[];
  let capacity=isTouch ? 512 : 2048;
  const marked=new Set();
  function entry(table,id) {
    if (!table.has(id)) {
      const shown=displayNames.get(id) || {};
      table.set(id,{id,count:0,container:false,boxes:[],nameZh:shown.zh || '',nameEn:shown.en || ''});
    }
    return table.get(id);
  }
  // 优先中文；无中文只显示英文和注册名；都没有时退回注册名。三种写法都参与搜索。
  function entryText(row) {
    const zh=String(row.nameZh || '').trim(), en=String(row.nameEn || '').trim(), id=String(row.id || '');
    const primary=zh || en || id, rest=[];
    if (en && en!==primary && !rest.includes(en)) rest.push(en);
    if (id && id!==primary && !rest.includes(id)) rest.push(id);
    return {primary,rest,all:[zh,en,id].filter(Boolean).join(' ')};
  }
  function idText(id) {
    const shown=displayNames.get(registryName(id)) || {};
    const zh=String(shown.zh || '').trim(), en=String(shown.en || '').trim(), raw=String(id || '');
    const primary=zh || en || raw, rest=[];
    if (en && en!==primary) rest.push(en);
    if (raw && raw!==primary) rest.push(raw);
    return [primary,...rest].join(' · ');
  }
  names.forEach((id,i)=>{
    if (!amounts[i]) return;
    const row=entry(byId,id);
    row.count+=amounts[i];
    rowsByState[i]=row;
  });
  // 没有显式物品栏的空箱子也要能查到。不要把所有方块实体（床、告示牌等）当容器。
  for (const row of byId.values()) {
    row.container=/(?:^|[:_])(?:chest|barrel|shulker_box|furnace|smoker|hopper|dispenser|dropper|brewing_stand|crafter|chiseled_bookshelf|decorated_pot)$/.test(row.id);
  }
  for (const [pos,tag] of Object.entries(model.blockEntities||{})) {
    const [x,y,z]=pos.split(',').map(Number);
    const cell=pos.includes(",") ? (y*size[2]+z)*size[0]+x : x;
    const row=rowsByState[grid[cell]];
    if (row && /(?:^|[,{])\s*["']?(?:Items|LootTable|Inventory|ItemHandler)["']?\s*:/i.test(
        typeof tag==='string'?tag:JSON.stringify(tag))) row.container=true;
  }
  for (const e of entities) {
    const row=entry(mobs,e.id);
    row.count++;
    row.boxes.push(e.box?.length===6 ? e.box : legacyBounds({type:e.id,pos:e.pos}));
    (row.members ||= []).push(e);
  }
  const sortRows=table=>Array.from(table.values()).sort((a,b)=>b.count-a.count || a.id.localeCompare(b.id));
  const catalog={blocks:sortRows(byId),entities:sortRows(mobs)};
  const $=id=>document.getElementById(id);
  const drawer=$('drawer'), search=$('lookup'), list=$('results'), tabs=$('categories');
  const toolButtons=document.querySelectorAll('[data-tool]');
  let tool='',category='all',total=0,indexed=false;
  function indexTargets() {
    if (indexed) return;
    // 只为能勾选的小类建立坐标索引，不保留几百万个石头的实例数组。
    for (const row of byId.values()) if (row.count<=capacity) {
      row.cells=new Uint32Array(row.count);
      row.next=0;
    }
    for (let i=0;i<grid.length;i++) {
      if (grid[i]<0) continue;
      const row=rowsByState[grid[i]];
      if (row?.cells) row.cells[row.next++]=i;
    }
    indexed=true;
  }

  // 一个实例批次绘制所有目标，方块用金色，实体用青色。可透墙查看，不改变原场景深度。
  let marks,markCount=0;
  function createMarks() {
    const program=gl.createProgram();
    gl.attachShader(program,compile(gl.VERTEX_SHADER,'#version 300 es\n'+
      'layout(location=0) in vec3 corner; layout(location=1) in vec3 lo; layout(location=2) in vec3 hi;\n'+
      'layout(location=3) in float entity; uniform mat4 vp; uniform float cut; uniform float minimum;\n'+
      'out vec3 local; flat out float kind;\n'+
      'void main(){ local=corner; kind=entity; vec3 p=mix(lo,hi,corner); p.y=min(p.y,cut);\n'+
      'vec4 c=vp*vec4((lo+hi)*.5,1.); vec4 projected=vp*vec4(p,1.);\n'+
      'vec2 delta=projected.xy-c.xy; float scale=max(1.,minimum*c.w/max(.01,length(hi-lo)));\n'+
      'projected.xy=c.xy+delta*scale; gl_Position=lo.y+(1.-entity)*.012>=cut?vec4(2,2,2,1):projected; }'));
    gl.attachShader(program,compile(gl.FRAGMENT_SHADER,'#version 300 es\n'+
      'precision highp float; in vec3 local; flat in float kind; out vec4 color;\n'+
      'void main(){ vec3 d=min(local,1.-local)/max(fwidth(local),vec3(.00001));\n'+
      'float edge=min(max(d.x,d.y),min(max(d.x,d.z),max(d.y,d.z)));\n'+
      'color=vec4(mix(vec3(1.,.79,.16),vec3(.13,1.,.87),kind),.12+.86*(1.-smoothstep(.7,1.8,edge))); }'));
    gl.linkProgram(program);
    if (!gl.getProgramParameter(program,gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(program));
    const vao=gl.createVertexArray();
    gl.bindVertexArray(vao);
    const vertices=[];
    for (const face of [[0,4,6,2],[1,3,7,5],[0,1,5,4],[2,6,7,3],[0,2,3,1],[4,5,7,6]]) {
      for (const i of [0,1,2,0,2,3]) vertices.push(face[i]&1,(face[i]>>1)&1,face[i]>>2);
    }
    gl.bindBuffer(gl.ARRAY_BUFFER,gl.createBuffer());
    gl.bufferData(gl.ARRAY_BUFFER,new Float32Array(vertices),gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0,3,gl.FLOAT,false,0,0);
    const buffer=gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER,buffer);
    for (let i=1;i<=3;i++) {
      gl.enableVertexAttribArray(i);
      gl.vertexAttribPointer(i,i===3?1:3,gl.FLOAT,false,28,12*(i-1));
      gl.vertexAttribDivisor(i,1);
    }
    gl.bindVertexArray(null);
    return {vao,program,buffer,vp:gl.getUniformLocation(program,'vp'),minimum:gl.getUniformLocation(program,'minimum'),cut:gl.getUniformLocation(program,'cut')};
  }
  function uploadMarks() {
    markCount=total;
    if (!total) restoreView();
    focusIndex=-1;
    finder.hidden=!total;
    $('locate').title='定位下一个目标，必要时恢复显示全部楼层';
    $('focusLabel').textContent='穿墙高亮 · '+total;
    if (total) {
      if (!marks) marks=createMarks();
      const data=new Float32Array(total*7);
      let n=0;
      for (const row of marked) {
        for (const box of row.boxes) { data.set(box,n); data[n+6]=1; n+=7; }
        if (!row.cells) continue;
        for (const i of row.cells) {
          const p=[i%size[0],Math.floor(i/(size[0]*size[2])),Math.floor(i/size[0])%size[2]];
          const box=model.states[grid[i]].pickBox;
          for (let k=0;k<6;k++) data[n+k]=p[k%3]+box[k]+(k<3?-.012:.012);
          n+=7;
        }
      }
      gl.bindBuffer(gl.ARRAY_BUFFER,marks.buffer);
      gl.bufferData(gl.ARRAY_BUFFER,data,gl.DYNAMIC_DRAW);
    }
    draw();
  }
  function drawMarks(vp) {
    if (!markCount || !cutLayer) return;
    gl.disable(gl.DEPTH_TEST);
    gl.enable(gl.CULL_FACE);
    gl.useProgram(marks.program);
    gl.uniformMatrix4fv(marks.vp,false,vp);
    gl.uniform1f(marks.cut,cutPlane());
    gl.uniform1f(marks.minimum,16/Math.max(1,canvas.clientHeight));
    gl.bindVertexArray(marks.vao);
    gl.drawArraysInstanced(gl.TRIANGLES,0,36,markCount);
    gl.bindVertexArray(null);
    gl.useProgram(program);
    gl.disable(gl.CULL_FACE);
    gl.enable(gl.DEPTH_TEST);
  }
  // 按所选类型循环取景，恢复时回到定位前的相机与剖切高度。
  const finder=$('finder');
  let focusIndex=-1, savedView=null;
  function restoreView() {
    if (savedView) {
      clearSelection();
      const v=savedView;
      savedView=null;
      setMode('orbit');
      target.splice(0,3,...v.target);
      yaw=v.yaw; pitch=v.pitch; dist=v.dist;
      cutEl.value=v.cut;
      refreshCut();
    }
    focusIndex=-1;
    $('focusLabel').textContent='穿墙高亮 · '+total;
    $('backToScene').hidden=true;
  }
  function locate(step) {
    if (!total) return;
    if (!savedView) savedView={target:target.slice(),yaw,pitch,dist,cut:cutLayer};
    focusIndex=focusIndex<0 ? (step>0?0:total-1) : (focusIndex+step+total)%total;
    let k=focusIndex;
    for (const row of marked) {
      if (k>=row.count) { k-=row.count; continue; }
      const i=row.cells?.[k], box=row.boxes[k];
      const center=box ? box.slice(0,3).map((v,j)=>(v+box[j+3])/2)
        : [i%size[0]+.5, Math.floor(i/(size[0]*size[2]))+.5, Math.floor(i/size[0])%size[2]+.5];
      setMode('orbit');
      openTool('');
      clearSelection();
      target.splice(0,3,...center);
      dist=Math.max(6,Math.min(14,maxDim*.15));
      if (cutLayer<Math.ceil(box?box[4]:center[1])) {
        cutEl.value=size[1];
        refreshCut();
      }
      if (box) showHit({...row.members[k],box});
      const shown=entryText(row);
      $('focusLabel').textContent=(focusIndex+1)+' / '+total+' · '+[shown.primary,...shown.rest].join(' · ')+' ('+center.map(Math.floor).join(', ')+')';
      $('backToScene').hidden=false;
      draw();
      break;
    }
  }
  $('locate').onclick=()=>locate(1);
  $('previous').onclick=()=>locate(-1);
  $('backToScene').onclick=restoreView;
  function updateChecks() {
    $('marked').textContent='已高亮 '+total.toLocaleString()+' / '+capacity.toLocaleString();
    $('clearMarks').disabled=!total;
    for (const input of list.querySelectorAll('input')) {
      input.checked=marked.has(input.row);
      input.disabled=!input.checked && total+input.row.count>capacity;
      const shown=entryText(input.row);
      input.closest('label').title=input.disabled?'超过高亮预算，仍计入统计':[shown.primary,...shown.rest].join(' · ');
    }
    for (const button of toolButtons) {
      button.classList.toggle('hasMarks',catalog[button.dataset.tool]?.some(row=>marked.has(row)) || false);
    }
  }
  function showRows() {
    const rows=catalog[tool];
    if (!rows) return;
    const query=search.value.trim().toLowerCase();
    const filtered=rows.filter(r=>(category==='all'||r.container===(category==='containers')) &&
      entryText(r).all.toLowerCase().includes(query));
    const sum=filtered.reduce((n,r)=>n+r.count,0);
    $('summary').textContent=filtered.length+' 种 · '+sum.toLocaleString()+(tool==='blocks'?' 格':' 个');
    list.replaceChildren();
    if (!filtered.length) list.textContent=query?'没有匹配的名称或注册名':'暂无记录';
    for (const row of filtered) {
      const label=document.createElement('label'), name=document.createElement('span');
      const main=document.createElement('span'), alt=document.createElement('small');
      const count=document.createElement('b'), input=document.createElement('input');
      const shown=entryText(row);
      name.className='entry';
      main.className='entry-name';
      main.textContent=shown.primary;
      name.append(main);
      if (shown.rest.length) {
        alt.className='entry-alt';
        alt.textContent=shown.rest.join(' · ');
        name.append(alt);
      }
      count.textContent=row.count.toLocaleString();
      input.type='checkbox';
      input.row=row;
      input.addEventListener('change',()=>{
        if (input.checked) {
          if (tool==='blocks') indexTargets();
          else if (!showEntities) toggleShowEntities();
          marked.add(row);
          total+=row.count;
        } else { marked.delete(row); total-=row.count; }
        updateChecks();
        uploadMarks();
      });
      label.append(name,count,input);
      list.append(label);
    }
    list.scrollTop=0;
    updateChecks();
  }
  function openTool(next) {
    tool=next;
    drawer.hidden=!next;
    document.body.classList.toggle('inspecting',!!next);
    for (const button of toolButtons) button.setAttribute('aria-expanded',String(button.dataset.tool===tool));
    if (!next) { search.blur(); return; }
    // Leave the camera in free view, but release the cursor to operate the panel.
    if (locked || document.pointerLockElement===canvas) escapeFreeView();
    keys.clear();
    resetFlight();
    hoverPoint=null;
    clearSelection();
    $('drawerTitle').textContent={blocks:'方块统计',entities:'实体统计',light:'环境与光照'}[tool];
    $('catalog').hidden=tool==='light';
    $('lighting').hidden=tool!=='light';
    search.value='';
    tabs.hidden=tool!=='blocks';
    filter('all');
  }
  function filter(next) {
    category=next;
    for (const b of tabs.children) b.setAttribute('aria-pressed',String(b.dataset.filter===category));
    showRows();
  }
  for (const b of tabs.children) b.onclick=()=>filter(b.dataset.filter);
  for (const b of toolButtons) b.onclick=()=>openTool(tool===b.dataset.tool?'':b.dataset.tool);
  $('closeTool').onclick=()=>openTool('');
  $('clearMarks').onclick=()=>{marked.clear(); total=0; uploadMarks(); updateChecks();};
  search.oninput=showRows;
  search.onkeydown=e=>{
    if (e.key==='Enter' && !e.isComposing) {
      const options=Array.from(list.querySelectorAll('input'));
      const query=search.value.trim().toLowerCase();
      const target=options.find(el=>[el.row.id,el.row.nameZh,el.row.nameEn]
          .some(v=>String(v || '').trim().toLowerCase()===query)) ||
        (options.length===1?options[0]:null);
      if (target) target.click();
    }
  };

  // 日光仅在用户启用时采样。用建筑最高实心面近似遮光，时间变化不重建几何。
  const clock=$('clock'), sunlight=$('sunlight');
  const environment=$('environment'), skyMode=$('skyMode');
  const dimensions=['overworld','the_nether','the_end'];
  let dimension=0, skyType=0, useSource=false, followSource=false;
  const profile=model.sky?.profile;
  const validProfile=Array.isArray(profile?.frames) && profile.frames.length>0
      && Number.isFinite(profile.periodTicks) && profile.periodTicks>=0
      && profile.frames.every(f=>f && ['sky','fog','light','stars','factor','sun','moon'].every(k=>Number.isFinite(f[k])));
  if (environment) {
    const source=region && model.meta?.terrainSource?.dimension;
    if (validProfile) {
      const option=new Option('来源 · '+profile.dimension+(!profile.periodTicks?'（固定）':''),'source');
      environment.style.maxWidth='70%';
      environment.add(option,0);
      environment.value='source';
    } else {
      environment.value=source==='minecraft:the_nether' ? 'the_nether'
          : source==='minecraft:the_end' ? 'the_end' : 'overworld';
    }
  }
  // 时间轴从游戏刻 0（06:00）起算，颜色分通道插值，角度沿最短方向跨越 360°。
  let cachedTime, cachedSky;
  function sampleSky(time) {
    if (cachedTime===time) return cachedSky;
    cachedTime=time;
    const frames=profile.frames, step=((time+1080)%1440)*frames.length/1440;
    const i=Math.floor(step), a=frames[i], b=frames[(i+1)%frames.length], t=step-i;
    const mix=(x,y)=>x+(y-x)*t;
    const color=k=>[16,8,0].map(n=>mix((a[k]>>n)&255,(b[k]>>n)&255)/255);
    const angle=k=>(a[k]+((b[k]-a[k]+540)%360-180)*t)*Math.PI/180;
    return cachedSky={sky:color('sky'),fog:color('fog'),light:color('light'),stars:mix(a.stars,b.stars),
      starAngle:angle(Number.isFinite(a.starAngle)&&Number.isFinite(b.starAngle)?'starAngle':'sun'),
      factor:mix(a.factor,b.factor),sun:angle('sun'),moon:angle('moon')};
  }
  function cycleSeconds() {
    return useSource && profile.periodTicks>0 ? profile.periodTicks/20 : 1200;
  }
  if (skyMode) skyMode.value='follow';
  const cycle=$('cycle'), cycleRate=$('cycleRate');
  let heightMap=null, minutes=720, previousMinute=-1, previousLight=false;
  let cycleTimer, lastClock=0, rate=Number(cycleRate.value);
  const bodies={}, icon=$('celestial');

  function isNight(time=minutes) {
    return time<360 || time>=1081;
  }
  function displayBody() {
    if (!icon) return;
    const body=bodies[isNight()?'moon':'sun'];
    icon.hidden=!body;
    if (!body) return;
    const ctx=icon.getContext('2d');
    ctx.imageSmoothingEnabled=false;
    ctx.clearRect(0,0,64,64);
    ctx.drawImage(body.tile,0,0,64,64);
  }
  function loadBody(key) {
    const src=model.sky?.[key];
    if (typeof src!=='string' || !src.startsWith('data:image/png;base64,')) return;
    const img=new Image();
    img.onload=()=>{
      // 旧版月相图按 4×2 排列，左上角为满月。新版满月是独立的正方形。
      const side=key==='moon' && img.width===img.height*2 ? img.width/4 : img.width;
      if (!Number.isInteger(side) || !side || side>gl.getParameter(gl.MAX_TEXTURE_SIZE) || side>img.height) return;
      const tile=document.createElement('canvas');
      tile.width=tile.height=side;
      tile.getContext('2d').drawImage(img,0,0,side,side,0,0,side,side);
      const tex=gl.createTexture();
      gl.activeTexture(gl.TEXTURE2);
      gl.bindTexture(gl.TEXTURE_2D,tex);
      gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MIN_FILTER,gl.NEAREST);
      gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MAG_FILTER,gl.NEAREST);
      gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,tile);
      gl.activeTexture(gl.TEXTURE0);
      bodies[key]={tile,tex};
      displayBody();
      if (sunlight.checked) draw();
    };
    img.src=src;
  }
  loadBody('sun');
  loadBody('moon');
  // 独立纹理单元避免与二维图集冲突。时间、剖切和透视只改变观察方式，复用原结构的光照。
  gl.uniform1i(gl.getUniformLocation(program,'uBlockLight'),3);
  function prepareBlockLight() {
    const field=buildBlockLight(model,names,cubes,gl.getParameter(gl.MAX_3D_TEXTURE_SIZE));
    if (!field) return;
    const {width,depth,height,levels,scale}=field;
    gl.activeTexture(gl.TEXTURE3);
    const target=gl.TEXTURE_3D;
    gl.bindTexture(target,gl.createTexture());
    gl.texParameteri(target,gl.TEXTURE_MIN_FILTER,gl.LINEAR);
    gl.texParameteri(target,gl.TEXTURE_MAG_FILTER,gl.LINEAR);
    for (const axis of [gl.TEXTURE_WRAP_S,gl.TEXTURE_WRAP_T,gl.TEXTURE_WRAP_R])
      gl.texParameteri(target,axis,gl.CLAMP_TO_EDGE);
    gl.pixelStorei(gl.UNPACK_ALIGNMENT,1);
    gl.texImage3D(target,0,gl.R8,width,depth,height,0,gl.RED,gl.UNSIGNED_BYTE,levels);
    gl.pixelStorei(gl.UNPACK_ALIGNMENT,4);
    gl.uniform1f(gl.getUniformLocation(program,'uLightScale'),scale);
    gl.activeTexture(gl.TEXTURE0);
  }
  function prepareSky() {
    if (heightMap) return;
    prepareBlockLight();
    const [w,h,d]=size, stride=w*d;
    const limit=gl.getParameter(gl.MAX_TEXTURE_SIZE);
    const scale=Math.max(1,Math.ceil(Math.max(w,d)/limit));
    const width=Math.ceil(w/scale), depth=Math.ceil(d/scale);
    const heights=new Float32Array(width*depth);
    for (let i=0;i<stride;i++) {
      for (let y=h-1;y>=0;y--) {
        const id=grid[y*stride+i];
        if (id<0 || !cubes[id]) continue;
        const k=Math.floor(i%w/scale)+width*Math.floor(i/w/scale);
        heights[k]=Math.max(heights[k],y+1);
        break;
      }
    }
    heightMap=gl.createTexture();
    gl.activeTexture(gl.TEXTURE1);
    gl.bindTexture(gl.TEXTURE_2D,heightMap);
    gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MIN_FILTER,gl.NEAREST);
    gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MAG_FILTER,gl.NEAREST);
    gl.texImage2D(gl.TEXTURE_2D,0,gl.R32F,width,depth,0,gl.RED,gl.FLOAT,heights);
    gl.uniform1i(loc.heights,1);
    gl.uniform1f(gl.getUniformLocation(program,'uSkyScale'),scale);
    gl.activeTexture(gl.TEXTURE0);
  }
  // 球面星空仅在首次可见时建网。与相机共用投影，平移不会改变星位。
  let starField;
  function drawStarField(angle) {
    if (!starField) {
      // 使用游戏采用的 48 位随机序列，星空只在第一次显示时生成。
      let seed=10842n^25214903917n;
      function bits(n) {
        seed=BigInt.asUintN(48,seed*25214903917n+11n);
        return Number(seed>>BigInt(48-n));
      }
      const random=()=>bits(24)/16777216;
      const vertices=[];
      const attempts=hasAurora ? 3000 : 1500;
      for (let i=0;i<attempts;i++) {
        const x=random()*2-1, y=random()*2-1, z=random()*2-1;
        const length=Math.hypot(x,y,z), radius=.0015+.001*random();
        if (length<=.1 || length>=1) continue;
        const yaw=Math.atan2(z,x), spin=(bits(26)*134217728+bits(27))/9007199254740992*Math.PI*2;
        const center=[x/length,y/length,z/length];
        const right=[-Math.sin(yaw),0,Math.cos(yaw)];
        const up=[-center[1]*right[2],Math.hypot(x,z)/length,center[1]*right[0]];
        const c=Math.cos(spin)*radius, s=Math.sin(spin)*radius;
        // 四周留出半个星宽，供边缘采样。
        for (const [u,v] of [[-2,-2],[2,-2],[2,2],[-2,-2],[2,2],[-2,2]]) {
          for (let k=0;k<3;k++) vertices.push(center[k]+right[k]*(u*c-v*s)+up[k]*(u*s+v*c));
          vertices.push(u,v);
        }
      }
      starField={vao:gl.createVertexArray(),count:vertices.length/5};
      gl.bindVertexArray(starField.vao);
      gl.bindBuffer(gl.ARRAY_BUFFER,gl.createBuffer());
      gl.bufferData(gl.ARRAY_BUFFER,new Float32Array(vertices),gl.STATIC_DRAW);
      gl.enableVertexAttribArray(loc.pos);
      gl.vertexAttribPointer(loc.pos,3,gl.FLOAT,false,20,0);
      gl.enableVertexAttribArray(loc.uv);
      gl.vertexAttribPointer(loc.uv,2,gl.FLOAT,false,20,12);
    }
    gl.bindVertexArray(starField.vao);
    gl.uniform1f(loc.blockMode,-3);
    gl.uniform2f(loc.starRotation,Math.cos(angle),Math.sin(angle));
    gl.enable(gl.BLEND);
    gl.blendFunc(gl.ONE,gl.ONE);
    gl.drawArrays(gl.TRIANGLES,0,starField.count);
    gl.disable(gl.BLEND);
    gl.bindVertexArray(null);
  }
  function applyLighting() {
    gl.uniform1i(loc.environment,dimension);
    gl.uniform1i(loc.skyMode,skyType);
    gl.uniform1f(loc.aurora,auroraVisible() ? auroraTime : 0);
    gl.uniform1i(loc.sourceSky,followSource?1:0);
    gl.uniform1i(loc.sourceLight,useSource?1:0);
    if (!sunlight.checked) {
      gl.clearColor(.078,.094,.113,1);
      gl.uniform4f(loc.sun,0,0,0,0);
      return;
    }
    prepareSky();
    const frame=useSource ? sampleSky(minutes) : null;
    if (frame) {
      gl.uniform3fv(loc.skyColor,frame.sky);
      gl.uniform3fv(loc.fogColor,frame.fog);
      gl.uniform1f(loc.stars,frame.stars);
    }
    const angle=followSource ? Math.PI/2+frame.sun : (minutes-360)*Math.PI/720;
    const altitude=Math.sin(angle), sun=Math.max(0,altitude), moon=Math.max(0,-altitude);
    const day=Math.min(1,Math.max(0,altitude*3+.5)), dusk=Math.exp(-24*altitude*altitude);
    const night=followSource ? Math.cos(frame.moon)>altitude : isNight();
    const x=followSource && night ? -Math.sin(frame.moon) : Math.cos(angle)*(night?-1:1);
    const y=followSource && night ? Math.cos(frame.moon) : Math.abs(altitude);
    const body=bodies[night?'moon':'sun'];
    const hideBody=followSource && (!profile.skylight || (profile.periodTicks===0 && frame.sun===frame.moon));
    gl.uniform1f(loc.radius,hideBody ? -1 : body ? (night ? .2 : .3) : 0);
    gl.uniform1i(loc.body,body?2:0);
    if (body) {
      gl.activeTexture(gl.TEXTURE2);
      gl.bindTexture(gl.TEXTURE_2D,body.tex);
      gl.activeTexture(gl.TEXTURE0);
    }
    gl.uniform4f(loc.sun,x,.94*y,.34*y,1);
    gl.uniform3f(loc.ambient,.31+.46*day+.14*dusk,.39+.42*day,.59+.26*day);
    gl.uniform3f(loc.direct,.54*Math.sqrt(sun)+.11*moon+.46*dusk,.47*sun+.16*moon+.2*dusk,.38*sun+.29*moon+.08*dusk);
    gl.uniform3f(loc.sky,day,dusk,moon);
    if (frame) {
      const floor=Math.max(0,Math.min(1,Number(profile.ambient)||0));
      const brightness=profile.skylight ? frame.factor : 0;
      const base=dimension===1 ? [.73,.61,.56] : dimension===2 ? [.64,.58,.70] : [.29,.32,.39];
      gl.uniform3fv(loc.ambient,base.map((v,i)=>Math.min(1,v+floor*.35+brightness*frame.light[i]*.46)));
      gl.uniform3fv(loc.direct,frame.light.map(c=>brightness*c*.46));
    } else if (dimension!==0) {
      if (dimension===1) gl.uniform3f(loc.ambient,.86,.71,.62);
      else gl.uniform3f(loc.ambient,.71,.67,.79);
      gl.uniform3f(loc.direct,0,0,0);
    }
  }
  function displayTime() {
    const n=Math.floor(minutes);
    if (n!==previousMinute || previousLight!==sunlight.checked) {
      if (previousMinute<0 || isNight(previousMinute)!==isNight(n)) displayBody();
      previousMinute=n;
      previousLight=sunlight.checked;
      clock.value=n;
      $('timeLabel').textContent=[Math.floor(n/60),n%60].map(v=>String(v).padStart(2,'0')).join(':');
      for (const b of document.querySelectorAll('[data-hour]')) {
        b.setAttribute('aria-pressed',String(sunlight.checked && n===b.dataset.hour*60));
      }
    }
    draw();
  }
  // 来源维度按周期刻数计时，缺省一昼夜 20 分钟。独立于材质动画，按可见时间推进，静止时不占用逐帧循环。
  function advanceClock() {
    const now=performance.now();
    minutes=(minutes+(now-lastClock)*rate*1440/(1000*cycleSeconds()))%1440;
    lastClock=now;
    displayTime();
  }
  function scheduleClock() {
    clearTimeout(cycleTimer);
    lastClock=0;
    if (!cycle.checked || !sunlight.checked || document.hidden || $('dayControls').hidden) return;
    lastClock=performance.now();
    const delay=Math.max(isTouch ? 100 : 50,Math.min(500,250/rate));
    function tick() {
      advanceClock();
      cycleTimer=setTimeout(tick,delay);
    }
    cycleTimer=setTimeout(tick,delay);
  }
  function setTime(n) {
    cycle.checked=false;
    sunlight.checked=true;
    minutes=n;
    scheduleClock();
    displayTime();
  }
  function changeRate() {
    if (cycle.checked && lastClock && !document.hidden && sunlight.checked) advanceClock();
    rate=Number(cycleRate.value);
    const seconds=cycleSeconds()/rate;
    $('dayLength').textContent='一昼夜 '+(seconds>=60 ? +((seconds/60).toFixed(2))+' 分钟' : +seconds.toFixed(2)+' 秒');
    scheduleClock();
  }
  cycleRate.onchange=changeRate;
  function updateEnvironment() {
    useSource=validProfile && environment.value==='source';
    followSource=useSource && skyMode.value==='follow';
    dimension=useSource ? (profile.skybox==='none'?1:profile.skybox==='end'?2:0)
        : dimensions.indexOf(environment.value);
    skyType=skyMode.value==='follow'?dimension:dimensions.indexOf(skyMode.value);
    $('dayControls').hidden=useSource ? !profile.periodTicks && (followSource || skyType!==0)
        : dimension!==0 && skyType!==0;
    if ($('dayControls').hidden) cycle.checked=false;
    lastClock=0;
    sunlight.checked=true;
    changeRate();
    displayTime();
  }
  if (environment && skyMode) {
    environment.onchange=skyMode.onchange=updateEnvironment;
    if(environment.value!=='overworld') updateEnvironment();
  }
  cycle.onchange=()=>{
    if (cycle.checked) sunlight.checked=true;
    scheduleClock();
    displayTime();
  };
  clock.oninput=()=>setTime(+clock.value);
  sunlight.onchange=()=>{
    if (!sunlight.checked) cycle.checked=false;
    scheduleClock();
    displayTime();
  };
  document.addEventListener('visibilitychange',scheduleClock);
  changeRate();
  for (const button of document.querySelectorAll('[data-hour]')) button.onclick=()=>setTime(button.dataset.hour*60);
  displayTime();


  let auroraTime=1;
  const hasAurora=validProfile && profile.aurora===true;
  function auroraVisible() {
    return hasAurora && followSource && skyType===0 && sunlight.checked;
  }
  function skyTick(tick) {
    if (!auroraVisible()) return false;
    auroraTime=1+tick/20;
    return true;
  }
  const animateDisplays = model.motion || (hasAurora && typeof startMotion==='function')
    ? startMotion({model, gl, texture, extraMeshes, makeMesh, draw, camera, cooling, skyTick}) : null;
  function setTouchInput(touch) {
    if (touch===isTouch) return;
    isTouch=touch;
    document.body.classList.toggle('touch',touch);
    capacity=touch ? 512 : 2048;
    if (!touch) indexed=false;
    if (cycle.checked) scheduleClock();
    if (touch) {
      hoverPoint=null;
      lockWanted=rightLook=false;
      if (document.pointerLockElement===canvas) document.exitPointerLock();
    }
    if (mode==='free') {
      mouseReleased=!touch && !locked;
      speedLabel.style.display=touch ? 'none' : 'inline';
    }
    updateChecks();
    updateModeLabel();
    updateModeTitle();
    updateSpeedLabel();
    updateStick();
    draw();
  }
  document.body.classList.toggle('touch',isTouch);
  document.addEventListener('pointerdown',e=>{
    if (e.pointerType==='touch') setTouchInput(true);
    else if (e.pointerType==='mouse' && !mobileDevice) setTouchInput(false);
  },true);
  document.addEventListener('touchstart',()=>setTouchInput(true),{capture:true,passive:true});
  window.addEventListener('resize', draw);
  if(region && model.entities?.length) toggleShowEntities();
  if(region && model.meta?.terrainSource?.view==='cave') {
    setMode('free');
    mouseReleased=!isTouch;
    updateModeLabel();
    updateModeTitle();
  }
  updateStick();
  draw();
}
