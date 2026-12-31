// 由群系定义中的地物推导取景目标。对矿石和通用装饰降权，不依赖特定群系注册名。
function terrainLandmarks(model) {
  const features=model.meta?.definition?.features;
  const names=new Set();
  if(Array.isArray(features)) for(const layer of features) {
    if(!Array.isArray(layer)) continue;
    for(const feature of layer) {
      if(typeof feature!=='string' || /:(ore|disk|spring|lake|patch|monster_room|glow_lichen|freeze_top_layer)/.test(feature)) continue;
      names.add(feature);
      const root=feature.split(/_(?:patch|cluster|grove|vegetation|pillar|decoration|feature)(?:_|$)/)[0];
      if(root!==feature) names.add(root);
    }
  }
  return Uint8Array.from(model.states,s=>{
    const name=String(s.id).match(/[\w.-]+:[\w./-]+/)?.[0];
    return names.has(name) ? 1 : 0;
  });
}

// 选择实际能看见特色方块的视角。对每个候选眼位试探前方和两侧的可见地面，
// 避免高处空旷的石洞挤掉目标层。没有地物匹配时保留净空和高度约束。
function terrainView(model) {
  const src=model.meta?.terrainSource;
  if (src?.view!=='cave') return null;
  const {size:[w,h,d],grid}=model, stride=w*d;
  const landmarks=terrainLandmarks(model);
  const mid=Number.isFinite(src.focusY)?src.focusY:h/2;
  const dirs=[[1,0],[-1,0],[0,1],[0,-1]];
  const rx=Math.min(80,w/2-2),rz=Math.min(80,d/2-2);
  let best=-Infinity,view=null;
  for(let y=2;y<h-2;y+=2) for(let z=d/2-rz;z<=d/2+rz;z+=4) for(let x=w/2-rx;x<=w/2+rx;x+=4) {
    const eye=y*stride+z*w+x;
    if(grid[eye]>=0 || grid[eye+stride]>=0 || grid[eye-stride]>=0) continue;
    const penalty=Math.abs(mid-y)*1.4+Math.hypot(x-w/2,z-d/2)*.22;
    for(const [dx,dz] of dirs) {
      let n=1, hits=0, weight=0, drop=0;
      for(;n<=24;n++) {
        const tx=x+dx*n,tz=z+dz*n;
        if(tx<2 || tz<2 || tx>=w-2 || tz>=d-2) break;
        const j=eye+n*(dx+dz*w);
        if(grid[j]>=0 || grid[j+stride]>=0) break;
        if(n<4 || n%2) continue;
        for(let side=-1;side<=1;side++) {
          const at=j+side*(dx*w-dz)*2;
          if(grid[at]>=0) continue;
          for(let k=1;k<=Math.min(y,10);k++) {
            const id=grid[at-k*stride];
            if(id<0) continue;
            if(landmarks[id]) {
              hits+=side===0 ? 3 : 1;
              drop+=Math.atan2(k-.5,n);
              weight++;
            }
            break;
          }
        }
      }
      const score=n*1.6+hits*2.5-penalty;
      if(score<=best || n<3) continue;
      const pitch=weight?Math.min(.34,drop/weight*.75):0;
      const dist=Math.min(12,n*.6),forward=dist*Math.cos(pitch);
      view={target:[x+.5+dx*forward,y+.5-dist*Math.sin(pitch),z+.5+dz*forward],
            dist,pitch,yaw:Math.atan2(-dx,-dz)};
      best=score;
    }
  }
  return view;
}

