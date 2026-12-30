// Parse only numeric shader-pack expressions. Never pass property text to JS or GLSL.
function packUniforms(properties) {
  const ops=new Map([
    ['||',[1,(a,b)=>a||b]],['&&',[2,(a,b)=>a&&b]],
    ['==',[3,(a,b)=>a===b]],['!=',[3,(a,b)=>a!==b]],
    ['<',[4,(a,b)=>a<b]],['>',[4,(a,b)=>a>b]],['<=',[4,(a,b)=>a<=b]],['>=',[4,(a,b)=>a>=b]],
    ['+',[5,(a,b)=>a+b]],['-',[5,(a,b)=>a-b]],['*',[6,(a,b)=>a*b]],['/',[6,(a,b)=>a/b]],['%',[6,(a,b)=>a%b]]
  ]);
  const calls=new Map('min max abs floor ceil round sin cos sqrt log exp pow tan'.split(' ').map(k=>[k,Math[k]]));
  calls.set('fmod',(a,b)=>a%b);
  calls.set('in',(value,...candidates)=>candidates.includes(value));
  calls.set('clamp',(a,l,h)=>Math.max(l,Math.min(a,h)));
  calls.set('if',(...args)=>{
    for (let i=0;i<args.length-1;i+=2) if (args[i]) return args[i+1];
    return args.at(-1);
  });
  function parse(text) {
    const t=text.match(/(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?|[A-Za-z_]\w*|&&|\|\||==|!=|>=|<=|\S/g)||[];
    if (t.length>384) throw Error();
    let i=0;
    function read(min=0) {
      let a;
      const k=t[i++];
      if (k==='-') {const value=read(7);a=get=>-value(get);}
      else if (k==='!') {const value=read(7);a=get=>!value(get);}
      else if (k==='(') {a=read();if(t[i++]!==')') throw Error();}
      else if (k==='random' && t[i]==='(' && t[i+1]===')') {
        i+=2;
        // All passes for the same frame must share this jitter sample.
        let frame,value;
        a=get=>{
          const n=get('frameCounter');
          if (frame!==n) {frame=n;value=Math.random();}
          return value;
        };
      } else if (t[i]==='(') {
        const fn=calls.get(k);
        if (!fn && k!=='smooth') throw Error();
        const args=[];
        do {i++;args.push(read());} while(t[i]===',');
        if (t[i++]!==')') throw Error();
        if (k==='smooth') {
          if (args.length<2 || args.length>4) throw Error();
          let last,value;
          a=get=>{
            const now=get('frameTimeCounter'),target=Number(args[1](get));
            const duration=(target<value?args[3]:null)?.(get)??args[2]?.(get)??1;
            if (last===undefined || now<last || duration<=0) value=target;
            else value+=(target-value)*(-Math.expm1(-(now-last)/duration));
            last=now;
            return value;
          };
        } else a=get=>fn(...args.map(v=>v(get)));
      } else if (t[i]==='.' && /^[xyzw]$/.test(t[i+1])) {
        const name=k+'.'+t[i+1];i+=2;
        a=get=>get(name);
      } else if (Number.isFinite(Number(k))) a=()=>Number(k);
      else if (k && /^\w+$/.test(k)) a=get=>get(k);
      else throw Error();
      while (ops.has(t[i]) && ops.get(t[i])[0]>=min) {
        const [priority,op]=ops.get(t[i++]),left=a,right=read(priority+1);
        a=get=>op(left(get),right(get));
      }
      return a;
    }
    const expr=read();
    if (i!==t.length) throw Error();
    return expr;
  }
  const defs=new Map();
  for (const [k,v] of packProperties(properties)) {
    const m=k.match(/^(?:variable|uniform)\.(float|int|bool)\.(\w+)$/);
    if (!m || defs.size>=1024) continue;
    try {defs.set(m[2],{type:m[1],expr:parse(v)});} catch {}
  }
  return {
    has:key=>defs.has(key),
    frame(values) {
      // Structure snapshots have no biome map. Use a representative biome
      // per dimension, with legacy numbers for packs that compare numeric IDs.
      const memo=new Map([['true',1],['false',0],['pi',Math.PI],
        ['BIOME_PLAINS',1],['BIOME_NETHER_WASTES',8],['BIOME_THE_END',9]]);
      let depth=0;
      function get(key) {
        if (Object.hasOwn(values,key)) return values[key];
        if (memo.has(key)) return memo.get(key);
        if (key.startsWith('BIOME_')) return -1;
        const def=defs.get(key);
        if (!def || depth>40) return 0;
        memo.set(key,0);
        depth++;
        const v=Number(def.expr(get));
        depth--;
        memo.set(key,Number.isFinite(v)?(def.type==='int'?Math.trunc(v):v):0);
        return memo.get(key);
      }
      return get;
    }
  };
}
