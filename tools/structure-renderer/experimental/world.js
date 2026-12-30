// Map the pack's declared controls to approximations when the original pass needs
// data absent from the snapshot. Never add any of these names to the pack's menu.
const sceneControls=new Set(('SHADER_STYLE SUN_ANGLE SHADOW_QUALITY SHADOW_SMOOTHING CLOUD_STYLE_DEFINE CLOUD_ALT1 CLOUD_SPEED_MULT '+
  'NIGHT_NEBULAE NIGHT_NEBULA_I AURORA_STYLE_DEFINE AURORA_CONDITION AURORA_SIZE RAINBOWS RAINBOW_STYLE_DEFINE LIGHT_COLOR_MULTS '+
  'ATM_FOG_MULT AMBIENT_MULT CAVE_LIGHTING XLIGHT_I XLIGHT_R XLIGHT_G XLIGHT_B NIGHT_STAR_AMOUNT ATM_COLOR_MULTS '+
  'WATER_STYLE_DEFINE WATER_REFLECT_QUALITY WAVING_WATER_VERTEX WATER_BUMPINESS WATER_SPEED_MULT WATER_SIZE_MULT WATER_ALPHA_MULT '+
  'WATER_REFRACTION_INTENSITY WATERCOLOR_R WATERCOLOR_G WATERCOLOR_B').split(' '));