function terrainRenderer(model,cubes,cubeFaces,recorded,names,makeMesh,gl,outside) {
  const {size:[w,h,d],states,grid}=model, stride=w*d, side=64;
  const noHidden=recorded.size===0;
  const tiles=[], delta=[-1,1,-stride,stride,-w,w];
  const forms=states.map((s,i)=>{
    const dirs=cubes[i] || cubeFaces(s,true);
    if (!dirs || (!cubes[i] && dirs.length!==6)) return null;
    const faces=Array.from({length:6},()=>[]), q=cubes[i]?s.q:s.qAlpha;
    dirs.forEach((dir,j)=>faces[dir].push(...q.slice(j*23,j*23+23)));
    return faces;
  });
  for(let z=0;z<d;z+=side) for(let x=0;x<w;x+=side)
    tiles.push({x,z,box:[x,0,z,Math.min(x+side,w),h,Math.min(z+side,d)]});

  function release(group) {
    if(!group) return;
    for(const m of group.meshes) gl.deleteVertexArray(m.vao);
    for(const b of group.buffers) gl.deleteBuffer(b);
  }
  // 全距离复用同一个精确网格。省去内部面，绝不把一棵树或坡面放大成 4×4 的单列。
  // 切层只补充原本被上一层遮挡的面，静态实例按 y 升序，可直接截取前缀。
  function detail(t,cut,xray,cap=false) {
    const groups=new Map(),buffers=[],meshes=[];
    function add(key,q,x,y,z,alpha,cull) {
      if(!q?.length) return;
      let group=groups.get(key);
      if(!group) groups.set(key,group={q,a:[],alpha,cull});
      group.a.push(x,y,z);
    }
    for(let y=cap?cut-1:0;y<cut;y++) for(let z=t.z;z<t.box[5];z++) for(let x=t.x;x<t.box[3];x++) {
      const j=y*stride+z*w+x, id=grid[j];
      if(id<0 || (!noHidden && recorded.has(j))) continue;
      const s=states[id], f=forms[id];
      if(cap) {
        if(!f) continue;
        const above=grid[j+stride];
        if(above>=0 && !recorded.has(j+stride) &&
          (above===id || (cubes[above] && (!xray || names[above]===names[id]))))
          add(id*8+3,f[3],x,y,z,!cubes[id],true);
        continue;
      }
      if(!f) {
        add(id*8+6,s.q,x,y,z,false,!!s.cullBackFaces);
        add(id*8+7,s.qAlpha,x,y,z,true,!!s.cullBackFaces);
        continue;
      }
      if(!xray && noHidden && x>0 && x+1<w && z>0 && z+1<d && y>0 && y+1<cut &&
          cubes[grid[j-1]] && cubes[grid[j+1]] && cubes[grid[j-w]] && cubes[grid[j+w]] &&
          cubes[grid[j-stride]] && cubes[grid[j+stride]]) continue;
      for(let dir=0;dir<6;dir++) {
        const edge=dir===0?x===0:dir===1?x===w-1:dir===2?y===0:dir===3?y===cut-1:dir===4?z===0:z===d-1;
        if(!edge) {
          const other=grid[j+delta[dir]];
          if(other>=0 && (noHidden || !recorded.has(j+delta[dir])) &&
              (other===id || (cubes[other] && (!xray || names[other]===names[id])))) continue;
        }
        add(id*8+dir,f[dir],x,y,z,!cubes[id],true);
      }
    }
    for(const {q,a,alpha,cull} of groups.values()){
      const m=makeMesh(q,Uint16Array.from(a),buffers);
      m.translucent=alpha;m.cull=cull;
      if(!cap) {
        m.levels=new Uint32Array(h+1);
        for(let k=1;k<a.length;k+=3) m.levels[a[k]+1]++;
        for(let y=1;y<=h;y++) m.levels[y]+=m.levels[y-1];
      }
      meshes.push(m);
    }
    return {meshes,buffers};
  }

  // 只给视锥内的分区建模，按最近使用顺序保留少量刚移出视野的网格。
  const cache=new Map();
  let lastCut=h,lastXray=false;
  function drop(t) {
    release(t.full);release(t.cap);
    t.full=t.cap=null;
    cache.delete(t);
  }
  return function visible(cut,xray,touch) {
    if(xray!==lastXray || !cut) {
      for(const t of cache.keys()) drop(t);
      lastXray=xray;
    } else if(cut!==lastCut) {
      for(const t of cache.keys()) {release(t.cap);t.cap=null}
    }
    lastCut=cut;
    if(!cut) return [];
    const active=[];
    let visibleCount=0;
    for(const t of tiles) {
      t.box[4]=cut;
      if(outside(t.box)) continue;
      visibleCount++;
      if(!t.full) t.full=detail(t,h,xray);
      if(cut<h && !t.cap) t.cap=detail(t,cut,xray,true);
      cache.delete(t);
      cache.set(t,true);
      active.push(...t.full.meshes);
      if(t.cap) active.push(...t.cap.meshes);
    }
    while(cache.size>visibleCount+(touch?4:8)) drop(cache.keys().next().value);
    return active;
  };
}
