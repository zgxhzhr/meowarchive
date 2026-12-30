// Only literal choices present in the pack may be substituted in GLSL. Never evaluate property strings.
function packProperties(text) {
  const props=new Map();
  for (const line of text.replace(/\r\n?/g,'\n').replace(/\\[ \t]*\n\s*/g,' ').split('\n')) {
    const m=line.match(/^\s*([^\s#!:=]+)\s*[:=]\s*(.*?)\s*$/);
    if (m) props.set(m[1],m[2].replace(/§./g,'').replace(/\\u([0-9a-f]{4})/gi,(_,h)=>String.fromCharCode(parseInt(h,16))));
  }
  return props;
}

// Keep unsupported values for export, without enabling compute/voxel buffers.
const unsupportedPackOptions=new Set(['COLORED_LIGHTING']);
function renderSettings(settings) {
  const values=new Map(settings);
  values.set('COLORED_LIGHTING','0');
  return values;
}

const packDefine=/^([ \t]*)(\/\/[ \t]*)?#[ \t]*define[ \t]+(\w+)(?:[ \t]+([+.\w-]+))?[ \t]*(?:\/\/(.*))?$/gm;
const packConstant=/^([ \t]*)const[ \t]+(float|int|bool)[ \t]+(\w+)\s*=\s*([+.\w-]+)\s*;[ \t]*\/\/([^\n]*)$/gm;
function findPackOptions(pack,sources) {
  const props=packProperties(pack.props), groups=new Map(), options=new Map(), profiles=new Map(),profile2=new Map();
  const wildcard=[...props].some(([key,v])=>/^screen(?:\.\w+)?$/.test(key) && v.split(/\s+/).includes('*'));
  const sliders=new Set((props.get('sliders')||'').split(/\s+/));
  for (const [key,line] of props) {
    if (/^screen(?:\.\w+)?$/.test(key) && !key.endsWith('.columns'))
      for (const id of line.split(/\s+/)) if (/^\w+$/.test(id)) groups.set(id,key);
    if (key.startsWith('profile2.')) profile2.set(key.slice(9),line.split(/\s+/));
    if (key.startsWith('profile.')) profiles.set(key.slice(8),line.split(/\s+/));
  }
  const references=new Map();
  for (const [name,source] of sources) {
    const clean=source.replace(/\/\*[\s\S]*?\*\/|\/\/[^\n]*/g,'').replace(/^\s*#define\s+\w+/gm,'');
    references.set(name,new Set(clean.match(/\b\w+\b/g)));
    for (const pattern of [packDefine,packConstant]) for (const m of source.matchAll(pattern)) {
      const id=m[3], constant=pattern===packConstant;
      if (options.has(id) || (groups.size && !wildcard && !groups.has(id))) continue;
      const flag=constant?m[2]==='bool':!m[4];
      const values=flag?['false','true']:m[5]?.match(/\[([\w+.\s-]+)\]/)?.[1].trim().split(/\s+/);
      const value=flag&&!constant?String(!m[2]):m[4];
      if (!values || !values.length || values.length>512) continue;
      // Some menus list only the enabled resolutions and use 0 as their default.
      if (!values.includes(value)) {
        if (!groups.has(id) || !/^-?\d+(?:\.\d+)?$/.test(value)) continue;
        values.unshift(value);
      }
      if (!groups.has(id) && !references.get(name).has(id)) continue;
      if (options.size>=4096) break;
      options.set(id,{id,value,flag,constant,values,slider:sliders.has(id),group:groups.get(id)||'screen'});
    }
  }
  for (const opt of options.values()) opt.refs=[...references].filter(([,words])=>words.has(opt.id)).map(([name])=>name);
  return {options,profiles,profile2,...packScreens(props,options)};
}

function applyPackOptions(source,settings,options) {
  const replace=(line,indent,kind,id,old)=>{
    const opt=options.get(id),value=settings.get(id);
    if (!opt || value===undefined || !opt.values.includes(value) || opt.value===value) return line;
    if (opt.constant) return indent+'const '+kind+' '+id+' = '+value+';';
    if (opt.flag) return indent+(value==='true'?'':'//')+'#define '+id;
    return indent+'#define '+id+' '+value;
  };
  return source.replace(packDefine,replace).replace(packConstant,replace);
}

function profileOptions(profiles,name,options,settings,seen=new Set()) {
  if (seen.has(name)) return;
  seen.add(name);
  for (const token of profiles.get(name)||[]) {
    if (/^profile2?\./.test(token)) {
      profileOptions(profiles,token.split('.')[1],options,settings,seen);
      continue;
    }
    const [id,value]=token.replace(/^!/,'').split(/[:=]/);
    const v=value ?? String(!token.startsWith('!'));
    if (options.get(id)?.values.includes(v)) settings.set(id,v);
  }
}

// Follow only screens reachable from the game's root menu. Do not expose internal macros.
function packScreens(props,options) {
  const screens=new Map(), ids=new Set();
  function walk(key) {
    if (screens.has(key) || !props.has(key) || screens.size>=1024) return;
    const items=props.get(key).trim().split(/\s+/);
    screens.set(key,items);
    for (const id of items) {
      if (/^\[[\w.-]+\]$/.test(id)) walk('screen.'+id.slice(1,-1));
      else if (options.has(id)) ids.add(id);
    }
  }
  walk('screen');
  if (!screens.size) screens.set('screen',['*']);
  const rest=[...options.keys()].filter(id=>!ids.has(id));
  for (const [key,items] of screens) {
    if (items.includes('*')) {
      screens.set(key,items.flatMap(id=>id==='*'?rest:id));
      for (const id of rest) ids.add(id);
    }
  }
  return {screens,ids};
}

function packOptionsUI(panel,config,settings,running,labels,reload,path=['screen']) {
  const {options,profiles,screens,ids,profile2}=config;
  const draft=new Map(settings);
  panel.replaceChildren();
  panel.hidden=!ids.size;
  if (panel.hidden) return;
  const make=(tag,parent,text,cls)=>{
    const el=document.createElement(tag);
    if (text) el.textContent=text;
    if (cls) el.className=cls;
    parent.append(el);
    return el;
  };
  const label=(key,fallback)=>labels.get(key)??fallback;
  const dialog=make('dialog',panel,null,'packDialog');
  const launch=make('button',panel,'光影包设置');
  const header=make('header',dialog);
  const back=make('button',header,'‹ 返回');
  const heading=make('b',header);
  const close=make('button',header,'关闭');
  close.onclick=()=>dialog.close();
  launch.onclick=()=>{dialog.showModal();render();};
  const search=make('input',dialog);
  search.type='search'; search.placeholder='搜索游戏菜单中的设置';
  const list=make('section',dialog);
  const note=make('small',dialog,'蓝点为预览器近似效果，灰色项未接入。其余项传给原包，效果取决于运行阶段和其他设置。');
  const actions=make('footer',dialog);
  const upload=make('input',actions);
  upload.type='file'; upload.accept='.txt,.properties'; upload.hidden=true;
  make('button',actions,'导入设置').onclick=()=>upload.click();
  upload.onchange=async()=>{
    const file=upload.files[0]; upload.value='';
    if (!file || file.size>1048576) return;
    let n=0;
    draft.clear();
    for (const [id,v] of packProperties(await file.text())) {
      if (ids.has(id) && options.get(id).values.includes(v)) {draft.set(id,v); n++;}
    }
    render();
    note.textContent='已读入 '+n+' 项。点击应用重新编译，未接入的选项仅保留数值。';
  };
  make('button',actions,'导出设置').onclick=()=>{
    const lines=[...draft].filter(([id,v])=>ids.has(id) && options.get(id).value!==v).map(([id,v])=>id+'='+v);
    const a=document.createElement('a');
    a.download='shader-settings.txt';
    a.href=URL.createObjectURL(new Blob([lines.join('\n')+'\n'],{type:'text/plain'}));
    a.click(); setTimeout(()=>URL.revokeObjectURL(a.href),1000);
  };
  make('button',actions,'重置').onclick=()=>{draft.clear();render();note.textContent='已恢复包内默认值，点击应用生效。';};
  const apply=make('button',actions,'应用');
  apply.id='applyPack';
  apply.onclick=()=>{dialog.close(); reload(draft,path);};
  function profile(token) {
    const key=token.slice(1,-1), profilesMap=key==='profile2'?profile2:profiles;
    if (!profilesMap.size) return;
    const line=make('label',list);
    make('span',line,'配置文件');
    const select=make('select',line);
    select.add(new Option('自定义',''));
    for (const name of profilesMap.keys()) select.add(new Option(label(key+'.'+name,name),name));
    select.onchange=()=>{
      if (!select.value) return;
      profileOptions(profilesMap,select.value,options,draft);
      const v=select.value;
      render();
      const control=list.querySelector('select[data-profile="'+key+'"]');
      if (control) control.value=v;
    };
    select.dataset.profile=key;
  }
  function option(opt) {
    const {id,values,flag}=opt, val=draft.get(id)??opt.value;
    const title=label('option.'+id,id);
    const line=make('label',list);
    const desc=label('option.'+id+'.comment',id);
    const active=opt.refs.some(name=>running.includes(name));
    const nativeWater=running.includes('gbuffers_water') && /^(?:WATER|WAVING_WATER)/.test(id);
    const approx=isSceneOption(id) && !nativeWater;
    const writable=!unsupportedPackOptions.has(id) && values.length>1 && (active || approx);
    line.title=desc+(approx?' · 预览器近似':writable?'':' · 未接入或只读');
    line.classList.toggle('approx',approx);
    line.classList.toggle('unavailable',!writable && values.length>1);
    make('span',line,title);
    const caption=v=>label('value.'+id+'.'+v,flag?(v==='true'?'开':'关'):v);
    if (values.length===1) { make('span',line,caption(val));return; }
    const control=make(opt.slider?'input':'select',line);
    control.dataset.option=id;
    control.disabled=!writable;
    control.setAttribute('aria-label',title||id);
    if (opt.slider) {
      control.type='range';control.min=0;control.max=values.length-1;control.value=values.indexOf(val);
      const display=make('output',line,caption(val));
      control.oninput=()=>{draft.set(id,values[control.value]);display.textContent=caption(values[control.value]);};
    } else {
      for (const v of values) control.add(new Option(caption(v),v));
      control.value=val;
      control.onchange=()=>draft.set(id,control.value);
    }
  }
  function render() {
    list.replaceChildren(); list.scrollTop=0;
    const key=path.at(-1), query=search.value.trim().toLowerCase();
    heading.textContent=query?'搜索结果':label(key,key==='screen'?'光影包设置':key.slice(7));
    back.disabled=path.length===1&&!query;
    const items=query?[...ids].filter(id=>(id+' '+label('option.'+id,'')).toLowerCase().includes(query)):screens.get(key);
    for (const id of items||[]) {
      if (id==='<empty>') {make('i',list);continue;}
      if (id==='<profile>'||id==='<profile2>') {profile(id);continue;}
      if (id.startsWith('[')) {
        const sub='screen.'+id.slice(1,-1);
        if (!screens.has(sub) || path.includes(sub)) continue;
        const btn=make('button',list,label(sub,id.slice(1,-1)).replace(/\s*>$/,'')+' ›');
        btn.dataset.screen=sub;
        btn.title=label(sub+'.comment','');
        btn.onclick=()=>{path.push(sub);render();};
      } else if (options.has(id)) option(options.get(id));
    }
    if (!list.childElementCount) make('small',list,'没有可显示的游戏选项');
  }
  search.oninput=render;
  back.onclick=()=>{if (search.value) search.value='';else if (path.length>1) path.pop();render();};
  render();
}

// Evaluate a small, non-executable subset of shaders.properties conditions.
// Unknown expressions never disable an otherwise usable program.
function disabledPackPrograms(props,options,settings,world='world0',textures=new Map()) {
  const disabled=new Set(), stack=[];
  let active=true;
  function evaluate(expr) {
    const disjunction=expr.split('||');
    if (disjunction.length>1) {
      const result=disjunction.map(evaluate);
      return result.includes(true)?true:result.includes(null)?null:false;
    }
    const conjunction=expr.split('&&');
    if (conjunction.length>1) {
      const result=conjunction.map(evaluate);
      return result.includes(false)?false:result.includes(null)?null:true;
    }
    const match=expr.trim().match(/^(!?)\s*(?:defined\s+)?(\w+)(?:\s*(==|!=|>=|<=|<|>)\s*(-?[\d.]+))?$/);
    if (!match || !options.has(match[2])) return null;
    const [,neg,key,op,right]=match,v=settings.get(key)??options.get(key).value;
    const a=Number(v),b=Number(right);
    const value=op?({'==':a===b,'!=':a!==b,'>=':a>=b,'<=':a<=b,'<':a<b,'>':a>b})[op]:v!=='false';
    return neg?!value:value;
  }
  for (let line of props.split('\n')) {
    line=line.trim();
    const guard=line.match(/^#(if|ifdef|ifndef)\s+(.+)$/);
    if (guard) {
      let result=evaluate(guard[2]);
      if (guard[1]==='ifndef' && result!==null) result=!result;
      stack.push({active,result});
      active=active && result===true;
    } else if (line.startsWith('#elif ') && stack.length) {
      const previous=stack.at(-1);
      const result=previous.result===false?evaluate(line.slice(6)):previous.result;
      active=previous.active && previous.result===false && result===true;
      previous.result=result;
    } else if (line.startsWith('#else') && stack.length) {
      const previous=stack.at(-1);
      active=previous.active && previous.result===false;
    } else if (line.startsWith('#endif') && stack.length) active=stack.pop().active;
    else if (active) {
      const image=line.match(/^(texture\.noise|texture\.(?:gbuffers|prepare|deferred|composite|shadow)\.\w+|customTexture\.\w+)\s*=\s*\/?([^:\s]+\.png)\s*$/i);
      if (image && !image[2].split('/').includes('..')) textures.set(image[1],image[2]);
      const m=line.match(/^program\.(?:(world-?\d+)\/)?(\w+)\.enabled\s*=\s*(.+?)\s*$/);
      if (m && (!m[1]||m[1]===world) && (m[3]==='false'||evaluate(m[3])===false)) disabled.add(m[2]);
    }
  }
  return disabled;
}
