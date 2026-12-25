package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

/**
 * 生成单文件结构预览页：three.js 不参与，直接用 WebGL2 实例化绘制，
 * 数据、图集、脚本全部内联，双击即可打开离线把玩。
 */
public final class StructureHtmlWriter {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    /** 页面末尾极小的引导脚本：LZMA 解码器 + 把 code 里的 CSS/JS 注回页面。 */
    private static final String BOOT_JS = """
            function decode(s){
            let b=new Uint8Array(s.length),a=0,k=0,n=0
            function add(v,h=7){
            a=(a<<h)+v;k+=h
            while(k>=8){k-=8;b[n++]=a>>k;a&=(1<<k)-1}
            }
            for(let i=0;i<s.length;i++){
            let v=s.charCodeAt(i)
            if(v>=128){v-=128;add([0,13,60][v>>9]);add(v&511,9);continue}
            add(v)
            }
            let d=new DataView(b.buffer),out=new Uint8Array(d.getUint32(0,true)),lc=8-b[4],mask=(1<<b[5])-1,
            r=4294967295,c=d.getUint32(7),p=11,P=new Uint16Array(8000).fill(1024)
            function norm(){
            if(r<16777216){r*=256;c=c*256+b[p++]}
            }
            function bit(i){
            let q=P[i],v=(r>>>11)*q
            if(c<v){P[i]+=2048-q>>5;r=v;norm();return 0}
            c-=v;r-=v;P[i]-=q>>5;norm();return 1
            }
            function tree(i,l){
            let x=1
            while(x<1<<l)x=x*2+bit(i+x)
            return x-(1<<l)
            }
            function rev(i,l){
            let v=0,x=1
            for(let j=0;j<l;j++){let t=bit(i+x);x=x*2+t;v|=t<<j}
            return v
            }
            function length(i,m){
            return !bit(i)?2+tree(i+2+m*8,3):!bit(i+1)?10+tree(i+34+m*8,3):18+tree(i+66,8)
            }
            let j=0,t=0,D=1,E=1,F=1,G=1
            while(j<out.length){
            let m=j&mask,L=1
            if(!bit(t*4+m)){
            let h=1174+(out[j-1]>>lc)*768,x=1
            if(t>=7){
            let v=out[j-D]
            while(x<256){
            let y=v>>7&1;v<<=1
            let z=bit(h+256+y*256+x);x=x*2+z
            if(y!=z)break
            }
            }
            while(x<256)x=x*2+bit(h+x)
            out[j++]=x;t=t<4?0:t<10?t-3:t-6
            continue
            }
            if(bit(48+t)){
            if(!bit(60+t)){
            if(!bit(96+t*4+m)){t=t<7?9:11;out[j]=out[j-D];j++;continue}
            }else{
            let v
            if(!bit(72+t))v=E
            else{if(!bit(84+t))v=F;else{v=G;G=F}F=E}
            E=D;D=v
            }
            L=length(466,m);t=t<7?8:11
            }else{
            G=F;F=E;E=D
            L=length(144,m);t=t<7?7:10
            let u=tree(788+Math.min(L-2,3)*64,6);D=u
            if(u>=4){
            let l=(u>>1)-1;D=(2+(u&1))<<l
            if(u<14)D+=rev(1044+D-u-1,l)
            else{
            for(let i=l-1;i>=4;i--){r>>>=1;if(c>=r){c-=r;D+=1<<i}norm()}
            D+=rev(1158,4)
            }
            }
            D++
            }
            if(D<1||D>j||j+L>out.length)throw Error('Invalid LZMA')
            while(L--){out[j]=out[j-D];j++}
            }
            return out
            }
            {let [css,js]=new TextDecoder().decode(decode(document.getElementById('code').textContent)).split('\\0');
            document.querySelector('style').textContent=css;
            let el=document.createElement('script');el.textContent=js;document.body.appendChild(el)}
            """;

    private StructureHtmlWriter() {
    }

    public static void write(Path html, Path jsonFile, StructureModelBuilder.Result result) throws IOException {
        // 结构数据单独编成紧凑二进制容器，再 LZMA 压缩成安全字符文本
        byte[] container = StructureHtmlPacker.packContainer(result.json, result.atlas);
        String blobText = StructureHtmlPacker.packText(container, 1);
        // 模板本身也拆出 CSS / JS 一起压缩，页面先只保留空壳
        int styleOpen = TEMPLATE.indexOf("<style>");
        int styleClose = TEMPLATE.indexOf("</style>", styleOpen);
        int scriptOpen = TEMPLATE.indexOf("<script>");
        int scriptClose = TEMPLATE.lastIndexOf("</script>");
        String css = TEMPLATE.substring(styleOpen + 7, styleClose);
        String js = TEMPLATE.substring(scriptOpen + 8, scriptClose);
        byte[] templateBytes = (css + ((char) 0) + js).getBytes(StandardCharsets.UTF_8);
        String codeText = StructureHtmlPacker.packText(templateBytes, 0);
        String head = TEMPLATE.substring(0, styleOpen) + "<style></style>"
                + TEMPLATE.substring(styleClose + 8, scriptOpen);
        String tail = TEMPLATE.substring(scriptClose + 9);
        String htmlText = head
                + "<script type=\"application/octet-stream\" id=\"code\">" + codeText + "</script>\n"
                + "<script type=\"application/octet-stream\" id=\"blob\">" + blobText + "</script>\n"
                + "<script>" + BOOT_JS + "</script>\n"
                + tail;
        Files.writeString(html, htmlText, StandardCharsets.UTF_8);
        if (jsonFile != null) {
            // 单独落盘的 JSON 仍保留可读的 data URL 图集，方便调试
            String atlas = dataUrl(result.atlas);
            result.json.addProperty("atlasImage", atlas);
            result.json.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
            String pretty = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create()
                    .toJson(result.json);
            Files.writeString(jsonFile, pretty, StandardCharsets.UTF_8);
        }
    }