function isSceneOption(key) {
  return sceneControls.has(key)||/^(?:ATM|LIGHT)_(?:MORNING|NOON|EVENING|NIGHT)_[RGBI]$/.test(key);
}
// 12 bytes per vertex. Use the actual UV derivatives so rotated and mirrored
// atlas faces keep the correct tangent frame.
function packVertexBasis(q) {
  const data=new ArrayBuffer(q.length/23*48), bytes=new Int8Array(data), uv=new Uint16Array(data);
  for (let i=0,j=0;i<q.length;i+=23) {
    const ax=q[i+5]-q[i],ay=q[i+6]-q[i+1],az=q[i+7]-q[i+2];
    const bx=q[i+15]-q[i],by=q[i+16]-q[i+1],bz=q[i+17]-q[i+2];
    const nx=ay*bz-az*by,ny=az*bx-ax*bz,nz=ax*by-ay*bx;
    const au=q[i+8]-q[i+3],av=q[i+9]-q[i+4],bu=q[i+18]-q[i+3],bv=q[i+19]-q[i+4];
    const tx=ax*bv-bx*av,ty=ay*bv-by*av,tz=az*bv-bz*av;
    const hand=au*bv<bu*av?-1:1;
    const ns=127/(Math.hypot(nx,ny,nz)||1), ts=hand*127/(Math.hypot(tx,ty,tz)||1);
    for (let k=0;k<4;k++,j+=12) {
      bytes[j]=Math.round(nx*ns); bytes[j+1]=Math.round(ny*ns); bytes[j+2]=Math.round(nz*ns);
      bytes[j+4]=Math.round(tx*ts);bytes[j+5]=Math.round(ty*ts);bytes[j+6]=Math.round(tz*ts);
      bytes[j+7]=hand*127;
      uv[j/2+4]=Math.round((q[i+3]+q[i+13])*32767.5);
      uv[j/2+5]=Math.round((q[i+4]+q[i+14])*32767.5);
    }
  }
  return bytes;
}
// Top-down sky columns, then flood into shaded cells from the bright side of
// each boundary. Only shadowed, passable cells need a queue entry.
function packSkyLight({size,states,grid},cubes,limit) {
  const [w,h,d]=size;
  let scale=Math.max(1,Math.ceil(Math.max(...size)/(limit-2)));
  const dim=n=>Math.ceil(n/scale)+2;
  while (dim(w)*dim(h)*dim(d)>8388608) scale++;
  const width=dim(w),height=dim(h),depth=dim(d),stride=width*depth;
  const levels=new Uint8Array(stride*height), opacity=new Uint8Array(levels.length);
  const faces=new Uint8Array(levels.length);
  const loss=Uint8Array.from(states,(s,i)=>{
    if(Number.isInteger(s.lightBlock)) return Math.max(0,Math.min(15,s.lightBlock));
    if(/\bminecraft:(?:(?:flowing_)?water|bubble_column|ice|\w+_leaves|leaves2?)\b/.test(s.id)) return 1;
    return cubes[i]?15:0;
  });
  for(let i=0,y=0;y<h;y++) for(let z=0;z<d;z++) {
    const row=(1+Math.floor(y/scale))*stride+(1+Math.floor(z/scale))*width+1;
    for(let x=0;x<w;x++,i++) {
      const id=grid[i];
      if(id<0||id>=states.length) continue;
      const j=row+Math.floor(x/scale);
      opacity[j]=Math.max(opacity[j],loss[id]);
      if(scale===1) faces[j]=states[id].lightFaces&63;
    }
  }
  // Only uninterrupted, vertical skylight stays at 15. Once filtered, it
  // travels like block light, including when continuing straight down.
  levels.fill(15);
  for(let z=1;z<depth-1;z++) for(let x=1;x<width-1;x++) {
    let open=15;
    for(let j=(height-2)*stride+z*width+x;j>=0;j-=stride) {
      if (opacity[j] || (faces[j]&2) || (faces[j+stride]&1)) open=0;
      levels[j]=open;
    }
  }
  // Visit the brightest frontier first. The cost depends on the destination,
  // so the first unobstructed arrival wins and each cell is linked at most once.
  const steps=[-stride,stride,-width,width,-1,1];
  const heads=new Int32Array(16).fill(-1),next=new Int32Array(levels.length);
  function enter(j,level) {
    const value=level-Math.max(scale,opacity[j]);
    if(value<=0) return;
    levels[j]=value;
    if(value<=scale) return;
    next[j]=heads[value];
    heads[value]=j;
  }
  for(let i=0;i<levels.length;i++) {
    if (levels[i]||opacity[i]===15) continue;
    for(let dir=0;dir<6;dir++) {
      const j=i+steps[dir];
      if(levels[j]!==15 || (faces[i] & (1<<dir)) || (faces[j] & (1<<(dir^1)))) continue;
      enter(i,15);
      break;
    }
  }
  for(let level=14;level>scale;level--) {
    for(let i=heads[level];i!==-1;i=next[i]) for(let dir=0;dir<6;dir++) {
      const j=i+steps[dir];
      if(levels[j]!==0 || (faces[i] & (1<<dir)) || (faces[j] & (1<<(dir^1)))) continue;
      enter(j,level);
    }
  }
  for(let i=0;i<levels.length;i++) levels[i]*=17;
  return {width,height,depth,scale,levels};
}
// Packs that sample lightmap directly expect block light on X and sky on Y.
// Approximate a clear, static light texture without player effects or flicker.
function packLightmap(dimension,minutes) {
  const map=new Uint8Array(16*16*4);
  const sun=Math.max(0,Math.min(1,Math.sin((minutes-360)*Math.PI/720)*2+.15));
  const curve=level=>level/(60-3*level);
  for(let sky=0;sky<16;sky++) for(let block=0;block<16;block++) {
    const i=(sky*16+block)*4;
    const daylight=dimension==='overworld'?curve(sky)*(.05+.95*sun):0;
    const ambient=dimension==='the_nether'?.13:dimension==='the_end'?.19:.035;
    const lamp=curve(block)*1.5;
    const channel=v=>Math.round(255*Math.min(1,ambient+.96*v));
    map[i]=channel(lamp+daylight*(.65+.35*sun));
    map[i+1]=channel(lamp*((lamp*.6+.4)*.6+.4)+daylight*(.73+.27*sun));
    map[i+2]=channel(lamp*(lamp*lamp*.6+.4)+daylight);
    map[i+3]=255;
  }
  return map;
}
// Approximate the biome vertex colour from the already tinted atlas sprite.
function packWaterTint(model,pixels) {
  const sprite=model.motion?.fluids?.water?.still;
  if (!sprite) return [1,1,1];
  const [left,top,width,height]=sprite;
  const sum=[0,0,0];
  for(let y=top;y<top+height;y++) for(let x=left;x<left+width;x++) {
    const i=(y*model.atlas.w+x)*4;
    for(let k=0;k<3;k++) sum[k]+=pixels[i+k]*pixels[i+3];
  }
  const peak=Math.max(...sum);
  return peak ? sum.map(v=>v/peak) : [1,1,1];
}
function packSunTilt(active) {
  const angle=Number(active.settings.get('SUN_ANGLE')??active.config.options.get('SUN_ANGLE')?.value??-1);
  return (Number.isFinite(angle)&&angle!==-1?angle:20)*Math.PI/180;
}
function cameraRelativeView(view,eye) {
  const relative=view.slice();
  for (let i=0;i<3;i++) relative[12+i]+=view[i]*eye[0]+view[i+4]*eye[1]+view[i+8]*eye[2];
  return relative;
}
// Invert a rigid light view (rotation and translation) without a general
// matrix inverse. The light projection is orthographic and centered on XY.
function inverseLightView(v) {
  const a=[v[0],v[4],v[8],0,v[1],v[5],v[9],0,v[2],v[6],v[10],0,0,0,0,1];
  for (let i=0;i<3;i++) a[12+i]=-(a[i]*v[12]+a[i+4]*v[13]+a[i+8]*v[14]);
  return a;
}
function inverseLightProjection(p) {
  return [1/p[0],0,0,0,0,1/p[5],0,0,0,0,1/p[10],0,0,0,-p[14]/p[10],1];
}
function makeWorldBridge({gl,program,size,maxDim,mat4,multiply,lookAt,hasWater}) {
  const names='Scene Eye Phenomena LightTint Weather Water WaterTint Wave Lamp Tint Screen PackSky Shadow Behind Clouds LightVP';
  const u=Object.fromEntries(names.split(' ').map(k=>[k,gl.getUniformLocation(program,'u'+k)]));
  const sun=gl.getUniformLocation(program,'uSun');
  let wave=[0,0,0],lastKey='';
  function bind(unit,tex) {
    gl.activeTexture(gl.TEXTURE0+unit);
    gl.bindTexture(gl.TEXTURE_2D,tex);
    gl.activeTexture(gl.TEXTURE0);
  }
  function water(on) {gl.uniform4f(u.Water,on?1:0,...wave);}
  function off() {
    gl.uniform4f(u.Scene,0,0,0,1);
    water(false);
  }
  function createShadowMaps(targets,res,pass) {
    const t=gl.TEXTURE_2D;
    function map(depth) {
      const tex=gl.createTexture();
      targets.all.push(tex);
      gl.bindTexture(t,tex);
      for (const k of [gl.TEXTURE_MAG_FILTER,gl.TEXTURE_MIN_FILTER]) gl.texParameteri(t,k,depth?gl.NEAREST:gl.LINEAR);
      for (const k of [gl.TEXTURE_WRAP_S,gl.TEXTURE_WRAP_T]) gl.texParameteri(t,k,gl.CLAMP_TO_EDGE);
      gl.texImage2D(t,0,depth?gl.DEPTH_COMPONENT24:gl.RGBA8,res,res,0,
        depth?gl.DEPTH_COMPONENT:gl.RGBA,depth?gl.UNSIGNED_INT:gl.UNSIGNED_BYTE,null);
      return tex;
    }
    function framebuffer(depth,colors) {
      const fbo=gl.createFramebuffer();
      gl.bindFramebuffer(gl.FRAMEBUFFER,fbo);
      gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.DEPTH_ATTACHMENT,t,depth,0);
      colors.forEach((tex,i)=>gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.COLOR_ATTACHMENT0+i,t,tex,0));
      gl.drawBuffers(colors.length?colors.map((_,i)=>gl.COLOR_ATTACHMENT0+i):[gl.NONE]);
      gl.readBuffer(gl.NONE);
      if (gl.checkFramebufferStatus(gl.FRAMEBUFFER)!==gl.FRAMEBUFFER_COMPLETE) {
        gl.deleteFramebuffer(fbo);
        throw Error('阴影图不可用');
      }
      return fbo;
    }
    gl.activeTexture(gl.TEXTURE5);
    targets.shadow=map(true);
    targets.shadowColors=[];
    const colors=(pass?.dest||[]).map(slot=>targets.shadowColors[slot]=map(false));
    targets.sunFbo=framebuffer(targets.shadow,colors);
    if (pass) {
      targets.opaqueShadow=map(true);
      targets.opaqueSunFbo=framebuffer(targets.opaqueShadow,[]);
    }
    bind(5,null);
  }
  function render(active,targets,info,seconds,drawShadow) {
    if (!active||!info.enabled) {off();return;}
    const {cam,minutes,cutLayer}=info;
    const {w,h}=targets;
    const get=(k,fallback)=>active.settings.get(k)??active.config.options.get(k)?.value??fallback;
    const num=(k,fallback)=>{const x=Number(get(k,fallback));return Number.isFinite(x)?x:fallback;};
    const flag=(k,fallback)=>get(k,String(fallback))==='true';
    const style=num('SHADER_STYLE',1);
    const tilt=packSunTilt(active);
    const angle=(minutes-360)*Math.PI/720,alt=Math.sin(angle);
    const side=alt<0?-1:1;
    const light=[Math.cos(angle)*side,Math.abs(alt)*Math.cos(tilt),Math.abs(alt)*Math.sin(tilt)];
    const quality=num('SHADOW_QUALITY',active.shadows?2:-1);
    const celestial=active.dimension==='overworld';
    const native=active.shadow;
    const maxRes=active.shadowFailure?1024:native?2048:4096;
    const res=!celestial || (!active.needsShadow && (quality<0 || alt<.035 || active.geometry)) ? 0 : Math.min(quality<=1?1024:quality<4?2048:4096,maxRes,gl.getParameter(gl.MAX_TEXTURE_SIZE));
    if (res) {
      const center=size.map(v=>v/2), radius=Math.hypot(...size)*.52;
      const eye=center.map((c,i)=>c+light[i]*radius*2);
      const proj=mat4();
      proj.fill(0);proj[0]=proj[5]=1/radius;proj[10]=-.5/radius;proj[14]=-1;proj[15]=1;
      const view=lookAt(mat4(),eye,center,Math.abs(light[1])>.995?[0,0,1]:[0,1,0]);
      const vp=multiply(mat4(),proj,view);
      // Shader packs pass positions relative to the camera into the light view.
      targets.shadowView=cameraRelativeView(view,cam.eye);
      targets.shadowProj=proj;
      const key=[minutes,res,cutLayer,tilt,info.showEntities,native?.animated?Math.floor(seconds*20):0].join('/');
      if (!targets.shadow || key!==lastKey || (native && info.shadowDirty)) {
        lastKey=key;
        if (!targets.shadow) createShadowMaps(targets,res,native);
        bind(5,null);
        gl.bindFramebuffer(gl.FRAMEBUFFER,targets.sunFbo);
        gl.viewport(0,0,res,res);
        gl.depthMask(true);
        gl.disable(gl.BLEND);
        gl.clear(gl.DEPTH_BUFFER_BIT);
        if (native) native.dest.forEach((_,i)=>gl.clearBufferfv(gl.COLOR,i,[1,1,1,1]));
        gl.uniform4f(sun,0,0,0,0);
        off();
        gl.enable(gl.POLYGON_OFFSET_FILL);gl.polygonOffset(1.2,2);
        const warp=gl.getUniformLocation(program,'uWarp');
        try {
          if (native) {
            drawShadow(vp,false);
            // shadowtex1 stops at opaque/cutout surfaces. Preserve it before
            // glass and water update shadowtex0 and the transmitted color.
            gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER,targets.opaqueSunFbo);
            gl.blitFramebuffer(0,0,res,res,0,0,res,res,gl.DEPTH_BUFFER_BIT,gl.NEAREST);
            gl.bindFramebuffer(gl.FRAMEBUFFER,targets.sunFbo);
            drawShadow(vp,true);
            if (targets.verify && gl.getError()!==gl.NO_ERROR) throw Error('原包阴影绘制异常');
          } else {
            gl.uniform2f(warp,active.warp,active.warp>0?.2:1);
            drawShadow(vp,false);
          }
        } finally {
          gl.useProgram(program);
          gl.uniform2f(warp,0,1);
          gl.disable(gl.POLYGON_OFFSET_FILL);
          gl.viewport(0,0,w,h);
          gl.bindFramebuffer(gl.FRAMEBUFFER,targets.fbo);
        }
      }
      gl.uniformMatrix4fv(u.LightVP,false,vp);
    }
    gl.uniform4f(sun,...light,1);
    targets.hasShadow=!!res;
    gl.uniform2f(gl.getUniformLocation(program,'uReceive'),active.warp,active.warp>0?.2:1);
    restore(targets);
    gl.uniform2f(u.Screen,w,h);
    gl.uniform3fv(u.Eye,cam.eye);
    gl.uniform4f(u.Scene,1,targets.sky && info.dimension===info.skyType?1:0,res?1/res:0,num('AMBIENT_MULT',100)/100);
    gl.uniform4f(u.Weather,num('NIGHT_STAR_AMOUNT',2),Math.min(4,num('CAVE_LIGHTING',100)/100),
      num('ATM_FOG_MULT',.9)*.34/Math.max(maxDim,48),style===1?1:0);
    const cloud=num('CLOUD_STYLE_DEFINE',-1);
    gl.uniform4f(u.Clouds,cloud===0?0:1,seconds*num('CLOUD_SPEED_MULT',100)/100,
      (cloud===1 || cloud===-1 && style===1?3.7:2.5)*Math.max(.5,num('CLOUD_ALT1',192)/192),
      flag('SHADOW_SMOOTHING',true)?1:0);
    const channel=['R','G','B'];
    // The standalone snapshot assumes clear weather and a full moon.
    const aurora=num('AURORA_STYLE_DEFINE',0), condition=num('AURORA_CONDITION',0);
    const ribbon=aurora===-1?(style===1?1:2):aurora;
    const rainbow=num('RAINBOW_STYLE_DEFINE',-1);
    gl.uniform4f(u.Phenomena,num('NIGHT_NEBULAE',-1)===1?num('NIGHT_NEBULA_I',100)/100:0,
      condition===2||condition===3?0:ribbon,num('RAINBOWS',0)===3?(rainbow===-1?(style===1?1:2):rainbow):0,num('AURORA_SIZE',1));
    const tint=prefix=>channel.map(c=>{
      if (!flag(prefix+'_COLOR_MULTS',false)) return 1;
      const mult=period=>num(prefix+'_'+period+'_'+c,1)*num(prefix+'_'+period+'_I',1);
      const amount=Math.min(1,Math.abs(alt)*3);
      return mult(alt>0?'NOON':'NIGHT')*amount+mult(minutes<720?'MORNING':'EVENING')*(1-amount);
    });
    gl.uniform3fv(u.Tint,tint('ATM'));
    gl.uniform3fv(u.LightTint,tint('LIGHT'));
    gl.uniform3fv(u.Lamp,channel.map(c=>num('XLIGHT_'+c,1)*num('XLIGHT_I',1)));
    gl.uniform3fv(u.WaterTint,channel.map(c=>num('WATERCOLOR_'+c,100)/100));
    const waterStyle=num('WATER_STYLE_DEFINE',-1);
    const mode=waterStyle===-1?(style===1?1:3):waterStyle;
    const bump=num('WATER_BUMPINESS',1)*(mode===1?.16:mode===2?.65:1);
    wave=[seconds*num('WATER_SPEED_MULT',1),100/Math.max(10,num('WATER_SIZE_MULT',100)),flag('WAVING_WATER_VERTEX',true)?bump:0];
    gl.uniform4f(u.Wave,bump,num('WATER_REFRACTION_INTENSITY',1),num('WATER_ALPHA_MULT',100)/100,
      num('WATER_REFLECT_QUALITY',1)<0?0:1);
    water(false);
  }
  function restore(targets) {
    gl.uniform1i(u.Shadow,5);bind(5,targets.hasShadow?targets.shadow:targets.white);
    gl.uniform1i(u.PackSky,6);bind(6,targets.sky||targets.white);
    gl.uniform1i(u.Behind,7);bind(7,targets.behind||targets.white);
  }
  return {render,water,hasWater,restore};
}
