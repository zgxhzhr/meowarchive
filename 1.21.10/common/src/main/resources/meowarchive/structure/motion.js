// 含动态内容的页面自动播放。以游戏刻为单位推进，暂停和后台标签页不积累欠下的刻。
function startMotion({model, gl, texture, extraMeshes, makeMesh, draw, camera}) {
  const {clips, fluids, spawners = []} = model.motion;
  const tracks = clips.map(clip => {
    const pixels = Uint8Array.from(atob(clip.rgba), c => c.charCodeAt(0));
    delete clip.rgba;
    return {...clip, pixels, index:0, age:0};
  });
  function upload(track) {
    const {tile:[x,y,w,h], pixels, order, index, age} = track;
    const length = w*h*4, start = order[index]*length;
    let frame = pixels.subarray(start, start+length);
    if (age && track.interpolate) {
      const next = order[(index+2)%order.length]*length, t = age/order[index+1];
      const mixed = track.mixed ??= new Uint8Array(length);
      for (let i=0; i<length; i++)
        mixed[i] = i%4===3 ? frame[i] : frame[i]*(1-t) + pixels[next+i]*t;
      frame = mixed;
    }
    gl.bindTexture(gl.TEXTURE_2D, texture);
    gl.texSubImage2D(gl.TEXTURE_2D, 0, x, y, w, h, gl.RGBA, gl.UNSIGNED_BYTE, frame);
  }
  for (const track of tracks) upload(track);

  function dynamicMesh(translucent) {
    let mesh;
    return faces => {
      if (mesh) {
        extraMeshes.splice(extraMeshes.indexOf(mesh), 1);
        gl.deleteVertexArray(mesh.vao);
        for (const buffer of mesh.buffers) gl.deleteBuffer(buffer);
        mesh = null;
      }
      if (!faces.length) return;
      const buffers = [];
      mesh = makeMesh(faces, new Float32Array(3), buffers);
      mesh.buffers = buffers;
      mesh.translucent = translucent;
      extraMeshes.push(mesh);
    };
  }
  const occupied = new Set();
  const fields = Object.entries(fluids).map(([name, spec]) => {
    const field = createFluidField(model, name, spec, occupied);
    const update = dynamicMesh(name === 'water');
    const rebuild = () => update(fluidGeometry(field, model.atlas));
    rebuild();
    return {field, rebuild, name};
  });
  const water = fields.find(entry => entry.name==='water');
  const bubbles = water && model.motion.bubble && bubbleEmitter(model, water.field, dynamicMesh(false));

  let tick = 0, running = true, timer, last, elapsed = 0;
  const button = document.createElement('button');
  button.id = 'motion';
  button.type = 'button';
  button.style.cssText = 'display:block;margin-top:6px;padding:5px 10px;background:#232c36;border:1px solid #3a4450;border-radius:6px;color:#8ec2ff;cursor:pointer';
  document.getElementById('hud').append(button);
  function advance() {
    let changed = false;
    const now = performance.now();
    const before = tick;
    while (last+50 <= now) {
      last += 50;
      tick++;
      for (const group of spawners) advanceSpawner(group);
      for (const track of tracks) {
        if (++track.age >= track.order[track.index+1]) {
          track.index = (track.index+2)%track.order.length;
          track.age = 0;
        }
        if (!track.age || track.interpolate) track.dirty = true;
      }
      for (const entry of fields) {
        if (!(tick%entry.field.delay) && entry.field.step()) entry.dirty = true;
      }
    }
    for (const track of tracks) if (track.dirty) {
      upload(track);
      track.dirty = false;
      changed = true;
    }
    for (const entry of fields) if (entry.dirty) {
      entry.rebuild();
      entry.dirty = false;
      changed = true;
    }
    if (bubbles && tick>before && bubbles(camera(), tick-before)) changed = true;
    if (changed) draw();
    timer = setTimeout(advance, Math.max(1, last+50-performance.now()));
  }
  function schedule() {
    const now = performance.now();
    if (timer !== undefined) {
      clearTimeout(timer);
      timer = undefined;
      elapsed = Math.max(0, Math.min(now-last, 50));
    }
    button.textContent = running ? '暂停动画' : '继续播放';
    if (running && !document.hidden) {
      // 保留这一刻已经播放的时间，恢复时不倒退，也不补算后台的时间。
      last = now-elapsed;
      timer = setTimeout(advance, 50-elapsed);
      if (spawners.length) draw();
    }
  }
  button.onclick = () => {running = !running; schedule()};
  document.addEventListener('visibilitychange', schedule);
  schedule();
  if (!spawners.length) return null;
  // 贴图按游戏刻播放，笼内旋转在相邻两刻间插值。暂停时保留当前角度。
  return now => {
    if (!running || document.hidden) return false;
    const fraction = Math.min(1, Math.max(0, (now-last)/50));
    for (const group of spawners) {
      group.angle = (group.base || 0) + fraction * (group.delta || 0);
    }
    return true;
  };
}

