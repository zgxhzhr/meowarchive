// Extra scene inputs for shader packs. Only the experimental page includes these hooks.
module.exports=function installScene(hook) {
  hook('  pixels=null;', '  model.packWaterTint=packWaterTint(model,pixels);\n  pixels=null;');
  hook('      if (uSkyMode==1) {',`      if (uSkyMode!=0 && uScene.y>.5) {
        fragColor=vec4(texture(uPackSky,gl_FragCoord.xy/uScreen).rgb,1.);
        return;
      }
      if (uSkyMode==1) {`);
  hook('    const field=buildBlockLight(', '    const field=model.packLights=buildBlockLight(');
  // Keep state IDs through the viewer's spatial subdivision for mc_Entity.
  hook('dir,exterior);','dir,exterior,state);');
  hook('dir,interfaces);','dir,interfaces,state);');
  hook('function bucketFaces(face,out,dir,batch)', 'function bucketFaces(face,out,dir,batch,state)');
  hook('part=>uploadFaces(face,part,dir,batch)', 'part=>uploadFaces(face,part,dir,batch,state)');
  hook('function uploadFaces(face,out,dir,batch)', 'function uploadFaces(face,out,dir,batch,state)');
  hook('    m.dir=dir;', '    m.state=state; m.dir=dir;');
  hook('      m.translucent=alpha;', '      m.state=state; m.translucent=alpha;');
  hook('      cap.translucent=alpha;', '      cap.state=state; cap.translucent=alpha;');
  // The combined mesh has no per-instance material or local block origin.
  // Reuse the individual VAOs already kept for slicing in the experimental page.
  hook('if (ranges.length || m.translucent || m.cull || !mergeSmall(faces,a)) surface.push(m);','surface.push(m);');
  hook('        m.translucent=q!==st.q;', '        m.state=i; m.translucent=q!==st.q;');
  hook('      if (m.ranges) drawRanges(m);','      if (loc!==sceneLoc) packs.material(m.state);\n      if (m.ranges) drawRanges(m);');
  hook('    if (culling) gl.disable(gl.CULL_FACE);','    if (loc!==sceneLoc) packs.material(-1);\n    if (culling) gl.disable(gl.CULL_FACE);');
  hook('    attr(loc.col,3,20);',`    attr(loc.col,3,20);
    upload(gl.ARRAY_BUFFER,packVertexBasis(q));
    for (let a=4;a<=6;a++) {
      gl.enableVertexAttribArray(a);
      gl.vertexAttribPointer(a,a===4?3:a===5?4:2,a===6?gl.UNSIGNED_SHORT:gl.BYTE,true,12,4*(a-4));
    }`);
  hook('  in vec3 aPos;','  uniform vec4 uWater; uniform vec2 uWarp;\n  in vec3 aPos;');
  hook('uVP * vec4(p, 1.0);',`uVP * vec4(p, 1.0);
    if (uWarp.x>0.) {
      gl_Position.xy/=1.-uWarp.x+length(gl_Position.xy)*uWarp.x;
      gl_Position.z*=uWarp.y;
    }`);
  hook('    p += aOff;',`    p += aOff;
    if (uWater.x>0.) {
      float t=uWater.y;
      vec2 s=p.xz*uWater.z;
      p.y+=uWater.w*(.024*sin(dot(s,vec2(1.2,.75))+1.7*t)+.014*sin(dot(s,vec2(-.6,2.1))-1.2*t));
    }`);
  hook('uniform vec3 uAmbient, uDirect, uSky;', 'uniform vec3 uAmbient, uDirect;');
  hook('  uniform vec4 uSun;',`  uniform vec4 uSun;
  uniform vec3 uSky;
  uniform vec4 uWater, uWave, uWeather, uScene, uClouds, uPhenomena;
  uniform vec3 uLightTint;
  uniform vec3 uTint, uEye, uLamp, uWaterTint;
  uniform vec2 uScreen,uReceive;
  uniform mat4 uLightVP;
  uniform sampler2D uShadow, uPackSky, uBehind;
  float hashSky(vec2 p) {
    vec3 q=fract(p.xyx*vec3(.1031,.11369,.13787));
    q+=dot(q,q.yzx+19.19);
    return fract((q.x+q.y)*q.z);
  }
  float cloudNoise(vec2 p) {
    vec2 cell=floor(p),f=fract(p);
    f=f*f*(3.-2.*f);
    return mix(mix(hashSky(cell),hashSky(cell+vec2(1,0)),f.x),
               mix(hashSky(cell+vec2(0,1)),hashSky(cell+1.),f.x),f.y);
  }
  float cloudCover(vec3 d) {
    if (uClouds.x<=0. || d.y<=.01) return 0.;
    vec2 p=d.xz/(d.y+.025)*uClouds.z+uEye.xz*.016+vec2(uClouds.y*.015,0.);
    float v=cloudNoise(p)*.55+cloudNoise(p*2.4)*.3+cloudNoise(p*5.1)*.15;
    return smoothstep(.48,.7,v)*smoothstep(.01,.18,d.y);
  }
  vec3 packSky(vec3 sky,vec3 ray) {
    if (uScene.y>.5) sky=texture(uPackSky,gl_FragCoord.xy/uScreen).rgb;
    vec2 p=ray.xz/(ray.y+1.15);
    float night=(1.-uSky.x)*smoothstep(.01,.28,ray.y);
    if (uScene.y<.5 && night>0.) {
      float star=hashSky(floor(p*430.));
      sky+=night*step(1.-.00065*uWeather.x,star)*vec3(.75,.82,1.);
    }
    if (night>.01 && uPhenomena.x>0.) {
      float band=ray.y-.44+.53*ray.x-.19*ray.z;
      float dust=cloudNoise(p*11.)*.6+cloudNoise(p*24.)*.25+cloudNoise(p*55.)*.15;
      sky+=night*uPhenomena.x*exp(-9.*band*band)*pow(dust,3.)*vec3(.31,.23,.58);
    }
    if (night>.01 && uPhenomena.y>0.) {
      float a=ray.x*3.5+ray.z*2.+uClouds.y*.035;
      float arc=ray.y-.28-.1*sin(a)-.04*sin(4.*a);
      float peak=exp(-abs(arc)*12./max(.1,uPhenomena.w));
      float folds=.5+.5*cloudNoise(vec2(a*31.,uClouds.y*.1));
      vec3 hue=mix(vec3(.04,.36,.23),vec3(.26,.09,.4),smoothstep(.02,.25,arc));
      sky+=night*peak*hue*folds*smoothstep(.1,.65,-ray.z)*(uPhenomena.y==1.?.54:1.);
    }
    if (uPhenomena.z>0. && ray.y>0.) {
      float d=(dot(ray,-normalize(uSun.xyz))-.75)*22.;
      if (uPhenomena.z==1.) d=floor(d*4.+.5)*.25;
      vec3 tint=.5+.5*cos(vec3(0.,2.1,4.2)+d*2.7);
      sky+=tint*uSky.x*.32*max(0.,1.-d*d);
    }
    float clouds=cloudCover(ray);
    vec3 cloudColor=mix(vec3(.065,.085,.16),vec3(.94,.96,1.),uSky.x);
    return mix(sky,cloudColor,clouds*.78)*uTint;
  }
  float visibility(vec3 p) {
    if (uScene.z<=0.) return 1.;
    vec3 uv=(uLightVP*vec4(p,1.)).xyz;
    uv.xy/=1.-uReceive.x+length(uv.xy)*uReceive.x;
    uv.z*=uReceive.y;
    uv=uv*.5+.5;
    if (any(lessThan(uv,vec3(0.)))||any(greaterThan(uv,vec3(1.)))) return 1.;
    float lit=0.;
    for(int x=-1;x<=1;x++) for(int y=-1;y<=1;y++) {
      float z=texture(uShadow,uv.xy+vec2(x,y)*uScene.z*uClouds.w).r;
      lit+=step(uv.z-uScene.z*.45,z);
    }
    return lit/9.;
  }`);
  hook('      if (sun>.9) {',`      if(uScene.x>0.) sky=packSky(sky,ray);
      if (sun>.9 && (uScene.y<.5 || uWeather.w>.5)) {`);
  hook('      vec3 skyLight=uAmbient*(1.-.24*shade)+uDirect*direct;',`      if (uScene.z>0.) direct*=visibility(p+normal*.08);
      vec3 skyLight=uAmbient*(1.-.24*shade)+uDirect*direct;
      if (uScene.x>0.) {
        // The scene texture is already gamma encoded. Apply ambient gain only to
        // indirect light, and reserve the cave boost for deep occlusion.
        float cave=smoothstep(.86,1.,shade);
        float ambient=pow(max(uScene.w,0.),.45)*mix(1.,sqrt(uWeather.y),cave);
        skyLight=(uAmbient*ambient*(.76-.53*shade)+uDirect*direct)*uLightTint;
      }`);
  hook('      rgb*=max(skyLight,warm)', `      if(uScene.x>0.) warm*=uLamp;
      rgb*=max(skyLight,warm)`);
  hook('    fragColor = vec4(rgb, c.a * uAlpha);',`    if(uScene.x>0. && uSun.w>0.) {
      if(uWater.x>0.) {
        vec2 p=vWorld.xz*uWater.z;
        float t=uWater.y;
        vec2 waves=vec2(sin(dot(p,vec2(3.,1.))+t*2.),cos(dot(p,vec2(2.,-2.))-t*1.5));
        waves+=.52*vec2(cos(7.*p.y+3.*t),sin(8.*p.x-t*3.5));
        vec3 n=normalize(normal+waves.xyy*vec3(.09,0.,.08)*uWave.x);
        vec3 v=normalize(uEye-vWorld),r=reflect(-v,n);
        float fresnel=.07+.80*pow(1.-clamp(dot(v,n),0.,1.),4.);
        vec3 behind=texture(uBehind,clamp(gl_FragCoord.xy/uScreen+waves*.0018*uWave.y,0.,1.)).rgb;
        vec3 reflection=mix(vec3(.04,.075,.14),vec3(.46,.71,.98),uSky.x)*uTint;
        reflection+=uDirect*pow(max(dot(r,normalize(uSun.xyz)),0.),180.)*2.5;
        rgb=mix(mix(rgb*uWaterTint,behind,.32),reflection,uWave.w*fresnel*smoothstep(-.12,.3,r.y));
        c.a=clamp(c.a*uWave.z,0.,1.);
      }
      float fog=1.-exp(-pow(length(uEye-vWorld)*uWeather.z,2.));
      rgb=mix(rgb,uTint*mix(vec3(.06,.09,.16),vec3(.67,.8,.9),uSky.x),fog*.8);
    }
    fragColor = vec4(rgb, c.a * uAlpha);`);
  hook('    const vp = multiply(mat4(), proj, view);',`    const vp = multiply(mat4(), proj, view);
    packs.world({cam,mode,view,proj,minutes,cut:cutPlane(),cutLayer,dimension,skyType,xray,showEntities,
      shadowDirty:extraMeshes.some(m=>m.dirty),enabled:sunlight.checked},(lightVP,translucent=false,shadowLoc)=>{
      planes.fill(0);
      if (!shadowLoc) {
        gl.uniformMatrix4fv(loc.vp,false,lightVP);
        gl.uniform1f(loc.cut,cutPlane());gl.uniform1f(loc.cutLayer,cutLayer);
        gl.uniform1f(loc.alpha,1);
      }
      gl.activeTexture(gl.TEXTURE0);gl.bindTexture(gl.TEXTURE_2D,texture);
      drawPass(translucent,cutLayer<size[1]?section:surface,cam.eye,true,shadowLoc||sceneLoc);
    });`);
  hook('    drawPass(true,batch,cam.eye);','    packs.captureWater();\n    drawPass(true,batch,cam.eye);');
  hook('      if (!m.count) continue;',`      if (!m.count) continue;
      if (loc!==sceneLoc) packs.material(m.ensure?(m.translucent?'water':'lava'):-1);
      else if (m.ensure && m.translucent) {
        if (packs.queueWater(m)) continue;
        packs.water(true);
      }`);
  hook('    }\n    if (showEntities) {',`      if (loc!==sceneLoc) packs.material(-1);
      else if (m.ensure && m.translucent) packs.water(false);
    }
    if (showEntities) {`);
  hook('    if (animateDisplays?.(t)) draw();','    if (animateDisplays?.(t)) draw();\n    packs.tick(t);');
}
