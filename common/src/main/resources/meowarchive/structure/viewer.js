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
  const {grid} = model;

  const canvas = document.getElementById('view');
  const gl = canvas.getContext('webgl2', {antialias: true, alpha: false});
  if (!gl) {
    canvas.outerHTML = '<p style="padding:32px;line-height:1.8">当前浏览器不支持 WebGL2，请在系统浏览器（Chrome / Edge / Safari）中打开本文件。</p>';
    return;
  }
  const size = model.size;
  const maxDim = Math.max(size[0], size[1], size[2]);
  const center = [size[0] / 2, size[1] / 2, size[2] / 2];
  // 触屏设备隐藏依赖鼠标锁定和键盘的自由视角相关按钮
  const isTouch = !!(window.matchMedia && matchMedia('(hover: none) and (pointer: coarse)').matches);

  // 仅完整、六面不透明的单位立方体可遮挡相邻面。镂空材质和自定义几何保留原模型。
  function cubeFaces(st) {
    const q = st.q, {w,h} = model.atlas;
    if (st.translucent || st.qAlpha?.length || q.length !== 138) return null;
    const dirs = [];
    for (let i=0; i<138; i+=23) {
      let mask=0, first, left=w, top=h, right=0, bottom=0;
      for (let j=i; j<i+20; j+=5) {
        const x=q[j], y=q[j+1], z=q[j+2];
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
      if ((right-left+1)*(bottom-top+1)>65536 || dir<0 || dirs.includes(dir) || left<0 || top<0 || right>=w || bottom>=h) return null;
      for (let y=top; y<=bottom; y++) for (let x=left; x<=right; x++) {
        if (pixels[(y*w+x)*4+3]!==255) return null;
      }
      dirs.push(dir);
    }
    return dirs;
  }

  const VS = `#version 300 es
  in vec3 aPos; in vec2 aUV; in vec3 aCol; in vec3 aOff;
  uniform mat4 uVP; uniform float uBlockMode; uniform vec2 uSpin;
  centroid out vec2 vUV; out vec3 vCol; out float vY; out float vLayer;
  void main() {
    vec3 p = aPos;
    if (uBlockMode > 1.5) {
      // 录制时已包含展示生物的缩放和俯角，仅绕局部方块中心的 Y 轴旋转。
      p.xz = mat2(uSpin.x, -uSpin.y, uSpin.y, uSpin.x) * (p.xz - 0.5) + 0.5;
    }
    p += aOff;
    vY = p.y; vUV = aUV; vCol = aCol;
    vLayer = uBlockMode > 0.5 ? aOff.y : -1.0;
    gl_Position = uVP * vec4(p, 1.0);
  }`;

  const FS = `#version 300 es
  precision highp float;
  centroid in vec2 vUV; in vec3 vCol; in float vY; in float vLayer;
  uniform sampler2D uTex; uniform float uCut; uniform float uCutLayer; uniform float uAlpha;
  out vec4 fragColor;
  void main() {
    if (vLayer >= 0.0) {
      if (vLayer >= uCutLayer - 0.001) discard;
    } else if (vY > uCut + 0.001) discard;
    vec4 c = texture(uTex, vUV);
    if (c.a < 0.05) discard;
    fragColor = vec4(c.rgb * vCol, c.a * uAlpha);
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
  function makeMesh(q, offsets, buffers) {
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
    const mesh={count:n*6,vao:gl.createVertexArray(),offsets:offsets.length/3,translucent:false};
    const box=bounds(vertices,8);
    mesh.box=bounds(offsets,3).map((v,i)=>v+box[i]);
    mesh.type=index.BYTES_PER_ELEMENT===2 ? gl.UNSIGNED_SHORT : gl.UNSIGNED_INT;
    gl.bindVertexArray(mesh.vao);
    function upload(target,data) {
      const buffer=gl.createBuffer();
      if (buffers) buffers.push(buffer);
      gl.bindBuffer(target,buffer);
      gl.bufferData(target,data,gl.STATIC_DRAW);
    }
    function attr(location,size,start,stride=32) {
      gl.enableVertexAttribArray(location);
      gl.vertexAttribPointer(location,size,gl.FLOAT,false,stride,start);
    }
    upload(gl.ARRAY_BUFFER,vertices);
    attr(loc.pos,3,0);
    attr(loc.uv,2,12);
    attr(loc.col,3,20);
    upload(gl.ELEMENT_ARRAY_BUFFER,index);
    upload(gl.ARRAY_BUFFER,offsets);
    attr(loc.off,3,0,0);
    gl.vertexAttribDivisor(loc.off,1);
    gl.bindVertexArray(null);
    return mesh;
  }

  // 保留全模型给透视、剖切和穿入实体内部时使用。普通视角只提交外露面。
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
  const meshes = [], surface = [];
  const cubes = model.states.map(cubeFaces);
  function visibleFaces(q, a, dirs) {
    const [w,h,d]=size, stride=w*d;
    const delta=[-1,1,-stride,stride,-w,w];
    const out=new Float32Array(a.length);
    for (let j=0; j<6; j++) {
      const dir=dirs[j], axis=dir>>1, edge=dir%2 ? size[axis]-1 : 0;
      let n=0;
      for (let k=0; k<a.length; k+=3) {
        const x=a[k], y=a[k+1], z=a[k+2];
        if (a[k+axis]!==edge && cubes[grid[y*stride+z*w+x+delta[dir]]]) continue;
        out[n++]=x; out[n++]=y; out[n++]=z;
      }
      if (!n) continue;
      // 依外法线方向分桶。相机移动后按坐标截取朝向相机的实例前缀，无需重传。
      const edgeCount=size[axis], counts=new Uint32Array(edgeCount+1);
      const bucket=k=>dir%2 ? out[k+axis] : edgeCount-1-out[k+axis];
      for (let k=0; k<n; k+=3) counts[bucket(k)+1]++;
      for (let k=1; k<=edgeCount; k++) counts[k]+=counts[k-1];
      const sorted=new Float32Array(n);
      for (let k=0; k<n; k+=3) {
        let l=3*counts[bucket(k)]++;
        sorted[l]=out[k]; sorted[l+1]=out[k+1]; sorted[l+2]=out[k+2];
      }
      const m=makeMesh(q.subarray(j*23,j*23+23),sorted);
      m.dir=dir;
      m.counts=counts;
      surface.push(m);
    }
  }
  for (let i=0; i<model.states.length; i++) {
    const st=model.states[i], a=model.instances[i];
    if (!a.length) continue;
    // 坐标按层排列。剖切时直接截断实例数，不再把上方所有方块送进 GPU。
    const levels=new Uint32Array(size[1]+1);
    for (let k=1; k<a.length; k+=3) levels[a[k]+1]++;
    for (let y=1; y<levels.length; y++) levels[y]+=levels[y-1];
    for (const q of [st.q,st.qAlpha]) {
      if (!q || !q.length) continue;
      const m=makeMesh(q,a);
      m.translucent=q!==st.q;
      m.levels=levels;
      meshes.push(m);
      if (cubes[i] && a.length>=384) visibleFaces(q,a,cubes[i]);
      else if (m.translucent || !mergeSmall(q,a)) surface.push(m);
    }
    st.q=st.qAlpha=null;
  }
  model.instances=null;
  // 额外几何不按方块分层，仍按顶点位置裁切。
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

  // 展示生物属于方块本身，不受工具栏「生物」开关控制。
  const displays = [];
  for (const group of model.motion?.spawners || []) {
    const offsets = new Float32Array(group.offsets);
    group.angle = 0;
    for (const q of [group.q, group.qAlpha]) {
      if (!q?.length) continue;
      inset(q);
      const mesh = makeMesh(q, offsets);
      mesh.translucent = q===group.qAlpha;
      mesh.group = group;
      displays.push(mesh);
    }
    group.q = group.qAlpha = group.offsets = null;
  }
  model.extra=model.extraAlpha=model.entityExtra=model.entityAlpha=null;
  // 第五字段标记的额外几何恢复为普通状态索引，供拾取和碰撞使用。
  for (let i of model.hidden) grid[i]-=model.states.length;
  model.hidden=null;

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
  const target = center.slice();

  // 自由视角：眼睛坐标 + 朝向角，与轨道相机来回切换
  let mode = 'orbit';
  const eye = [0, 0, 0];
  let fy = 0, fp = 0;
  let locked = false;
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
    if (next === 'free') {
      const e = orbitEye();
      eye[0] = e[0]; eye[1] = e[1]; eye[2] = e[2];
      let dx = target[0] - e[0], dy = target[1] - e[1], dz = target[2] - e[2];
      const len = Math.hypot(dx, dy, dz) || 1;
      dx /= len; dy /= len; dz /= len;
      fp = Math.asin(Math.max(-1, Math.min(1, dy)));
      fy = Math.atan2(-dx, -dz);
      mode = 'free';
      modeBtn.textContent = isTouch ? '自由视角' : '自由视角 · Esc 退出';
      modeBtn.title = isTouch ? '拖动屏幕环视，左下摇杆移动' : 'WASD 移动，空格/Shift 升降，鼠标环视，滚轮调速，Esc 回到轨道视角';
      speedLabel.style.display = isTouch ? 'none' : 'inline';
      updateSpeedLabel();
    } else {
      mode = 'orbit';
      keys.clear();
      if (document.pointerLockElement) document.exitPointerLock();
      modeBtn.textContent = '轨道视角';
      modeBtn.title = '点击切换自由飞行视角';
      speedLabel.style.display = 'none';
    }
    updateStick();
    draw();
  }

  function moveFree(dt) {
    let speed = maxDim * 0.55 * flySpeed * dt;
    if (keys.has('ControlLeft') || keys.has('ControlRight')) speed *= 3;
    const d = viewDir();
    const rx = Math.cos(fy), rz = -Math.sin(fy);
    let mx = 0, my = 0, mz = 0;
    if (keys.has('KeyW') || keys.has('ArrowUp')) { mx += d[0]; my += d[1]; mz += d[2]; }
    if (keys.has('KeyS') || keys.has('ArrowDown')) { mx -= d[0]; my -= d[1]; mz -= d[2]; }
    if (keys.has('KeyD') || keys.has('ArrowRight')) { mx += rx; mz += rz; }
    if (keys.has('KeyA') || keys.has('ArrowLeft')) { mx -= rx; mz -= rz; }
    if (keys.has('Space')) my += 1;
    if (keys.has('ShiftLeft') || keys.has('ShiftRight')) my -= 1;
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
    // 不开穿墙时相机被方块挡住：逐轴试探，撞墙就停在这个轴上
    for (let a = 0; a < 3; a++) {
      const old = eye[a];
      eye[a] += step[a];
      if (blockedAt(eye)) eye[a] = old;
    }
  }

  function cutPlane() {
    if (cutLayer <= 0) return -1;
    return cutLayer >= size[1] ? 1.0e9 : cutLayer;
  }

  function solidAt(x, y, z) {
    const ix = Math.floor(x), iy = Math.floor(y), iz = Math.floor(z);
    if (ix < 0 || iy < 0 || iz < 0 || ix >= size[0] || iy >= size[1] || iz >= size[2]) {
      return false;
    }
    // 隐藏层不参与碰撞
    if (iy + 0.5 > cutPlane()) return false;
    const st = grid[(iy * size[2] + iz) * size[0] + ix];
    if (st < 0) return false;
    // 半透明方块不挡路
    return !model.states[st].translucent;
  }

  function blockedAt(p) {
    const r = 0.2;
    return solidAt(p[0], p[1], p[2])
        || solidAt(p[0] + r, p[1], p[2]) || solidAt(p[0] - r, p[1], p[2])
        || solidAt(p[0], p[1] + r, p[2]) || solidAt(p[0], p[1] - r, p[2])
        || solidAt(p[0], p[1], p[2] + r) || solidAt(p[0], p[1], p[2] - r);
  }

  // 同一刷新周期内的旋转、缩放、摇杆和剖切请求合为一次绘制。
  let interacting=false, settle=0;
  function draw() {
    if (!rafId) rafId=requestAnimationFrame(frame);
  }
  function motion() {
    interacting=true;
    draw();
  }
  function frame(t) {
    rafId=0;
    if (mode==='free' && (keys.size || joyActive)) {
      moveFree(lastT ? Math.min((t-lastT)/1000,0.1) : 0.016);
      lastT=t;
      motion();
    } else lastT=0;
    const fast=isTouch && interacting;
    if (fast) {
      clearTimeout(settle);
      settle=setTimeout(()=>{interacting=false;draw()},180);
    }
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
    const dpr=Math.min(window.devicePixelRatio||1, fast ? Math.min(1.25,Math.sqrt(520000/(cw*ch))) : 2);
    const w=Math.max(1,Math.floor(cw*dpr));
    const h=Math.max(1,Math.floor(ch*dpr));
    if (canvas.width !== w || canvas.height !== h) {
      canvas.width = w; canvas.height = h;
    }
    gl.viewport(0, 0, w, h);
    gl.clearColor(0.078, 0.094, 0.113, 1);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    gl.enable(gl.DEPTH_TEST);
    gl.depthFunc(gl.LEQUAL);
    gl.disable(gl.CULL_FACE);

    const proj = perspective(mat4(), Math.PI / 4, cw / ch, 0.1, maxDim * 12);
    const cam = camera();
    const view = lookAt(mat4(), cam.eye, cam.at, [0, 1, 0]);
    const vp = multiply(mat4(), proj, view);
    gl.uniformMatrix4fv(loc.vp, false, vp);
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
    const batch = xray || cutLayer<size[1] || blockedAt(cam.eye) ? meshes : surface;
    drawPass(false,batch,cam.eye);
    // 半透明：最后画，关掉深度写入；透视模式下也要一起变淡，别留一层实心壳
    gl.enable(gl.BLEND);
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
    gl.depthMask(false);
    gl.uniform1f(loc.alpha, xray ? 0.22 : 1.0);
    drawPass(true,batch,cam.eye);
    gl.depthMask(true);
    gl.disable(gl.BLEND);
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
  function drawPass(translucent,batch,eye) {
    gl.uniform1f(loc.blockMode, 1.0);
    for (const m of batch) {
      if (m.translucent !== translucent || outside(m.box)) continue;
      let count=m.levels ? m.levels[cutLayer] : m.offsets;
      if (m.counts) {
        const axis=m.dir>>1, d=m.dir%2 ? eye[axis] : size[axis]-eye[axis];
        if (d<1) continue;
        count=m.counts[Math.min(size[axis],Math.floor(d))-1];
      }
      if (!count) continue;
      gl.bindVertexArray(m.vao);
      gl.drawElementsInstanced(gl.TRIANGLES, m.count, m.type, 0, count);
    }
    if (displays.length) {
      gl.uniform1f(loc.blockMode, 2.0);
      for (const m of displays) {
        if (m.translucent !== translucent) continue;
        const angle = m.group.angle;
        gl.uniform2f(loc.spin, Math.cos(angle), Math.sin(angle));
        gl.bindVertexArray(m.vao);
        gl.drawElementsInstanced(gl.TRIANGLES, m.count, m.type, 0, m.offsets);
      }
    }
    gl.uniform1f(loc.blockMode, 0.0);
    for (const m of extraMeshes) {
      if (m.count === 0 || m.translucent !== translucent) continue;
      gl.bindVertexArray(m.vao);
      gl.drawElementsInstanced(gl.TRIANGLES, m.count, m.type, 0, 1);
    }
    if (showEntities) {
      for (const m of entityMeshes) {
        if (m.count === 0 || m.translucent !== translucent) continue;
        gl.bindVertexArray(m.vao);
        gl.drawElementsInstanced(gl.TRIANGLES, m.count, m.type, 0, 1);
      }
    }
    gl.bindVertexArray(null);
  }

  // ===== 交互 =====
  let dragging = 0, lastX = 0, lastY = 0, moved = 0;
  let lastTouchTime = 0;
  canvas.addEventListener('contextmenu', e => e.preventDefault());
  canvas.addEventListener('mousedown', e => {
    if (Date.now() - lastTouchTime < 700) return;
    if (mode === 'free') {
      // 自由视角下点击只是抢回鼠标指针，不是拾取
      if (!locked) lockPointer();
      return;
    }
    dragging = e.button === 2 || e.shiftKey ? 2 : 1;
    lastX = e.clientX; lastY = e.clientY; moved = 0;
  });
  window.addEventListener('mouseup', e => {
    if (mode === 'orbit' && dragging === 1 && moved < 4) pick(e);
    dragging = 0;
  });
  window.addEventListener('mousemove', e => {
    if (mode === 'free') {
      if (!locked) return;
      fy -= e.movementX * 0.0025;
      fp = Math.max(-1.54, Math.min(1.54, fp - e.movementY * 0.0025));
      motion();
      return;
    }
    if (!dragging) return;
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
      flySpeed = Math.max(0.1, Math.min(8, flySpeed * Math.exp(-e.deltaY * 0.0015)));
      updateSpeedLabel();
      return;
    }
    dist = Math.max(maxDim * 0.25, Math.min(maxDim * 8, dist * Math.exp(e.deltaY * 0.0012)));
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
        dist = Math.max(maxDim * 0.25, Math.min(maxDim * 8, dist * (tPinchDist / p.dist)));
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
  function resetJoy() {
    joyId = null; joyActive = false; joyX = 0; joyY = 0;
    knob.style.transform = '';
  }
  function updateStick() {
    const show = isTouch && mode === 'free';
    stick.style.display = show ? 'block' : 'none';
    if (!show) resetJoy();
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
    try {
      const pending = canvas.requestPointerLock();
      // 浏览器可能因为用户手势/沙箱拒绝，别让它冒成未捕获异常
      if (pending && typeof pending.catch === 'function') pending.catch(() => {});
    } catch (err) {
    }
  }

  const modeBtn = document.getElementById('mode');
  const xrayBtn = document.getElementById('xray');
  xrayBtn.addEventListener('click', () => {
    xray = !xray;
    xrayBtn.textContent = xray ? '透视：开' : '透视：关';
    draw();
  });
  const noclipBtn = document.getElementById('noclip');
  noclipBtn.addEventListener('click', () => {
    noclip = !noclip;
    noclipBtn.textContent = noclip ? '穿墙：开' : '穿墙：关';
  });
  const showEntBtn = document.getElementById('showEnt');
  showEntBtn.addEventListener('click', () => {
    showEntities = !showEntities;
    showEntBtn.textContent = showEntities ? '生物：开' : '生物：关';
    const box = document.getElementById('ent');
    if (box && model.entities && model.entities.length) {
      box.style.display = showEntities ? 'block' : 'none';
    }
    draw();
  });
  const speedLabel = document.getElementById('speedLabel');
  function updateSpeedLabel() {
    speedLabel.textContent = '速度 ' + flySpeed.toFixed(2) + '×（滚轮调节）';
  }
  modeBtn.title = '点击切换自由飞行视角';
  modeBtn.addEventListener('click', () => {
    if (mode === 'free') {
      setMode('orbit');
    } else {
      setMode('free');
      if (!isTouch) lockPointer();
    }
  });
  document.addEventListener('pointerlockchange', () => {
    locked = document.pointerLockElement === canvas;
    // 按住 Alt 临时释放鼠标时不算退出自由视角
    if (!locked && mode === 'free' && !altHeld) setMode('orbit');
  });
  // 自由视角下鼠标被锁在画布里，按住 Alt 暂时放出来点界面按钮，松开自动收回
  let altHeld = false;
  window.addEventListener('keydown', e => {
    if (e.code === 'AltLeft' || e.code === 'AltRight') {
      if (mode === 'free' && !altHeld) {
        altHeld = true;
        if (document.pointerLockElement) document.exitPointerLock();
      }
      return;
    }
    if (mode !== 'free') return;
    if (e.code === 'Escape') return;
    if (e.code === 'Space' || e.code.startsWith('Arrow')) e.preventDefault();
    if (keys.has(e.code)) return;
    keys.add(e.code);
    motion();
  });
  window.addEventListener('keyup', e => {
    if (e.code === 'AltLeft' || e.code === 'AltRight') {
      altHeld = false;
      if (mode === 'free' && !locked) lockPointer();
      return;
    }
    keys.delete(e.code);
  });
  window.addEventListener('blur', () => keys.clear());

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

  // ===== 拾取 =====
  const panel = document.getElementById('panel');
  const panelBody = document.getElementById('panelBody');
  function pick(e) {
    const rect = canvas.getBoundingClientRect();
    const nx = ((e.clientX - rect.left) / rect.width) * 2 - 1;
    const ny = 1 - ((e.clientY - rect.top) / rect.height) * 2;
    // 视图矩阵的前三行就是相机基向量，直接还原拾取射线。
    const cam = camera(), view = lookAt(mat4(), cam.eye, cam.at, [0,1,0]);
    const f = Math.tan(Math.PI/8);
    const dir = [0,4,8].map(i => f*(nx*rect.width/rect.height*view[i]+ny*view[i+1])-view[i+2]);
    const p0 = dir.map((v,i)=>cam.eye[i]+v*0.1);
    const step = 0.08/Math.hypot(...dir);
    const maxT = maxDim * 12;
    const cutY = cutPlane();
    for (let t = 0; t < maxT; t += step) {
      const x = Math.floor(p0[0] + dir[0] * t);
      const y = Math.floor(p0[1] + dir[1] * t);
      const z = Math.floor(p0[2] + dir[2] * t);
      if (x < 0 || y < 0 || z < 0 || x >= size[0] || y >= size[1] || z >= size[2]) continue;
      // 被层剖切隐藏的方块不参与拾取
      if (y + 0.5 > cutY) continue;
      const st = grid[(y * size[2] + z) * size[0] + x];
      if (st >= 0) {
        showBlock(x, y, z, st);
        return;
      }
    }
    panel.style.display = 'none';
  }

  function showBlock(x, y, z, stateIndex) {
    const state = model.states[stateIndex].id;
    const key = x + ',' + y + ',' + z;
    let text = state + '\n坐标 (' + x + ', ' + y + ', ' + z + ')';
    const be = model.blockEntities[key];
    if (be) text += '\n\n方块实体 NBT:\n' + be;
    panelBody.textContent = text;
    panel.style.display = 'block';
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
      '<b>' + escapeHtml(model.id) + '</b><br>' +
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
    if (model.terrainMissing) {
      extra += '<div class="kv"><span>地形</span><b>没有取到切片，只有定义</b></div>';
    }
    if (model.meta) {
      extra += '<hr>';
      for (const name in model.meta) {
        const value = model.meta[name];
        const text = typeof value === 'string' ? value : JSON.stringify(value);
        extra += '<div class="kv"><span>' + escapeHtml(name) + '</span><b>' +
            escapeHtml(clip(text || '', 260)) + '</b></div>';
      }
    }
    if (extra) {
      document.getElementById('hud').innerHTML += extra;
    }
    const ent = model.entities || [];
    if (ent.length) {
      const box = document.getElementById('ent');
      const head = document.getElementById('entHead');
      const list = document.getElementById('entList');
      head.textContent = '结构内实体 ' + ent.length;
      let html = '';
      for (const e of ent.slice(0, 12)) {
        html += escapeHtml(String(e.type)) + ' @ (' + e.pos[0] + ', ' + e.pos[1] + ', ' + e.pos[2] + ')<br>';
      }
      if (ent.length > 12) html += '…';
      list.innerHTML = html;
      box.open = !isTouch;
      box.style.display = showEntities ? 'block' : 'none';
    }
  })();

  const animateDisplays = model.motion
    ? startMotion({model, gl, texture, extraMeshes, makeMesh, draw, camera}) : null;
  window.addEventListener('resize', draw);
  updateStick();
  draw();
}