// BaseSpawner 和 TrialSpawner 的旋转量以 10 度为单位。只模拟显示，不生成实体。
function advanceSpawner(group) {
  group.base = ((group.base || 0) + (group.delta || 0)) % (2*Math.PI);
  if (group.delay>0) group.delay--;
  group.delta = group.speed / (group.delay+200) * Math.PI/18;
}

// 液位沿用原版约定。0 是源，1..7 逐级变浅，8 下落，-1 为含水方块。
// 用独立的稀疏表保留预览时的变化，拾取仍能查看导出时的原始方块。
function createFluidField(model, name, spec, occupied) {
  const {grid, size:[width, height, depth]} = model;
  const layer = width*depth, water = name === 'water';
  const drop = water ? 1 : 2, search = water ? 4 : 2;
  const cells = new Map(), original = new Set();
  const shape = model.motion.shapes || [];
  for (let i=0; i<grid.length; i++) {
    if (grid[i]<0) continue;
    const level = spec.levels[grid[i]];
    if (level===undefined) continue;
    cells.set(i, level);
    original.add(i);
    occupied.add(i);
  }
  const horizontal = [2,3,4,5];
  const offset = [-layer,layer,-width,width,-1,1];
  function neighbor(i, dir) {
    if (i<0 || (dir===4 && i%width===0) || (dir===5 && i%width===width-1)
        || (dir===2 && i%layer<width) || (dir===3 && i%layer>=layer-width)) return -1;
    const j = i+offset[dir];
    return j<0 || j>=grid.length ? -1 : j;
  }
  // 每个状态的低六位为遮挡面，接下来六位为阻水面，方向同 Direction 的序号。
  const flags = i => i<0 || i>=grid.length || grid[i]<0 ? 0 : shape[grid[i]] ?? 8191;
  const solid = i => !!(flags(i)&4096);
  const open = (i,d) => !(flags(i)&(64<<d));
  const source = i => cells.get(i)<=0;
  const amount = i => !cells.has(i) ? 0 : cells.get(i)>0 && cells.get(i)<8 ? 8-cells.get(i) : 8;
  const empty = i => i>=0 && !occupied.has(i) && (grid[i]<0 || original.has(i));
  const hole = i => i>=layer && open(i,0) && (empty(i-layer) || (cells.has(i-layer) && open(i-layer,1)));
  function connected(i, d) {
    const j = neighbor(i,d);
    return j>=0 && open(i,d) && open(j,d^1) ? j : -1;
  }
  function incoming(i) {
    let max = 0, sources = 0;
    for (const d of horizontal) {
      const j = connected(i,d);
      max = Math.max(max, amount(j));
      if (source(j)) sources++;
    }
    if (water && sources>=2 && (solid(i-layer) || source(i-layer))) return 0;
    if (cells.has(connected(i,1))) return 8;
    return max>drop ? 8-max+drop : null;
  }
  // 搜索最近的落差。所有同距离的方向都流，平地四向摊开。
  function slope(first, from) {
    const seen = new Set([from,first]);
    let queue = [first];
    for (let n=0; n<=search && queue.length; n++) {
      const next = [];
      for (const i of queue) {
        if (hole(i)) return n;
        for (const d of horizontal) {
          const j = connected(i,d);
          if (seen.has(j) || !(empty(j) || cells.get(j)>0)) continue;
          seen.add(j);
          next.push(j);
        }
      }
      queue = next;
    }
    return Infinity;
  }
  let active = new Set(cells.keys());
  function step() {
    if (!active.size) return false;
    const changes = new Map();
    for (const i of active) {
      if (!cells.has(i)) continue;
      const level = source(i) ? cells.get(i) : incoming(i);
      if (level!==cells.get(i)) changes.set(i,level);
      if (level===null) continue;
      if (hole(i) && empty(i-layer)) {
        changes.set(i-layer,8);
        if (horizontal.filter(d=>source(connected(i,d))).length<3) continue;
      } else if (level>0 && hole(i)) continue;
      if (level>0 && level<8 && level+drop>=8) continue;
      let best = Infinity;
      const targets = [];
      for (const d of horizontal) {
        const j = connected(i,d);
        if (!empty(j)) continue;
        const distance = slope(j,i);
        if (distance<best) targets.length = 0;
        if (distance<=best) {
          best = distance;
          targets.push(j);
        }
      }
      for (const j of targets) {
        const next = incoming(j);
        if (next!==null && !changes.has(j)) changes.set(j,next);
      }
    }
    active = new Set();
    for (const [i,level] of changes) {
      if (level===null) {cells.delete(i); occupied.delete(i)}
      else {cells.set(i,level); occupied.add(i); active.add(i)}
      for (let d=0; d<6; d++) {
        const j = neighbor(i,d);
        if (cells.has(j)) active.add(j);
      }
    }
    return changes.size>0;
  }
  return {cells, neighbor, amount, solid, flags, width, layer, spec, step, delay:water ? 5 : 30};
}