    /** 命名空间下的索引页。条目为 {文件名, 显示名, 尺寸说明}。 */
    public static void writeIndex(Path file, String namespace, String label,
                                  List<String[]> entries) throws IOException {
        StringBuilder rows = new StringBuilder();
        for (String[] entry : entries) {
            rows.append("<a class=\"card\" href=\"").append(entry[0]).append("\">")
                    .append("<b>").append(escape(entry[1])).append("</b>")
                    .append("<span>").append(escape(entry[2])).append("</span>")
                    .append("</a>\n");
        }
        String html = INDEX_TEMPLATE
                .replace("__NS__", escape(namespace))
                .replace("__LABEL__", escape(label))
                .replace("__COUNT__", String.valueOf(entries.size()))
                .replace("__ROWS__", rows.toString());
        Files.writeString(file, html, StandardCharsets.UTF_8);
    }

    private static String dataUrl(java.awt.image.BufferedImage image) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (IOException e) {
            return "";
        }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static final String INDEX_TEMPLATE = """
            <!DOCTYPE html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <title>__NS__ · __LABEL__预览</title>
            <style>
              body { margin: 0; background: #14181d; color: #dfe6ee;
                     font-family: "Microsoft YaHei", system-ui, sans-serif; padding: 32px; }
              h1 { font-size: 20px; font-weight: 600; margin: 0 0 6px; }
              p.hint { color: #78828d; font-size: 13px; margin: 0 0 22px; }
              .grid { display: grid; gap: 10px;
                      grid-template-columns: repeat(auto-fill, minmax(220px, 1fr)); }
              .card { display: flex; flex-direction: column; gap: 4px; padding: 12px 14px;
                      border: 1px solid #2a323b; border-radius: 8px; background: #1b2128;
                      color: inherit; text-decoration: none; }
              .card:hover { border-color: #4a90d9; background: #212a33; }
              .card b { font-size: 14px; font-weight: 600; }
              .card span { font-size: 12px; color: #78828d; }
            </style>
            </head>
            <body>
            <h1>__NS__ · __LABEL__预览</h1>
            <p class="hint">共 __COUNT__ 个__LABEL__，点击进入可旋转的 3D 预览。</p>
            <div class="grid">
            __ROWS__
            </div>
            </body>
            </html>
            """;

