// 含动态内容的页面自动播放。以游戏刻为单位推进，暂停和后台标签页不积累欠下的刻。
function startMotion({model, gl, texture, extraMeshes, makeMesh, draw, camera, cooling, skyTick}) {
  const {clips, fluids, spawners = []} = model.motion || {clips:[], fluids:{}};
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
  const environment=document.getElementById('environment');
  const staticCount=extraMeshes.length;
  let simulation, bubbles;
  function resetFluids() {
    // 动态网格始终追加在快照的额外几何之后。只清理这些网格，保留静态方块和动画进度。
    for (const m of extraMeshes.splice(staticCount)) if (m.vao) {
      gl.deleteVertexArray(m.vao);
      for (const buffer of m.buffers) gl.deleteBuffer(buffer);
    }
    const mode=environment?.value==='source'
      ? (model.sky?.profile?.fastLava?'the_nether':'overworld') : environment?.value;
    simulation=createFluidSimulation(model,mode,cooling?.blocks);
    const {fields,water}=simulation;
    for (const field of fields)
      field.invalidate=fluidTiles(field,model.atlas,extraMeshes,makeMesh,gl);
    if (cooling) {
      const {width,layer}=water;
      simulation.addRock=fluidTiles({width,layer,cells:cooling.blocks},model.atlas,extraMeshes,makeMesh,gl,
        (field,atlas,indices)=>rockGeometry(field,indices,cooling.models));
    }
    bubbles=water && model.motion.bubble && bubbleEmitter(model,water,dynamicMesh(false));
    const info=document.getElementById('fluidInfo');
    if (info) info.textContent=fields.map(field=>
      (field.name==='water'?'水':'岩浆')+'每 '+field.delay+' 刻更新').join('，');
    draw();
  }
  if (Object.keys(fluids).length) {
    resetFluids();
    if (environment) {
      document.getElementById('fluidControls').hidden=false;
      document.getElementById('restartFluid').onclick=resetFluids;
      environment.addEventListener('change',resetFluids);
    }
  }

  let tick = 0, running = true, timer, last, elapsed = 0;
  const button = document.createElement('button');
  button.id = 'motion';
  button.type = 'button';
  button.dataset.key = 'P';
  button.title = '暂停或继续播放动画（P）';
  button.style.cssText = 'display:block;margin-top:6px;padding:5px 10px;background:#232c36;border:1px solid #3a4450;border-radius:6px;color:#8ec2ff;cursor:pointer';
  document.getElementById('hud').append(button);
  function advance() {
    let changed = false;
    const now = performance.now();
    const before = tick;
    last=Math.max(last,now-250); // 长帧后限制补算，避免主线程反复追赶。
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
      if (simulation?.tick()) changed=true;
    }
    for (const track of tracks) if (track.dirty) {
      upload(track);
      track.dirty = false;
      changed = true;
    }
    if (bubbles && tick>before && bubbles(camera(), tick-before)) changed = true;
    if (tick>before && skyTick?.(tick)) changed=true;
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

// 共用一个游戏时钟。水先于同刻到期的岩浆更新，不依赖 JSON 的字段顺序。
function createFluidSimulation(model,dimension='overworld',blocks=new Map()) {
  blocks.clear();
  const {fluids}=model.motion;
  const mixed=fluids.water && fluids.lava;
  // 大地貌共用一张字节表，避免深海每格同时进入多个 Map 和 Set。
  const terrain=!!model.terrainCounts;
  const dense=terrain ? new Uint8Array(model.grid.length) : null;
  const occupied=terrain ? {has:i=>!!dense[i],add(){},delete(){},dense} : mixed ? new Set() : null;
  const fields=['water','lava'].filter(name=>fluids[name]).map(name=>
    createFluidField(model,name,fluids[name],occupied,dimension,blocks));
  const water=fields.find(f=>f.name==='water'), lava=fields.find(f=>f.name==='lava');
  let age=0;
  const sim={water,lava,fields,blocks,tick};
  // 只在首次更新和接触面变化时检查反应。向下浇到水中的岩浆要等自己的流体刻。
  const contacts=mixed ? new Set(lava.cells.keys()) : null;
  const falling=new Set();
  function collect(field,i) {
    field.invalidate?.(i);
    if(terrain && !field.cells.has(i)) {
      for(let d=0;d<6;d++) {
        const j=field.neighbor(i,d);
        if(field.cells.has(j)) field.invalidate?.(j);
      }
    }
    if (!mixed) return;
    if (field===lava) contacts.add(i);
    else for (const d of [0,2,3,4,5]) {
      const j=water.neighbor(i,d);
      if (lava.cells.has(j)) contacts.add(j);
    }
    const above=i+field.layer;
    if (field===water && lava.cells.has(above)) lava.wake(above);
  }
  function solidify(i,kind) {
    blocks.set(i,kind);
    occupied.delete(i);
    for (const field of fields) {
      field.cells.delete(i);
      field.wake(i);
      field.invalidate?.(i);
    }
    sim.addRock?.(i);
  }
  function cool() {
    let changed=false;
    for (const i of contacts) {
      if (!lava.cells.has(i) || lava.fixed.has(i)) continue;
      for (const d of [1,2,3,4,5]) {
        if (!water.cells.has(lava.neighbor(i,d))) continue;
        solidify(i,lava.cells.get(i)===0 ? 'obsidian' : 'cobblestone');
        changed=true;
        break;
      }
    }
    contacts.clear();
    for (const i of falling) {
      if (!lava.cells.has(i+lava.layer) || !water.cells.has(i) || water.fixed.has(i)) continue;
      solidify(i,'stone');
      changed=true;
    }
    falling.clear();
    return changed;
  }
  function tick() {
    age++;
    let changed=mixed && contacts.size ? cool() : false;
    for (const field of fields) {
      if (age%field.delay) continue;
      if (field.step(i=>collect(field,i),mixed && field===lava ? water : null,falling)) changed=true;
      if (mixed && (contacts.size || falling.size) && cool()) changed=true;
    }
    return changed;
  }
  return sim;
}

// 液位沿用原版约定。0 是源，1..7 逐级变浅，8 下落，-1 为含水方块。
// 用独立的稀疏表保留预览时的变化，拾取仍能查看导出时的原始方块。
function createFluidField(model, name, spec, occupied, dimension='overworld', blocks) {
  const {grid} = model;
  const width = model.size[0], layer = width*model.size[2];
  const water = name === 'water';
  const fastLava = name==='lava' && dimension==='the_nether';
  const drop = water || fastLava ? 1 : 2, search = water || fastLava ? 4 : 2;
  const dense=occupied?.dense;
  const tag=water?16:32;
  const cells = !dense ? new Map() : {
    has:i=>(dense[i]&48)===tag,
    get:i=>(dense[i]&48)===tag ? (dense[i]&15)-2 : undefined,
    set(i,value){dense[i]=tag+value+2},
    delete(i){if(this.has(i)) dense[i]=0},
    *keys(){
      // 内部静止源无外露面，仍可通过字节表参与邻接判断。
      for(let i=0;i<dense.length;i++){
        if(!this.has(i)) continue;
        if(dense[i]===tag+2 && this.has(i-layer) && this.has(i+layer)
            && this.has(neighbor(i,2)) && this.has(neighbor(i,3))
            && this.has(neighbor(i,4)) && this.has(neighbor(i,5))) continue;
        yield i;
      }
    }
  };
  const cleared = new Set(), fixed = new Set();
  const shape = model.motion.shapes || [], states = model.states || [];
  const pure=states.map(state=>!state.id || /^(?:Block\{)?minecraft:(?:flowing_)?(?:water|lava)(?:[}\[]|$)/.test(state.id));
  for (let i=0; i<grid.length; i++) {
    if (grid[i]<0) continue;
    const level = spec.levels[grid[i]];
    if (level===undefined) continue;
    cells.set(i, level);
    if (occupied) occupied.add(i);
    // 气泡柱、含水方块等不是纯水/岩浆方块：游戏里不会主动向外流动，仅作为固定水体参与高度和邻接判断。
    if (level<0 || pure[grid[i]]===false) fixed.add(i);
  }
  const horizontal = [2,3,4,5];
  const offset = [-layer,layer,-width,width,-1,1];
  function neighbor(i, dir) {
    if (i<0 || (dir===4 && i%width===0) || (dir===5 && i%width===width-1)
        || (dir===2 && i%layer<width) || (dir===3 && i%layer>=layer-width)) return -1;
    const j = i+offset[dir];
    return j<0 || j>=grid.length ? -1 : j;
  }
  // 每个状态的低六位为遮挡面，接下来六位为碰撞面，方向同 Direction 的序号。
  const flags = i => blocks?.size && blocks.has(i) ? 8191
    : i<0 || i>=grid.length || grid[i]<0 || cleared.has(i) ? 0 : shape[grid[i]] ?? 8191;
  const solid = i => !!(flags(i)&4096);
  const open = (i,d) => i>=0 && !(flags(i)&(64<<d));
  const source = i => cells.get(i)<=0;
  const amount = i => {
    const level=cells.get(i);
    return level===undefined ? 0 : level>0 && level<8 ? 8-level : 8;
  };
  // 与原版 canHoldFluid 一致：空气和可被水替换的非实体方块可以接纳流体。
  function canHold(i) {
    if (i<0 || i>=grid.length) return false;
    if (blocks?.has(i)) return false;
    if (occupied?.has(i) && !cells.has(i)) return false;
    if (cleared.has(i) || grid[i]<0) return true;
    const f = flags(i);
    if (f&4096 || f&(63<<6)) return false;
    const id = (states[grid[i]]?.id || '').replace(/^.*minecraft:/, '').replace(/[}\[].*$/, '');
    return !(/(?:^|_)door$/.test(id) || /sign|ladder|sugar_cane|bubble_column|portal|gateway|structure_void/.test(id));
  }
  function connected(i,d) {
    const j = neighbor(i,d);
    return j>=0 && open(i,d) && open(j,d^1) ? j : -1;
  }
  // 汇流取最强的有效来水，不叠加两股浅水的水量。侧向与向下的流向也走同一套通路。
  function gradient(i,d) {
    const j=connected(i,d);
    if (j<0) return 0;
    if (cells.has(j)) return amount(i)-amount(j);
    if (cells.has(j-layer) && open(j,0) && open(j-layer,1) && canHold(j))
      return amount(i)+8-amount(j-layer);
    return 0;
  }
  function incoming(i) {
    let max = 0, sources = 0;
    for (const d of horizontal) {
      const j = connected(i,d);
      max = Math.max(max, amount(j));
      if (j>=0 && source(j)) sources++;
    }
    if (water && sources>=2 && (solid(i-layer) || source(i-layer))) return 0;
    if (cells.has(connected(i,1))) return 8;
    return max>drop ? 8-max+drop : null;
  }
  // 与原版 isWaterHole 一致：下方能继续接纳同种流体，且中间可通过。
  function hole(i) {
    if (i<layer) return false;
    const b = i-layer;
    if (!open(i,0) || !open(b,1)) return false;
    return cells.has(b) || canHold(b);
  }
  function passable(j) {
    return cells.has(j) ? !source(j) : canHold(j);
  }
  // 搜索最近的落差。与原版一致，可穿过非源流体和可替换方块，源和实心方块会挡住搜索。
  const seen=new Set(), queue=[];
  function slope(first, from, best) {
    if (hole(first)) return 0;
    if (best===0) return Infinity;
    seen.clear();
    seen.add(from); seen.add(first);
    queue.length=0; queue.push(first);
    let head=0;
    for (let n=1; n<=Math.min(search,best) && head<queue.length; n++) {
      const end=queue.length;
      while (head<end) {
        const i=queue[head++];
        for (const d of horizontal) {
          const j = connected(i,d);
          if (j<0 || seen.has(j) || !passable(j)) continue;
          if (hole(j)) return n;
          seen.add(j);
          queue.push(j);
        }
      }
    }
    return Infinity;
  }
  let active = new Set();
  for(const i of cells.keys()) {
    if(fixed.has(i)) continue;
    if(!dense || !source(i) || [0,2,3,4,5].some(d=>{
      const j=neighbor(i,d);
      return j>=0 && !cells.has(j) && (canHold(j) || (!water && occupied.has(j)));
    })) active.add(i);
  }
  function wake(i) {
    if (cells.has(i)) active.add(i);
    for (let d=0; d<6; d++) {
      const j=neighbor(i,d);
      if (cells.has(j)) active.add(j);
    }
  }
  function step(onChange,waterBelow,falling) {
    if (!active.size) return false;
    // 先统一计算旧水体的消退、汇流和成源，再用更新后的液位寻找出口。
    // 新流入的格子留到下一个流体刻处理，避免顺序不同导致一步流过多格。
    const changes = new Map(), spread = new Map();
    for (const i of active) {
      if (fixed.has(i) || source(i)) continue;
      const level=incoming(i);
      if (level!==cells.get(i)) changes.set(i,level);
    }
    for (const [i,level] of changes) {
      if (level===null) {
        cells.delete(i);
        if (occupied) occupied.delete(i);
        if (grid[i]>=0) cleared.add(i);
      } else cells.set(i,level);
    }
    for (const i of active) {
      const level=cells.get(i);
      if (level===undefined || fixed.has(i)) continue;
      const b = i-layer;
      const cools=waterBelow?.cells.has(b) && !waterBelow.fixed.has(b) && connected(i,0)===b;
      const down=cools || hole(i);
      if (down && !cells.has(b)) {
        if (cools) falling.add(b);
        else spread.set(b, incoming(b));
        let nearby=0;
        for (const d of horizontal) if (source(connected(i,d))) nearby++;
        if (nearby<3) continue;
      } else if (down && level>0) continue;
      if (level>0 && level<8 && level+drop>=8) continue;
      let best = Infinity;
      const targets = [];
      for (const d of horizontal) {
        const j = connected(i,d);
        if (j<0) continue;
        const existing = cells.has(j);
        if (existing ? source(j) : !canHold(j)) continue;
        const distance = slope(j,i,best);
        if (distance<best) {
          best = distance;
          targets.length = 0;
          targets.push(j);
        } else if (distance===best) targets.push(j);
      }
      for (const j of targets) {
        if (cells.has(j)) continue;
        const next = incoming(j);
        if (next!==null) spread.set(j,next);
      }
    }
    active = new Set();
    for (const [i,level] of spread) {
      if (grid[i]>=0) cleared.add(i);
      cells.set(i,level);
      if (occupied) occupied.add(i);
      changes.set(i,level);
    }
    for (const i of changes.keys()) {
      wake(i);
      onChange?.(i);
    }
    return changes.size>0;
  }
  let colorAt;
  if(water && spec.biomeColors?.length) {
    const offset=(model.meta?.terrainSource?.y || 0)&3;
    const stride=layer/16, runs=spec.biomeColors;
    const colors=new Uint32Array(stride*Math.ceil((model.size[1]+offset)/4));
    for(let k=0;k<runs.length;k+=2) colors.fill(runs[k+1],runs[k],runs[k+2]??colors.length);
    colorAt=(x,y,z)=>colors[((y+offset)>>2)*stride+(z>>2)*(width>>2)+(x>>2)];
  }
  return {colorAt, cells, fixed, neighbor, amount, gradient, solid, flags, width, layer, spec, name, step, wake, delay:water ? 5 : fastLava ? 10 : 30};
}

// 在上传并释放原始顶点之前保留反应产物的模型。旧快照没有对应材质时，
// 从图集取一个不透明亮点作为底色，仍可离线绘制有方向明暗的色块。
function coolingModels(model,cubes,pixels) {
  const models={};
  let uv;
  function fallback(color) {
    if (!uv) {
      let best=-1, at=0;
      for (let i=0;i<pixels.length;i+=4) {
        if (pixels[i+3]!==255) continue;
        const value=Math.min(pixels[i],pixels[i+1],pixels[i+2]);
        if (value>best) {best=value;at=i/4;}
        if (best===255) break;
      }
      const {w,h}=model.atlas;
      uv=[(at%w+.5)/w,(Math.floor(at/w)+.5)/h];
    }
    const q=[];
    for (let d=0; d<6; d++) {
      const axis=d>>1, shade=[.6,.6,.5,1,.8,.8][d];
      for (const k of [0,1,3,2]) {
        const p=[0,0,0];
        p[axis]=d&1;
        p[(axis+1)%3]=k&1;
        p[(axis+2)%3]=k>>1;
        q.push(...p,...uv);
      }
      q.push(...color.map(c=>c*shade));
    }
    return q;
  }
  for (const [name,tint] of Object.entries({stone:[.52,.52,.52],cobblestone:[.42,.42,.42],obsidian:[.11,.08,.17]})) {
    const state=model.states.find((st,i)=>cubes[i] && st.id?.match(/[\w.-]+:[\w./-]+/)?.[0]==='minecraft:'+name);
    models[name]=state?.q || fallback(tint);
  }
  return models;
}

function rockGeometry({cells,width,layer},indices,models) {
  const faces=[];
  for (const i of indices) {
    const x=i%width,y=Math.floor(i/layer),z=Math.floor(i%layer/width);
    const q=models[cells.get(i)];
    for (let k=0;k<q.length;k+=23) {
      for (let j=k;j<k+20;j+=5) faces.push(x+q[j],y+q[j+1],z+q[j+2],q[j+3],q[j+4]);
      faces.push(q[k+20],q[k+21],q[k+22]);
    }
  }
  return faces;
}

// 视锥外照常推进液位，但只在首次可见或局部变化后生成该区域的面。
function fluidTiles(field, atlas, extraMeshes, makeMesh, gl, geometry=fluidGeometry) {
  const {cells, width, layer} = field;
  const span=16, cols=Math.ceil(width/span), rows=Math.ceil(layer/width/span);
  const tiles=new Map();
  function release(tile) {
    if (!tile.vao) return;
    gl.deleteVertexArray(tile.vao);
    for (const buffer of tile.buffers) gl.deleteBuffer(buffer);
    tile.vao=null;
    tile.buffers=null;
    tile.count=0;
  }
  function create(x,y,z) {
    const tile={
      box:[x,y,z,x+span,y+span,z+span], indices:new Set(), dirty:true,
      translucent:field.name==='water',
      ensure() {
        if (!tile.dirty) return;
        const faces=geometry(field,atlas,tile.indices);
        release(tile);
        if (faces.length) {
          const buffers=[];
          const mesh=makeMesh(faces,new Float32Array(3),buffers);
          tile.vao=mesh.vao;
          tile.count=mesh.count;
          tile.type=mesh.type;
          tile.buffers=buffers;
        } else tile.count=0;
        tile.dirty=false;
      }
    };
    extraMeshes.push(tile);
    return tile;
  }
  function update(i,initial=false) {
    const x=i%width,y=Math.floor(i/layer),z=Math.floor(i%layer/width);
    const tx=Math.floor(x/span),ty=Math.floor(y/span),tz=Math.floor(z/span);
    const key=(ty*rows+tz)*cols+tx;
    let tile=tiles.get(key);
    if (!tile && cells.has(i)) {
      tile=create(tx*span,ty*span,tz*span);
      tiles.set(key,tile);
    }
    if (cells.has(i)) tile.indices.add(i);
    else if (tile?.indices.delete(i) && !tile.indices.size) {
      release(tile);
      extraMeshes.splice(extraMeshes.indexOf(tile),1);
      tiles.delete(key);
    }
    if (initial) return;
    // 液面角高、流向和上下遮挡都可能跨越分区边界。
    for (let a=Math.max(0,Math.floor((y-1)/span));a<=Math.floor((y+1)/span);a++)
      for (let b=Math.max(0,Math.floor((z-1)/span));b<=Math.floor((z+1)/span) && b<rows;b++)
        for (let c=Math.max(0,Math.floor((x-1)/span));c<=Math.floor((x+1)/span) && c<cols;c++) {
          const other=tiles.get((a*rows+b)*cols+c);
          if (other) other.dirty=true;
        }
  }
  for (const i of cells.keys()) update(i,true);
  return update;
}

// 流体面按当前液位重建。四角、坡面旋转及侧面半幅 UV 对应 LiquidBlockRenderer。
function fluidGeometry(field, atlas, indices=field.cells.keys()) {
  const {cells,neighbor,amount,solid,flags,width,layer,spec,name} = field;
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
  function vertex(x,y,z,tile,u,v) {
    const [left,top,w,h] = tile;
    faces.push(x,y,z,(left+Math.max(.02,Math.min(w-.02,u*w)))/atlas.w,
                     (top+Math.max(.02,Math.min(h-.02,v*h)))/atlas.h);
  }
  // 角序为西北、西南、东南、东北。各侧面沿外侧观察时从左到右。
  const sides = [[2,3,0],[3,1,2],[4,0,1],[5,2,3]];
  const dx = [0,0,1,1], dz = [0,1,1,0];
  let red=1,green=1,blue=1;
  for (const i of indices) {
    const x = i%width, y = Math.floor(i/layer), z = Math.floor(i%layer/width);
    if(field.colorAt) {
      const rgb=field.colorAt(x,y,z);
      red=(rgb>>16&255)/255; green=(rgb>>8&255)/255; blue=(rgb&255)/255;
    }
    const visible = d => {
      const j = neighbor(i,d);
      return !cells.has(j) && !(flags(i)&(1<<d)) && !(flags(j)&(1<<(d^1)));
    };
    if (cells.has(i+layer) && cells.has(i-layer) && cells.has(neighbor(i,2)) &&
        cells.has(neighbor(i,3)) && cells.has(neighbor(i,4)) && cells.has(neighbor(i,5))) continue;
    const h = [corner(i,4,2),corner(i,4,3),corner(i,5,3),corner(i,5,2)];
    const bottom = visible(0) ? .001 : 0;
    if (!cells.has(i+layer) && (Math.min(...h)<1 || !(flags(i+layer)&1))) {
      const vx = field.gradient(i,5)-field.gradient(i,4), vz = field.gradient(i,3)-field.gradient(i,2);
      const moving = vx!==0 || vz!==0, angle = Math.atan2(vz,vx)-Math.PI/2;
      const c = moving ? Math.cos(angle)/4 : .5, s = moving ? Math.sin(angle)/4 : 0;
      for (let k=0; k<4; k++) {
        h[k] -= .001;
        const u = dx[k]*2-1, v = dz[k]*2-1;
        vertex(x+dx[k], y+h[k], z+dz[k], moving ? spec.flow : spec.still, .5+u*c+v*s, .5+v*c-u*s);
      }
      faces.push(red,green,blue);
    }
    if (bottom) {
      for (const k of [1,0,3,2]) vertex(x+dx[k], y+bottom, z+dz[k], spec.still, dx[k], 1-dz[k]);
      const glow = name==='lava' ? 1 : .5;
      faces.push(glow*red,glow*green,glow*blue);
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
      const shade = name==='lava' ? 1 : dir<4 ? .8 : .6;
      faces.push(shade*red,shade*green,shade*blue);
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