// 流体面按当前液位重建。四角、坡面旋转及侧面半幅 UV 对应 LiquidBlockRenderer。
function fluidGeometry(field, atlas) {
  const {cells,neighbor,amount,solid,flags,width,layer,spec} = field;
  const faces = [];
  function height(i) {
    if (!cells.has(i)) return solid(i) ? -1 : 0;
    return cells.has(neighbor(i,1)) ? 1 : amount(i)/9;
  }
  function corner(i, dx, dz) {
    const a = height(neighbor(i,dx)), b = height(neighbor(i,dz)), center = height(i);
    if (a>=1 || b>=1 || center>=1) return 1;
    const diagonal = a>0 || b>0 ? height(neighbor(neighbor(i,dx),dz)) : -1;
    if (diagonal>=1) return 1;
    let sum = 0, weight = 0;
    for (const v of [center,a,b,diagonal]) if (v>=0) {
      const w = v>=0.8 ? 10 : 1;
      sum += v*w;
      weight += w;
    }
    return sum/weight;
  }
  function slope(i, d) {
    const j = neighbor(i,d);
    if (cells.has(j)) return amount(i)-amount(j);
    if (!solid(j) && cells.has(j-layer)) return amount(i)+8-amount(j-layer);
    return 0;
  }
  function vertex(x,y,z,tile,u,v) {
    const [left,top,w,h] = tile;
    faces.push(x,y,z,(left+Math.max(.02,Math.min(w-.02,u*w)))/atlas.w,
                     (top+Math.max(.02,Math.min(h-.02,v*h)))/atlas.h);
  }
  // 角序为西北、西南、东南、东北。各侧面沿外侧观察时从左到右。
  const sides = [[2,3,0],[3,1,2],[4,0,1],[5,2,3]];
  const dx = [0,0,1,1], dz = [0,1,1,0];
  for (const i of cells.keys()) {
    const x = i%width, y = Math.floor(i/layer), z = Math.floor(i%layer/width);
    const visible = d => {
      const j = neighbor(i,d);
      return !cells.has(j) && !(flags(i)&(1<<d)) && !(flags(j)&(1<<(d^1)));
    };
    const h = [corner(i,4,2),corner(i,4,3),corner(i,5,3),corner(i,5,2)];
    const bottom = visible(0) ? .001 : 0;
    if (!cells.has(i+layer) && (Math.min(...h)<1 || !(flags(i+layer)&1))) {
      const vx = slope(i,5)-slope(i,4), vz = slope(i,3)-slope(i,2);
      const moving = vx!==0 || vz!==0, angle = Math.atan2(vz,vx)-Math.PI/2;
      const c = moving ? Math.cos(angle)/4 : .5, s = moving ? Math.sin(angle)/4 : 0;
      for (let k=0; k<4; k++) {
        h[k] -= .001;
        const u = dx[k]*2-1, v = dz[k]*2-1;
        vertex(x+dx[k], y+h[k], z+dz[k], moving ? spec.flow : spec.still, .5+u*c+v*s, .5+v*c-u*s);
      }
      faces.push(1,1,1);
    }
    if (bottom) {
      for (const k of [1,0,3,2]) vertex(x+dx[k], y+bottom, z+dz[k], spec.still, dx[k], 1-dz[k]);
      faces.push(.5,.5,.5);
    }
    for (const [dir,a,b] of sides) {
      if (!visible(dir)) continue;
      const px = x + (dir===4 ? .001 : dir===5 ? -.001 : 0);
      const pz = z + (dir===2 ? .001 : dir===3 ? -.001 : 0);
      const side = spec.overlay && (flags(neighbor(i,dir))&8192) ? spec.overlay : spec.flow;
      vertex(px+dx[a], y+bottom, pz+dz[a], side, .5, .5);
      vertex(px+dx[b], y+bottom, pz+dz[b], side, 0, .5);
      vertex(px+dx[b], y+h[b], pz+dz[b], side, 0, (1-h[b])*.5);
      vertex(px+dx[a], y+h[a], pz+dz[a], side, .5, (1-h[a])*.5);
      const shade = dir<4 ? .8 : .6;
      faces.push(shade,shade,shade);
    }
  }
  return faces;
}