    private static final String TEMPLATE = """
            <!DOCTYPE html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no, viewport-fit=cover">
            <title>结构预览</title>
            <style>
              html, body { margin: 0; width: 100%; height: 100%; overflow: hidden; background: #14181d;
                           color: #dfe6ee; font-family: "Microsoft YaHei", system-ui, sans-serif;
                           -webkit-user-select: none; user-select: none; overscroll-behavior: none;
                           -webkit-text-size-adjust: 100%; }
              @supports (height: 100dvh) { body { height: 100dvh; } }
              #view { display: block; width: 100%; height: 100%; touch-action: none;
                      -webkit-touch-callout: none; }
              #hud { position: fixed; left: 16px; top: 16px; padding: 12px 14px; max-width: 380px;
                     max-height: calc(100% - 120px); overflow: auto;
                     background: rgba(20, 24, 29, .86); border: 1px solid #2a323b; border-radius: 8px;
                     font-size: 13px; line-height: 1.6; }
              #hud b { font-size: 15px; color: #8ec2ff; }
              #hud .meta { color: #78828d; font-size: 12px; }
              #hud .chips { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 8px; }
              #hud .chip { display: inline-flex; align-items: center; gap: 4px;
                           font-size: 11px; color: #9fb0c0; }
              #hud .chip i { width: 12px; height: 12px; border-radius: 2px;
                             border: 1px solid #3a4450; }
              #hud .kv { display: flex; gap: 8px; font-size: 11px; margin-top: 4px;
                         color: #9fb0c0; }
              #hud .kv span { flex: 0 0 auto; color: #78828d; }
              #hud .kv b { font-weight: 400; font-size: 11px; color: #c3cfdb;
                           word-break: break-all; }
              #hud hr { border: 0; border-top: 1px solid #2a323b; margin: 8px 0; }
              #panel { position: fixed; right: 16px; top: 16px; width: 320px; max-height: calc(100% - 32px);
                       overflow: auto; padding: 12px 14px; background: rgba(20, 24, 29, .9);
                       border: 1px solid #2a323b; border-radius: 8px; font-size: 12px;
                       line-height: 1.6; display: none; }
              #panel h2 { font-size: 13px; margin: 0 0 6px; color: #8ec2ff; }
              #panel pre { margin: 0; white-space: pre-wrap; word-break: break-all;
                           color: #9fb0c0; font-family: Consolas, monospace; font-size: 11px; }
              #bar { position: fixed; left: 50%; bottom: 20px; transform: translateX(-50%);
                     display: flex; gap: 12px; align-items: center; padding: 8px 16px;
                     background: rgba(20, 24, 29, .9); border: 1px solid #2a323b;
                     border-radius: 24px; font-size: 12px; }
              #bar input[type=range] { width: 220px; }
              #bar label { color: #9fb0c0; }
              #bar button { background: #232c36; color: #dfe6ee; border: 1px solid #3a4450;
                            border-radius: 12px; padding: 3px 10px; font-size: 12px;
                            font-family: inherit; cursor: pointer; }
              #bar button:hover { border-color: #4a90d9; color: #8ec2ff; }
              #ent { position: fixed; right: 16px; bottom: 20px; max-width: 300px; padding: 8px 12px;
                     background: rgba(20, 24, 29, .9); border: 1px solid #2a323b; border-radius: 8px;
                     font-size: 11px; color: #9fb0c0; line-height: 1.6; display: none; }
              #ent summary { cursor: pointer; color: #8ec2ff; font-weight: 600;
                             list-style: none; outline: none; }
              #ent summary::-webkit-details-marker { display: none; }
              #ent summary::after { content: ' ▸'; color: #78828d; }
              #ent[open] summary::after { content: ' ▾'; }
              #ent #entList { margin-top: 4px; max-height: 150px; overflow: auto; }
              #stick { position: fixed; left: 20px; bottom: calc(24px + env(safe-area-inset-bottom));
                       width: 112px; height: 112px; border-radius: 50%; display: none;
                       background: rgba(20, 24, 29, .5); border: 2px solid rgba(142, 194, 255, .35);
                       touch-action: none; z-index: 2; }
              #knob { position: absolute; left: 50%; top: 50%; width: 46px; height: 46px;
                      margin: -23px 0 0 -23px; border-radius: 50%; pointer-events: none;
                      background: rgba(142, 194, 255, .55);
                      border: 2px solid rgba(223, 230, 238, .75); }
              @media (max-width: 720px), (max-height: 520px) {
                #hud { left: 8px; top: 8px; padding: 8px 10px; max-width: calc(100% - 16px);
                       max-height: 34%; font-size: 12px; }
                #hud b { font-size: 13px; }
                #panel { left: 8px; right: 8px; top: auto; width: auto; padding: 10px 12px;
                         bottom: calc(108px + env(safe-area-inset-bottom)); max-height: 40%; }
                #ent { left: auto; right: 8px; bottom: calc(108px + env(safe-area-inset-bottom));
                       max-width: 58%; max-height: 34%; overflow: auto; }
                #ent #entList { max-height: 20vh; }
                #bar { left: 8px; right: 8px; bottom: calc(10px + env(safe-area-inset-bottom));
                       transform: none; flex-wrap: wrap; justify-content: center; gap: 6px 10px;
                       padding: 8px 10px; border-radius: 16px; max-height: 38%; overflow: auto; }
                #bar input[type=range] { width: min(36vw, 170px); min-height: 28px; }
                #bar button { min-height: 34px; padding: 6px 12px; font-size: 13px;
                              border-radius: 17px; }
                #stick { left: 12px; bottom: calc(108px + env(safe-area-inset-bottom)); }
                #hud, #panel, #ent { touch-action: auto; -webkit-overflow-scrolling: touch; }
              }
              @media (orientation: landscape) and (max-height: 520px) {
                #hud { max-width: 42%; max-height: 34%; font-size: 11px; line-height: 1.45;
                       padding: 6px 9px; }
                #hud b { font-size: 12px; }
                #bar { left: auto; right: 8px; bottom: calc(8px + env(safe-area-inset-bottom));
                       transform: none; flex-wrap: nowrap; max-width: calc(100% - 132px);
                       overflow-x: auto; padding: 6px 10px; gap: 6px 8px; border-radius: 14px; }
                #bar input[type=range] { width: min(22vw, 120px); }
                #bar button { min-height: 32px; padding: 5px 10px; font-size: 12px; }
                #panel { left: auto; right: 8px; top: 8px; bottom: auto;
                         width: min(300px, 42%); max-height: 42%; }
                #ent { left: auto; right: 8px; top: auto;
                       bottom: calc(58px + env(safe-area-inset-bottom));
                       max-width: 44%; max-height: 32%; }
                #stick { left: 12px; bottom: calc(12px + env(safe-area-inset-bottom));
                         width: 100px; height: 100px; }
                #knob { width: 42px; height: 42px; margin: -21px 0 0 -21px; }
              }
            </style>
            </head>
            <body>
            <canvas id="view"></canvas>
            <div id="hud"></div>
            <div id="panel"><h2>方块</h2><pre id="panelBody"></pre></div>
            <details id="ent"><summary id="entHead"></summary><div id="entList"></div></details>
            <div id="bar">
              <button id="mode">轨道视角</button>
              <button id="xray" title="所有方块半透明显示，方便看穿建筑（不影响相机移动）">透视：关</button>
              <button id="noclip" title="自由视角下相机可以穿过方块飞行（不改变方块透明度）">穿墙：关</button>
              <button id="showEnt" title="显示或隐藏结构内的生物实体模型">生物：关</button>
              <span id="speedLabel" style="color:#9fb0c0; display:none"></span>
              <label>层剖切</label>
              <input id="cut" type="range" min="0" max="100" value="100">
              <label id="cutLabel">全部</label>
              <span id="stat" style="color:#78828d"></span>
            </div>
            <div id="stick"><div id="knob"></div></div>
            <script>
            function restore(r){
             let dv=new DataView(r.buffer),p=7,end=p+dv.getUint32(3,true)
             let meta=JSON.parse(new TextDecoder().decode(r.subarray(p,end)))
             p=end
             let qv=Array.from({length:meta.qvals},()=>{let v=dv.getFloat32(p,true);p+=4;return v})
             function u(){let a=dv.getUint16(p,true);p+=2;return a}
             function read(){
              let a=0,b=0,c
              do{c=r[p++];a|=(c&127)<<b;b+=7}while(c&128)
              return a
             }
             let states=meta.states.map(s=>{
              let q=Array.from({length:s.n},()=>qv[u()])
              return {id:s.id,translucent:!!s.t,q,...s.r}
             })
             let keys=['extra','extraAlpha','entityExtra','entityAlpha'],prev=[0,0,0]
             for(let key of keys)if(key in meta)meta[key]=new Array(meta[key])
             for(let pass=0;pass<(r[2]?1:4);pass++){
              for(let key of keys){
               let a=meta[key]
               if(!a)continue
               for(let i=0;i<a.length;i++){
                let k=i%23,j=k<20&&k%5<3?k%5:3
                if(!r[2]&&j!==pass)continue
                let v=read()
                a[i]=(j===3?v:prev[j]+=(v>>>1)^-(v&1))/10000
               }
              }
             }
             let N=meta.blockCount,blocks=new Array(N),w=meta.size[0],depth=meta.size[2],pos=-1
             function set(b,v){
              if(v>=states.length){b.push(1);v-=states.length}
              b[3]=v
             }
             if(r[1]>=2){
              let h=meta.size[1],s=w*depth,grid=new Uint16Array(s*h)
              let i=(r[1]>>1)-1,dense=r[1]&1,gap=p+4
              if(!dense)p=gap+4*dv.getUint32(p,true)
              let [a,b,c,A,B]=[[1,w,s,w,depth],[w,1,s,depth,w],[1,s,w,w,h],[w,s,1,depth,h],[s,1,w,h,w],[s,w,1,h,depth]][i]
              let j=0
              while(dense?pos+1<grid.length:j<N){
               pos++
               let v=r[p++]
               if(!v){
                if(!dense){pos+=dv.getUint32(gap,true)-1;gap+=4}
                continue
               }
               if(v>=128)v=(v-128)*256+r[p++]
               let q=Math.floor(pos/A)
               grid[pos%A*a+q%B*b+Math.floor(q/B)*c]=v
               j++
              }
              j=0
              for(let i=0;i<grid.length;i++)if(grid[i]){
               let b=blocks[j++]=[i%w,Math.floor(i/s),Math.floor(i/w)%depth,0]
               set(b,grid[i]-1)
              }
             }else
             for(let i=0;i<N;i++){
              let v=read()
              if(r[1]){
               while(v<2){pos+=v?1:read()+3;v=read()}
               pos++
              }else pos+=v+1
              let b=blocks[i]=[pos%w,Math.floor(pos/(w*depth)),Math.floor(pos/w)%depth,0]
              if(r[1])set(b,v-2)
             }
             if(!r[1])for(let b of blocks)set(b,read())
             let n=u(),W=meta.atlas.w,H=meta.atlas.h,tiles=Array.from({length:W*H/256},u)
             let pixels=new Uint8Array(W*H*4),src=r.subarray(p)
             if(r[0]){
              let pal=new Uint32Array(256),tex=new Uint32Array(n*256),idx=p
              p+=tex.length
              for(let i=0;i<tex.length;i++){
               let x=r[idx++]
               if(i%256===0)var count=0
               if(x===count){pal[count++]=dv.getUint32(p,true);p+=4}
               tex[i]=pal[x]
              }
              src=new Uint8Array(tex.buffer)
             }
             for(let i=0;i<tiles.length;i++){
              let offset=tiles[i]*1024,dst=(i*16%W+Math.floor(i*16/W)*W*16)*4
              for(let j=0;j<16;j++,offset+=64,dst+=4*W)pixels.set(src.subarray(offset,offset+64),dst)
             }
             let out={}
             for(let k in meta)if(!['states','qvals','blockCount','hasFifth','atlasBytes','qB','atlasRaw'].includes(k))out[k]=meta[k]
             return {...out,states,blocks,atlasImage:pixels}
            }
            const DATA = restore(decode(document.getElementById("blob").textContent));
            const ATLAS_URL = DATA.atlasImage;

            const canvas = document.getElementById('view');
            const gl = canvas.getContext('webgl2', {antialias: true, alpha: false});
            if (!gl) {
              document.body.innerHTML = '<p style="padding:32px;line-height:1.8">当前浏览器不支持 WebGL2，请在系统浏览器（Chrome / Edge / Safari）中打开本文件。</p>';
            }
            const size = DATA.size;
            const maxDim = Math.max(size[0], size[1], size[2]);
            const center = [size[0] / 2, size[1] / 2, size[2] / 2];
            // 触屏设备隐藏依赖鼠标锁定和键盘的自由视角相关按钮
            const isTouch = !!(window.matchMedia && matchMedia('(hover: none) and (pointer: coarse)').matches);

            let instances = DATA.states.map(() => []);
            for (const b of DATA.blocks) {
              // b[4] = 1：这个格子的几何已经单独录制在 extra 里，别再铺一遍状态模型
              if (b[4]) continue;
              instances[b[3]].push(b[0], b[1], b[2]);
            }
            // 体素索引：用于点击拾取
            const grid = new Int32Array(size[0] * size[1] * size[2]).fill(-1);
            for (const b of DATA.blocks) {
              grid[(b[1] * size[2] + b[2]) * size[0] + b[0]] = b[3];
            }

            const VS = `#version 300 es
            in vec3 aPos; in vec2 aUV; in vec3 aCol; in vec3 aOff;
            uniform mat4 uVP; uniform float uBlockMode;
            out vec2 vUV; out vec3 vCol; out float vY; out float vLayer;
            void main() {
              vec3 p = aPos + aOff;
              vY = p.y; vUV = aUV; vCol = aCol;
              vLayer = uBlockMode > 0.5 ? aOff.y : -1.0;
              gl_Position = uVP * vec4(p, 1.0);
            }`;

            const FS = `#version 300 es
            precision highp float;
            in vec2 vUV; in vec3 vCol; in float vY; in float vLayer;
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
              cutLayer: gl.getUniformLocation(program, 'uCutLayer'),
              vp: gl.getUniformLocation(program, 'uVP'),
              tex: gl.getUniformLocation(program, 'uTex'),
              cut: gl.getUniformLocation(program, 'uCut'),
              alpha: gl.getUniformLocation(program, 'uAlpha')
            };

            // 每个状态一套几何 + 一份实例坐标
            function makeMesh(q, offsets) {
              const n = q.length / 23;
              const pos = new Float32Array(n * 12);
              const uv = new Float32Array(n * 8);
              const col = new Float32Array(n * 12);
              for (let k = 0; k < n; k++) {
                const base = k * 23;
                for (let v = 0; v < 4; v++) {
                  pos[k * 12 + v * 3] = q[base + v * 5];
                  pos[k * 12 + v * 3 + 1] = q[base + v * 5 + 1];
                  pos[k * 12 + v * 3 + 2] = q[base + v * 5 + 2];
                  uv[k * 8 + v * 2] = q[base + v * 5 + 3];
                  uv[k * 8 + v * 2 + 1] = q[base + v * 5 + 4];
                  col[k * 12 + v * 3] = q[base + 20];
                  col[k * 12 + v * 3 + 1] = q[base + 21];
                  col[k * 12 + v * 3 + 2] = q[base + 22];
                }
              }
              const index = new Uint32Array(n * 6);
              for (let k = 0; k < n; k++) {
                index[k * 6] = k * 4;
                index[k * 6 + 1] = k * 4 + 1;
                index[k * 6 + 2] = k * 4 + 2;
                index[k * 6 + 3] = k * 4;
                index[k * 6 + 4] = k * 4 + 2;
                index[k * 6 + 5] = k * 4 + 3;
              }
              const mesh = {count: n * 6, vao: gl.createVertexArray(), offsets: offsets.length / 3};
              gl.bindVertexArray(mesh.vao);
              bindAttr(loc.pos, pos, 3);
              bindAttr(loc.uv, uv, 2);
              bindAttr(loc.col, col, 3);
              const indexBuf = gl.createBuffer();
              gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, indexBuf);
              gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, index, gl.STATIC_DRAW);
              const offBuf = gl.createBuffer();
              gl.bindBuffer(gl.ARRAY_BUFFER, offBuf);
              gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(offsets), gl.STATIC_DRAW);
              gl.enableVertexAttribArray(loc.off);
              gl.vertexAttribPointer(loc.off, 3, gl.FLOAT, false, 0, 0);
              gl.vertexAttribDivisor(loc.off, 1);
              gl.bindVertexArray(null);
              return mesh;
            }

            const meshes = [];
            for (let i = 0; i < DATA.states.length; i++) {
              const st = DATA.states[i];
              const mesh = makeMesh(st.q, instances[i]);
              mesh.translucent = false;
              meshes.push(mesh);
              if (st.qAlpha && st.qAlpha.length) {
                const alphaMesh = makeMesh(st.qAlpha, instances[i]);
                alphaMesh.translucent = true;
                meshes.push(alphaMesh);
              }
            }
            // 方块实体单独录到的几何：坐标已是结构绝对坐标，一份实例固定在原点
            const extraMeshes = [];
            for (const group of [[DATA.extra, false], [DATA.extraAlpha, true]]) {
              if (!group[0] || !group[0].length) continue;
              const mesh = makeMesh(group[0], [0, 0, 0]);
              mesh.translucent = group[1];
              extraMeshes.push(mesh);
            }
            // 生物实体单独一份网格，默认不显示，由工具栏开关控制
            const entityMeshes = [];
            for (const group of [[DATA.entityExtra, false], [DATA.entityAlpha, true]]) {
              if (!group[0] || !group[0].length) continue;
              const mesh = makeMesh(group[0], [0, 0, 0]);
              mesh.translucent = group[1];
              entityMeshes.push(mesh);
            }

            function bindAttr(location, data, size) {
              const buf = gl.createBuffer();
              gl.bindBuffer(gl.ARRAY_BUFFER, buf);
              gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW);
              gl.enableVertexAttribArray(location);
              gl.vertexAttribPointer(location, size, gl.FLOAT, false, 0, 0);
            }

            // 图集
            const texture = gl.createTexture();
            gl.bindTexture(gl.TEXTURE_2D, texture);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
            gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
            const img = {complete: true, width: DATA.atlas.w};
            img.onload = () => {
              gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
              gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, DATA.atlas.w, DATA.atlas.h, 0,
                            gl.RGBA, gl.UNSIGNED_BYTE, ATLAS_URL);
              gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
              draw();
            };
            Promise.resolve().then(img.onload);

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
              // 被层剖切隐藏的方块不再拦路，否则会在空气墙上卡住
              if (iy + 0.5 > cutPlane()) return false;
              const st = grid[(iy * size[2] + iz) * size[0] + ix];
              if (st < 0) return false;
              // 水、玻璃这类半透明方块不挡路，否则会卡在池塘里
              return !DATA.states[st].translucent;
            }

            function blockedAt(p) {
              const r = 0.2;
              return solidAt(p[0], p[1], p[2])
                  || solidAt(p[0] + r, p[1], p[2]) || solidAt(p[0] - r, p[1], p[2])
                  || solidAt(p[0], p[1] + r, p[2]) || solidAt(p[0], p[1] - r, p[2])
                  || solidAt(p[0], p[1], p[2] + r) || solidAt(p[0], p[1], p[2] - r);
            }

            // 只在按住移动键时逐帧重绘，静止时不占 GPU
            function frame(t) {
              rafId = 0;
              const dt = lastT > 0 ? Math.min((t - lastT) / 1000, 0.1) : 0.016;
              lastT = t;
              if (mode !== 'free') return;
              moveFree(dt);
              draw();
              if (keys.size > 0 || joyActive) {
                rafId = requestAnimationFrame(frame);
              } else {
                lastT = 0;
              }
            }

            function startMoveLoop() {
              if (rafId) return;
              lastT = 0;
              rafId = requestAnimationFrame(frame);
            }

            let cutLayer = size[1];
            let xray = false;
            let noclip = false;
            let showEntities = false;
            function draw() {
              if (!img.complete || img.width === 0) return;
              const dpr = Math.min(window.devicePixelRatio || 1, 2);
              const w = Math.floor(canvas.clientWidth * dpr);
              const h = Math.floor(canvas.clientHeight * dpr);
              if (canvas.width !== w || canvas.height !== h) {
                canvas.width = w; canvas.height = h;
              }
              gl.viewport(0, 0, w, h);
              gl.clearColor(0.078, 0.094, 0.113, 1);
              gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
              gl.enable(gl.DEPTH_TEST);
              gl.depthFunc(gl.LEQUAL);
              gl.disable(gl.CULL_FACE);

              const proj = perspective(mat4(), Math.PI / 4, w / h, 0.1, maxDim * 12);
              const cam = camera();
              const view = lookAt(mat4(), cam.eye, cam.at, [0, 1, 0]);
              const vp = multiply(mat4(), proj, view);
              gl.uniformMatrix4fv(loc.vp, false, vp);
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
              drawPass(false);
              // 半透明：最后画，关掉深度写入；透视模式下也要一起变淡，别留一层实心壳
              gl.enable(gl.BLEND);
              gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
              gl.depthMask(false);
              gl.uniform1f(loc.alpha, xray ? 0.22 : 1.0);
              drawPass(true);
              gl.depthMask(true);
              gl.disable(gl.BLEND);
            }

            function drawPass(translucent) {
              gl.uniform1f(loc.blockMode, 1.0);
              for (let i = 0; i < meshes.length; i++) {
                const m = meshes[i];
                if (!m.offsets || m.count === 0 || m.translucent !== translucent) continue;
                gl.bindVertexArray(m.vao);
                gl.drawElementsInstanced(gl.TRIANGLES, m.count, gl.UNSIGNED_INT, 0, m.offsets);
              }
              gl.uniform1f(loc.blockMode, 0.0);
              for (const m of extraMeshes) {
                if (m.count === 0 || m.translucent !== translucent) continue;
                gl.bindVertexArray(m.vao);
                gl.drawElementsInstanced(gl.TRIANGLES, m.count, gl.UNSIGNED_INT, 0, 1);
              }
              if (showEntities) {
                for (const m of entityMeshes) {
                  if (m.count === 0 || m.translucent !== translucent) continue;
                  gl.bindVertexArray(m.vao);
                  gl.drawElementsInstanced(gl.TRIANGLES, m.count, gl.UNSIGNED_INT, 0, 1);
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
                draw();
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
              draw();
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
              draw();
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
                draw();
              } else if (own.length >= 2 && mode === 'orbit') {
                const p = pinchInfo(own);
                if (tPinchDist > 0) {
                  dist = Math.max(maxDim * 0.25, Math.min(maxDim * 8, dist * (tPinchDist / p.dist)));
                }
                const dx = p.mx - tMidX, dy = p.my - tMidY;
                tPinchDist = p.dist; tMidX = p.mx; tMidY = p.my;
                panBy(dx, dy);
                draw();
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
              startMoveLoop();
            }, {passive: false});
            stick.addEventListener('touchmove', e => {
              e.preventDefault();
              for (const t of e.changedTouches) {
                if (t.identifier === joyId) { setJoy(t.clientX, t.clientY); break; }
              }
              if (joyActive) startMoveLoop();
            }, {passive: false});
            function endJoy(e) {
              e.preventDefault();
              for (const t of e.changedTouches) {
                if (t.identifier === joyId) { resetJoy(); break; }
              }
            }
            stick.addEventListener('touchend', endJoy, {passive: false});
            stick.addEventListener('touchcancel', endJoy, {passive: false});
            window.addEventListener('resize', () => draw());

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
              if (box && DATA.entities && DATA.entities.length) {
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
              startMoveLoop();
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
              draw();
            }
            cutEl.addEventListener('input', refreshCut);

            // ===== 拾取 =====
            const panel = document.getElementById('panel');
            const panelBody = document.getElementById('panelBody');
            function pick(e) {
              const rect = canvas.getBoundingClientRect();
              const nx = ((e.clientX - rect.left) / rect.width) * 2 - 1;
              const ny = 1 - ((e.clientY - rect.top) / rect.height) * 2;
              const cam0 = camera();
              const proj = perspective(mat4(), Math.PI / 4, rect.width / rect.height, 0.1, maxDim * 12);
              const view = lookAt(mat4(), cam0.eye, cam0.at, [0, 1, 0]);
              // 反投影：把屏幕远近两点变换回世界空间
              const inv = invert(multiply(mat4(), proj, view));
              if (!inv) return;
              const p0 = transform(inv, [nx, ny, -1]);
              const p1 = transform(inv, [nx, ny, 1]);
              let dir = [p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2]];
              const dl = Math.hypot(dir[0], dir[1], dir[2]) || 1;
              dir = [dir[0] / dl, dir[1] / dl, dir[2] / dl];
              const step = 0.08;
              const maxT = maxDim * 4;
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

            function transform(m, v) {
              const w = m[3] * v[0] + m[7] * v[1] + m[11] * v[2] + m[15];
              return [
                (m[0] * v[0] + m[4] * v[1] + m[8] * v[2] + m[12]) / w,
                (m[1] * v[0] + m[5] * v[1] + m[9] * v[2] + m[13]) / w,
                (m[2] * v[0] + m[6] * v[1] + m[10] * v[2] + m[14]) / w
              ];
            }

            function invert(m) {
              const a = m, inv = new Float32Array(16);
              inv[0] = a[5]*a[10]*a[15] - a[5]*a[11]*a[14] - a[9]*a[6]*a[15] + a[9]*a[7]*a[14] + a[13]*a[6]*a[11] - a[13]*a[7]*a[10];
              inv[4] = -a[4]*a[10]*a[15] + a[4]*a[11]*a[14] + a[8]*a[6]*a[15] - a[8]*a[7]*a[14] - a[12]*a[6]*a[11] + a[12]*a[7]*a[10];
              inv[8] = a[4]*a[9]*a[15] - a[4]*a[11]*a[13] - a[8]*a[5]*a[15] + a[8]*a[7]*a[13] + a[12]*a[5]*a[11] - a[12]*a[7]*a[9];
              inv[12] = -a[4]*a[9]*a[14] + a[4]*a[10]*a[13] + a[8]*a[5]*a[14] - a[8]*a[6]*a[13] - a[12]*a[5]*a[10] + a[12]*a[6]*a[9];
              inv[1] = -a[1]*a[10]*a[15] + a[1]*a[11]*a[14] + a[9]*a[2]*a[15] - a[9]*a[3]*a[14] - a[13]*a[2]*a[11] + a[13]*a[3]*a[10];
              inv[5] = a[0]*a[10]*a[15] - a[0]*a[11]*a[14] - a[8]*a[2]*a[15] + a[8]*a[3]*a[14] + a[12]*a[2]*a[11] - a[12]*a[3]*a[10];
              inv[9] = -a[0]*a[9]*a[15] + a[0]*a[11]*a[13] + a[8]*a[1]*a[15] - a[8]*a[3]*a[13] - a[12]*a[1]*a[11] + a[12]*a[3]*a[9];
              inv[13] = a[0]*a[9]*a[14] - a[0]*a[10]*a[13] - a[8]*a[1]*a[14] + a[8]*a[2]*a[13] + a[12]*a[1]*a[10] - a[12]*a[2]*a[9];
              inv[2] = a[1]*a[6]*a[15] - a[1]*a[7]*a[14] - a[5]*a[2]*a[15] + a[5]*a[3]*a[14] + a[13]*a[2]*a[7] - a[13]*a[3]*a[6];
              inv[6] = -a[0]*a[6]*a[15] + a[0]*a[7]*a[14] + a[4]*a[2]*a[15] - a[4]*a[3]*a[14] - a[12]*a[2]*a[7] + a[12]*a[3]*a[6];
              inv[10] = a[0]*a[5]*a[15] - a[0]*a[7]*a[13] - a[4]*a[1]*a[15] + a[4]*a[3]*a[13] + a[12]*a[1]*a[7] - a[12]*a[3]*a[5];
              inv[14] = -a[0]*a[5]*a[14] + a[0]*a[6]*a[13] + a[4]*a[1]*a[14] - a[4]*a[2]*a[13] - a[12]*a[1]*a[6] + a[12]*a[2]*a[5];
              inv[3] = -a[1]*a[6]*a[11] + a[1]*a[7]*a[10] + a[5]*a[2]*a[11] - a[5]*a[3]*a[10] - a[9]*a[2]*a[7] + a[9]*a[3]*a[6];
              inv[7] = a[0]*a[6]*a[11] - a[0]*a[7]*a[10] - a[4]*a[2]*a[11] + a[4]*a[3]*a[10] + a[8]*a[2]*a[7] - a[8]*a[3]*a[6];
              inv[11] = -a[0]*a[5]*a[11] + a[0]*a[7]*a[9] + a[4]*a[1]*a[11] - a[4]*a[3]*a[9] - a[8]*a[1]*a[7] + a[8]*a[3]*a[5];
              inv[15] = a[0]*a[5]*a[10] - a[0]*a[6]*a[9] - a[4]*a[1]*a[10] + a[4]*a[2]*a[9] + a[8]*a[1]*a[6] - a[8]*a[2]*a[5];
              let det = a[0] * inv[0] + a[1] * inv[4] + a[2] * inv[8] + a[3] * inv[12];
              if (!det) return null;
              det = 1 / det;
              for (let i = 0; i < 16; i++) inv[i] *= det;
              return inv;
            }

            function showBlock(x, y, z, stateIndex) {
              const state = DATA.states[stateIndex].id;
              const key = x + ',' + y + ',' + z;
              let text = state + '\\n坐标 (' + x + ', ' + y + ', ' + z + ')';
              const be = DATA.blockEntities[key];
              if (be) text += '\\n\\n方块实体 NBT:\\n' + be;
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
              const actual = DATA.blocks.length;
              const plan = size[0] * size[1] * size[2];
              document.getElementById('hud').innerHTML =
                '<b>' + DATA.id + '</b><br>' +
                '<span class="meta">尺寸 ' + size[0] + ' × ' + size[1] + ' × ' + size[2] +
                ' · 方块 ' + actual + ' / ' + plan + ' · 状态 ' + DATA.states.length + '</span>';
              document.getElementById('stat').textContent = '';
              // 群系/维度：色卡与定义摘要；结构页这两项不存在
              let extra = '';
              if (DATA.colors) {
                extra += '<div class="chips">';
                for (const name in DATA.colors) {
                  extra += '<span class="chip"><i style="background:' + DATA.colors[name] +
                      '"></i>' + escapeHtml(name) + '</span>';
                }
                extra += '</div>';
              }
              if (DATA.terrainMissing) {
                extra += '<div class="kv"><span>地形</span><b>没有取到切片，只有定义</b></div>';
              }
              if (DATA.meta) {
                extra += '<hr>';
                for (const name in DATA.meta) {
                  const value = DATA.meta[name];
                  const text = typeof value === 'string' ? value : JSON.stringify(value);
                  extra += '<div class="kv"><span>' + escapeHtml(name) + '</span><b>' +
                      escapeHtml(clip(text || '', 260)) + '</b></div>';
                }
              }
              if (extra) {
                document.getElementById('hud').innerHTML += extra;
              }
              const ent = DATA.entities || [];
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

            window.addEventListener('resize', draw);
            updateStick();
            draw();
            </script>
            </body>
            </html>
            """;
}