// 两种气泡柱分别产生下旋和上浮粒子，离开水体后立即消失。
function bubbleEmitter(model, field, update) {
  const {width,layer,cells} = field;
  const [tx,ty,tw,th] = model.motion.bubble;
  const emitters = [];
  for (const i of cells.keys()) {
    const id = model.states[model.grid[i]].id;
    if (id.includes('minecraft:bubble_column')) {
      emitters.push({x:i%width, y:Math.floor(i/layer), z:Math.floor(i%layer/width), down:id.includes('drag=true')});
    }
  }
  let particles = [];
  const random = Math.random;
  function spawn({x,y,z,down}, scatter) {
    const spread = () => random()*.04-.02;
    particles.push({
      x:x+(scatter ? random() : .5), y:y+(down ? .8 : scatter ? random() : 0),
      z:z+(down ? 0 : scatter ? random() : .5), down, angle:0,
      vx:down ? 0 : spread(), vy:down ? -.05 : .008+spread(), vz:down ? 0 : spread(),
      life:down ? 30+random()*60 : 40/(random()*.8+.2), radius:(.1+random()*.1)*(.2+random()*.6)
    });
  }
  function move(p) {
    if (p.down) {
      p.vx = .07*(p.vx+.6*Math.cos(p.angle));
      p.vz = .07*(p.vz+.6*Math.sin(p.angle));
      p.angle += .08;
    } else p.vy += .005;
    p.x += p.vx; p.y += p.vy; p.z += p.vz;
    if (!p.down) {p.vx *= .85; p.vy *= .85; p.vz *= .85}
    if (--p.life<=0 || p.x<0 || p.x>=width || p.z<0 || p.z>=layer/width) return false;
    return cells.has(Math.floor(p.y)*layer+Math.floor(p.z)*width+Math.floor(p.x));
  }
  return ({eye,at}, steps) => {
    const visible = particles.length>0;
    for (let i=0; i<steps; i++) {
      for (const e of emitters) {
        if (Math.hypot(e.x-eye[0],e.y-eye[1],e.z-eye[2])>32 || random()>.12) continue;
        spawn(e,false);
        if (!e.down) spawn(e,true);
      }
      particles = particles.filter(move);
    }
    if (!visible && !particles.length) return false;
    const [x,y,z] = eye.map((v,i)=>v-at[i]);
    const yaw = Math.atan2(x,z), pitch = Math.atan2(y,Math.hypot(x,z));
    const c = Math.cos(yaw), s = Math.sin(yaw), h = Math.sin(pitch);
    const faces = [];
    for (const p of particles) {
      for (const [u,v] of [[0,0],[0,1],[1,1],[1,0]]) {
        const a = (2*u-1)*p.radius, b = (1-2*v)*p.radius;
        faces.push(p.x+a*c-b*s*h, p.y+b*Math.cos(pitch), p.z-a*s-b*c*h,
          (tx+.02+u*(tw-.04))/model.atlas.w, (ty+.02+v*(th-.04))/model.atlas.h);
      }
      faces.push(1,1,1);
    }
    update(faces);
    return true;
  };
}
