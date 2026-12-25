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
    private static final String BOOT_JS = "function decode(s){\n" +
            "let b=new Uint8Array(s.length),a=0,k=0,n=0\n" +
            "function add(v,h=7){\n" +
            "a=(a<<h)+v;k+=h\n" +
            "while(k>=8){k-=8;b[n++]=a>>k;a&=(1<<k)-1}\n" +
            "}\n" +
            "for(let i=0;i<s.length;i++){\n" +
            "let v=s.charCodeAt(i)\n" +
            "if(v>=128){v-=128;add([0,13,60][v>>9]);add(v&511,9);continue}\n" +
            "add(v)\n" +
            "}\n" +
            "let d=new DataView(b.buffer),out=new Uint8Array(d.getUint32(0,true)),lc=8-b[4],mask=(1<<b[5])-1,\n" +
            "r=4294967295,c=d.getUint32(7),p=11,P=new Uint16Array(8000).fill(1024)\n" +
            "function norm(){\n" +
            "if(r<16777216){r*=256;c=c*256+b[p++]}\n" +
            "}\n" +
            "function bit(i){\n" +
            "let q=P[i],v=(r>>>11)*q\n" +
            "if(c<v){P[i]+=2048-q>>5;r=v;norm();return 0}\n" +
            "c-=v;r-=v;P[i]-=q>>5;norm();return 1\n" +
            "}\n" +
            "function tree(i,l){\n" +
            "let x=1\n" +
            "while(x<1<<l)x=x*2+bit(i+x)\n" +
            "return x-(1<<l)\n" +
            "}\n" +
            "function rev(i,l){\n" +
            "let v=0,x=1\n" +
            "for(let j=0;j<l;j++){let t=bit(i+x);x=x*2+t;v|=t<<j}\n" +
            "return v\n" +
            "}\n" +
            "function length(i,m){\n" +
            "return !bit(i)?2+tree(i+2+m*8,3):!bit(i+1)?10+tree(i+34+m*8,3):18+tree(i+66,8)\n" +
            "}\n" +
            "let j=0,t=0,D=1,E=1,F=1,G=1\n" +
            "while(j<out.length){\n" +
            "let m=j&mask,L=1\n" +
            "if(!bit(t*4+m)){\n" +
            "let h=1174+(out[j-1]>>lc)*768,x=1\n" +
            "if(t>=7){\n" +
            "let v=out[j-D]\n" +
            "while(x<256){\n" +
            "let y=v>>7&1;v<<=1\n" +
            "let z=bit(h+256+y*256+x);x=x*2+z\n" +
            "if(y!=z)break\n" +
            "}\n" +
            "}\n" +
            "while(x<256)x=x*2+bit(h+x)\n" +
            "out[j++]=x;t=t<4?0:t<10?t-3:t-6\n" +
            "continue\n" +
            "}\n" +
            "if(bit(48+t)){\n" +
            "if(!bit(60+t)){\n" +
            "if(!bit(96+t*4+m)){t=t<7?9:11;out[j]=out[j-D];j++;continue}\n" +
            "}else{\n" +
            "let v\n" +
            "if(!bit(72+t))v=E\n" +
            "else{if(!bit(84+t))v=F;else{v=G;G=F}F=E}\n" +
            "E=D;D=v\n" +
            "}\n" +
            "L=length(466,m);t=t<7?8:11\n" +
            "}else{\n" +
            "G=F;F=E;E=D\n" +
            "L=length(144,m);t=t<7?7:10\n" +
            "let u=tree(788+Math.min(L-2,3)*64,6);D=u\n" +
            "if(u>=4){\n" +
            "let l=(u>>1)-1;D=(2+(u&1))<<l\n" +
            "if(u<14)D+=rev(1044+D-u-1,l)\n" +
            "else{\n" +
            "for(let i=l-1;i>=4;i--){r>>>=1;if(c>=r){c-=r;D+=1<<i}norm()}\n" +
            "D+=rev(1158,4)\n" +
            "}\n" +
            "}\n" +
            "D++\n" +
            "}\n" +
            "if(D<1||D>j||j+L>out.length)throw Error('Invalid LZMA')\n" +
            "while(L--){out[j]=out[j-D];j++}\n" +
            "}\n" +
            "return out\n" +
            "}\n" +
            "{let [css,js]=new TextDecoder().decode(decode(document.getElementById('code').textContent)).split('\\\\0');\n" +
            "document.querySelector('style').textContent=css;\n" +
            "let el=document.createElement('script');el.textContent=js;document.body.appendChild(el)}\n";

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
        Files.write(html, htmlText.getBytes(StandardCharsets.UTF_8));
        if (jsonFile != null) {
            // 单独落盘的 JSON 仍保留可读的 data URL 图集，方便调试
            String atlas = dataUrl(result.atlas);
            result.json.addProperty("atlasImage", atlas);
            result.json.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
            String pretty = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create()
                    .toJson(result.json);
            Files.write(jsonFile, pretty.getBytes(StandardCharsets.UTF_8));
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
        Files.write(file, html.getBytes(StandardCharsets.UTF_8));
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

    private static final String INDEX_TEMPLATE = "<!DOCTYPE html>\n" +
            "<html lang=\"zh-CN\">\n" +
            "<head>\n" +
            "<meta charset=\"utf-8\">\n" +
            "<title>__NS__ · __LABEL__预览</title>\n" +
            "<style>\n" +
            "  body { margin: 0; background: #14181d; color: #dfe6ee;\n" +
            "         font-family: \"Microsoft YaHei\", system-ui, sans-serif; padding: 32px; }\n" +
            "  h1 { font-size: 20px; font-weight: 600; margin: 0 0 6px; }\n" +
            "  p.hint { color: #78828d; font-size: 13px; margin: 0 0 22px; }\n" +
            "  .grid { display: grid; gap: 10px;\n" +
            "          grid-template-columns: repeat(auto-fill, minmax(220px, 1fr)); }\n" +
            "  .card { display: flex; flex-direction: column; gap: 4px; padding: 12px 14px;\n" +
            "          border: 1px solid #2a323b; border-radius: 8px; background: #1b2128;\n" +
            "          color: inherit; text-decoration: none; }\n" +
            "  .card:hover { border-color: #4a90d9; background: #212a33; }\n" +
            "  .card b { font-size: 14px; font-weight: 600; }\n" +
            "  .card span { font-size: 12px; color: #78828d; }\n" +
            "</style>\n" +
            "</head>\n" +
            "<body>\n" +
            "<h1>__NS__ · __LABEL__预览</h1>\n" +
            "<p class=\"hint\">共 __COUNT__ 个__LABEL__，点击进入可旋转的 3D 预览。</p>\n" +
            "<div class=\"grid\">\n" +
            "__ROWS__\n" +
            "</div>\n" +
            "</body>\n" +
            "</html>\n";

    private static final String TEMPLATE = "<!DOCTYPE html>\n" +
            "<html lang=\"zh-CN\">\n" +
            "<head>\n" +
            "<meta charset=\"utf-8\">\n" +
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no, viewport-fit=cover\">\n" +
            "<title>结构预览</title>\n" +
            "<style>\n" +
            "  html, body { margin: 0; width: 100%; height: 100%; overflow: hidden; background: #14181d;\n" +
            "               color: #dfe6ee; font-family: \"Microsoft YaHei\", system-ui, sans-serif;\n" +
            "               -webkit-user-select: none; user-select: none; overscroll-behavior: none;\n" +
            "               -webkit-text-size-adjust: 100%; }\n" +
            "  @supports (height: 100dvh) { body { height: 100dvh; } }\n" +
            "  #view { display: block; width: 100%; height: 100%; touch-action: none;\n" +
            "          -webkit-touch-callout: none; }\n" +
            "  #hud { position: fixed; left: 16px; top: 16px; padding: 12px 14px; max-width: 380px;\n" +
            "         max-height: calc(100% - 120px); overflow: auto;\n" +
            "         background: rgba(20, 24, 29, .86); border: 1px solid #2a323b; border-radius: 8px;\n" +
            "         font-size: 13px; line-height: 1.6; }\n" +
            "  #hud b { font-size: 15px; color: #8ec2ff; }\n" +
            "  #hud .meta { color: #78828d; font-size: 12px; }\n" +
            "  #hud .chips { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 8px; }\n" +
            "  #hud .chip { display: inline-flex; align-items: center; gap: 4px;\n" +
            "               font-size: 11px; color: #9fb0c0; }\n" +
            "  #hud .chip i { width: 12px; height: 12px; border-radius: 2px;\n" +
            "                 border: 1px solid #3a4450; }\n" +
            "  #hud .kv { display: flex; gap: 8px; font-size: 11px; margin-top: 4px;\n" +
            "             color: #9fb0c0; }\n" +
            "  #hud .kv span { flex: 0 0 auto; color: #78828d; }\n" +
            "  #hud .kv b { font-weight: 400; font-size: 11px; color: #c3cfdb;\n" +
            "               word-break: break-all; }\n" +
            "  #hud hr { border: 0; border-top: 1px solid #2a323b; margin: 8px 0; }\n" +
            "  #panel { position: fixed; right: 16px; top: 16px; width: 320px; max-height: calc(100% - 32px);\n" +
            "           overflow: auto; padding: 12px 14px; background: rgba(20, 24, 29, .9);\n" +
            "           border: 1px solid #2a323b; border-radius: 8px; font-size: 12px;\n" +
            "           line-height: 1.6; display: none; }\n" +
            "  #panel h2 { font-size: 13px; margin: 0 0 6px; color: #8ec2ff; }\n" +
            "  #panel pre { margin: 0; white-space: pre-wrap; word-break: break-all;\n" +
            "               color: #9fb0c0; font-family: Consolas, monospace; font-size: 11px; }\n" +
            "  #bar { position: fixed; left: 50%; bottom: 20px; transform: translateX(-50%);\n" +
            "         display: flex; gap: 12px; align-items: center; padding: 8px 16px;\n" +
            "         background: rgba(20, 24, 29, .9); border: 1px solid #2a323b;\n" +
            "         border-radius: 24px; font-size: 12px; }\n" +
            "  #bar input[type=range] { width: 220px; }\n" +
            "  #bar label { color: #9fb0c0; }\n" +
            "  #bar button { background: #232c36; color: #dfe6ee; border: 1px solid #3a4450;\n" +
            "                border-radius: 12px; padding: 3px 10px; font-size: 12px;\n" +
            "                font-family: inherit; cursor: pointer; }\n" +
            "  #bar button:hover { border-color: #4a90d9; color: #8ec2ff; }\n" +
            "  #ent { position: fixed; right: 16px; bottom: 20px; max-width: 300px; padding: 8px 12px;\n" +
            "         background: rgba(20, 24, 29, .9); border: 1px solid #2a323b; border-radius: 8px;\n" +
            "         font-size: 11px; color: #9fb0c0; line-height: 1.6; display: none; }\n" +
            "  #ent summary { cursor: pointer; color: #8ec2ff; font-weight: 600;\n" +
            "                 list-style: none; outline: none; }\n" +
            "  #ent summary::-webkit-details-marker { display: none; }\n" +
            "  #ent summary::after { content: ' ▸'; color: #78828d; }\n" +
            "  #ent[open] summary::after { content: ' ▾'; }\n" +
            "  #ent #entList { margin-top: 4px; max-height: 150px; overflow: auto; }\n" +
            "  #stick { position: fixed; left: 20px; bottom: calc(24px + env(safe-area-inset-bottom));\n" +
            "           width: 112px; height: 112px; border-radius: 50%; display: none;\n" +
            "           background: rgba(20, 24, 29, .5); border: 2px solid rgba(142, 194, 255, .35);\n" +
            "           touch-action: none; z-index: 2; }\n" +
            "  #knob { position: absolute; left: 50%; top: 50%; width: 46px; height: 46px;\n" +
            "          margin: -23px 0 0 -23px; border-radius: 50%; pointer-events: none;\n" +
            "          background: rgba(142, 194, 255, .55);\n" +
            "          border: 2px solid rgba(223, 230, 238, .75); }\n" +
            "  @media (max-width: 720px), (max-height: 520px) {\n" +
            "    #hud { left: 8px; top: 8px; padding: 8px 10px; max-width: calc(100% - 16px);\n" +
            "           max-height: 34%; font-size: 12px; }\n" +
            "    #hud b { font-size: 13px; }\n" +
            "    #panel { left: 8px; right: 8px; top: auto; width: auto; padding: 10px 12px;\n" +
            "             bottom: calc(108px + env(safe-area-inset-bottom)); max-height: 40%; }\n" +
            "    #ent { left: auto; right: 8px; bottom: calc(108px + env(safe-area-inset-bottom));\n" +
            "           max-width: 58%; max-height: 34%; overflow: auto; }\n" +
            "    #ent #entList { max-height: 20vh; }\n" +
            "    #bar { left: 8px; right: 8px; bottom: calc(10px + env(safe-area-inset-bottom));\n" +
            "           transform: none; flex-wrap: wrap; justify-content: center; gap: 6px 10px;\n" +
            "           padding: 8px 10px; border-radius: 16px; max-height: 38%; overflow: auto; }\n" +
            "    #bar input[type=range] { width: min(36vw, 170px); min-height: 28px; }\n" +
            "    #bar button { min-height: 34px; padding: 6px 12px; font-size: 13px;\n" +
            "                  border-radius: 17px; }\n" +
            "    #stick { left: 12px; bottom: calc(108px + env(safe-area-inset-bottom)); }\n" +
            "    #hud, #panel, #ent { touch-action: auto; -webkit-overflow-scrolling: touch; }\n" +
            "  }\n" +
            "  @media (orientation: landscape) and (max-height: 520px) {\n" +
            "    #hud { max-width: 42%; max-height: 34%; font-size: 11px; line-height: 1.45;\n" +
            "           padding: 6px 9px; }\n" +
            "    #hud b { font-size: 12px; }\n" +
            "    #bar { left: auto; right: 8px; bottom: calc(8px + env(safe-area-inset-bottom));\n" +
            "           transform: none; flex-wrap: nowrap; max-width: calc(100% - 132px);\n" +
            "           overflow-x: auto; padding: 6px 10px; gap: 6px 8px; border-radius: 14px; }\n" +
            "    #bar input[type=range] { width: min(22vw, 120px); }\n" +
            "    #bar button { min-height: 32px; padding: 5px 10px; font-size: 12px; }\n" +
            "    #panel { left: auto; right: 8px; top: 8px; bottom: auto;\n" +
            "             width: min(300px, 42%); max-height: 42%; }\n" +
            "    #ent { left: auto; right: 8px; top: auto;\n" +
            "           bottom: calc(58px + env(safe-area-inset-bottom));\n" +
            "           max-width: 44%; max-height: 32%; }\n" +
            "    #stick { left: 12px; bottom: calc(12px + env(safe-area-inset-bottom));\n" +
            "             width: 100px; height: 100px; }\n" +
            "    #knob { width: 42px; height: 42px; margin: -21px 0 0 -21px; }\n" +
            "  }\n" +
            "</style>\n" +
            "</head>\n" +
            "<body>\n" +
            "<canvas id=\"view\"></canvas>\n" +
            "<div id=\"hud\"></div>\n" +
            "<div id=\"panel\"><h2>方块</h2><pre id=\"panelBody\"></pre></div>\n" +
            "<details id=\"ent\"><summary id=\"entHead\"></summary><div id=\"entList\"></div></details>\n" +
            "<div id=\"bar\">\n" +
            "  <button id=\"mode\">轨道视角</button>\n" +
            "  <button id=\"xray\" title=\"所有方块半透明显示，方便看穿建筑（不影响相机移动）\">透视：关</button>\n" +
            "  <button id=\"noclip\" title=\"自由视角下相机可以穿过方块飞行（不改变方块透明度）\">穿墙：关</button>\n" +
            "  <button id=\"showEnt\" title=\"显示或隐藏结构内的生物实体模型\">生物：关</button>\n" +
            "  <span id=\"speedLabel\" style=\"color:#9fb0c0; display:none\"></span>\n" +
            "  <label>层剖切</label>\n" +
            "  <input id=\"cut\" type=\"range\" min=\"0\" max=\"100\" value=\"100\">\n" +
            "  <label id=\"cutLabel\">全部</label>\n" +
            "  <span id=\"stat\" style=\"color:#78828d\"></span>\n" +
            "</div>\n" +
            "<div id=\"stick\"><div id=\"knob\"></div></div>\n" +
            "<script>\n" +
            "function restore(r){\n" +
            " let dv=new DataView(r.buffer),p=7,end=p+dv.getUint32(3,true)\n" +
            " let meta=JSON.parse(new TextDecoder().decode(r.subarray(p,end)))\n" +
            " p=end\n" +
            " let qv=Array.from({length:meta.qvals},()=>{let v=dv.getFloat32(p,true);p+=4;return v})\n" +
            " function u(){let a=dv.getUint16(p,true);p+=2;return a}\n" +
            " function read(){\n" +
            "  let a=0,b=0,c\n" +
            "  do{c=r[p++];a|=(c&127)<<b;b+=7}while(c&128)\n" +
            "  return a\n" +
            " }\n" +
            " let states=meta.states.map(s=>{\n" +
            "  let q=Array.from({length:s.n},()=>qv[u()])\n" +
            "  return {id:s.id,translucent:!!s.t,q,...s.r}\n" +
            " })\n" +
            " let keys=['extra','extraAlpha','entityExtra','entityAlpha'],prev=[0,0,0]\n" +
            " for(let key of keys)if(key in meta)meta[key]=new Array(meta[key])\n" +
            " for(let pass=0;pass<(r[2]?1:4);pass++){\n" +
            "  for(let key of keys){\n" +
            "   let a=meta[key]\n" +
            "   if(!a)continue\n" +
            "   for(let i=0;i<a.length;i++){\n" +
            "    let k=i%23,j=k<20&&k%5<3?k%5:3\n" +
            "    if(!r[2]&&j!==pass)continue\n" +
            "    let v=read()\n" +
            "    a[i]=(j===3?v:prev[j]+=(v>>>1)^-(v&1))/10000\n" +
            "   }\n" +
            "  }\n" +
            " }\n" +
            " let N=meta.blockCount,blocks=new Array(N),w=meta.size[0],depth=meta.size[2],pos=-1\n" +
            " function set(b,v){\n" +
            "  if(v>=states.length){b.push(1);v-=states.length}\n" +
            "  b[3]=v\n" +
            " }\n" +
            " if(r[1]>=2){\n" +
            "  let h=meta.size[1],s=w*depth,grid=new Uint16Array(s*h)\n" +
            "  let i=(r[1]>>1)-1,dense=r[1]&1,gap=p+4\n" +
            "  if(!dense)p=gap+4*dv.getUint32(p,true)\n" +
            "  let [a,b,c,A,B]=[[1,w,s,w,depth],[w,1,s,depth,w],[1,s,w,w,h],[w,s,1,depth,h],[s,1,w,h,w],[s,w,1,h,depth]][i]\n" +
            "  let j=0\n" +
            "  while(dense?pos+1<grid.length:j<N){\n" +
            "   pos++\n" +
            "   let v=r[p++]\n" +
            "   if(!v){\n" +
            "    if(!dense){pos+=dv.getUint32(gap,true)-1;gap+=4}\n" +
            "    continue\n" +
            "   }\n" +
            "   if(v>=128)v=(v-128)*256+r[p++]\n" +
            "   let q=Math.floor(pos/A)\n" +
            "   grid[pos%A*a+q%B*b+Math.floor(q/B)*c]=v\n" +
            "   j++\n" +
            "  }\n" +
            "  j=0\n" +
            "  for(let i=0;i<grid.length;i++)if(grid[i]){\n" +
            "   let b=blocks[j++]=[i%w,Math.floor(i/s),Math.floor(i/w)%depth,0]\n" +
            "   set(b,grid[i]-1)\n" +
            "  }\n" +
            " }else\n" +
            " for(let i=0;i<N;i++){\n" +
            "  let v=read()\n" +
            "  if(r[1]){\n" +
            "   while(v<2){pos+=v?1:read()+3;v=read()}\n" +
            "   pos++\n" +
            "  }else pos+=v+1\n" +
            "  let b=blocks[i]=[pos%w,Math.floor(pos/(w*depth)),Math.floor(pos/w)%depth,0]\n" +
            "  if(r[1])set(b,v-2)\n" +
            " }\n" +
            " if(!r[1])for(let b of blocks)set(b,read())\n" +
            " let n=u(),W=meta.atlas.w,H=meta.atlas.h,tiles=Array.from({length:W*H/256},u)\n" +
            " let pixels=new Uint8Array(W*H*4),src=r.subarray(p)\n" +
            " if(r[0]){\n" +
            "  let pal=new Uint32Array(256),tex=new Uint32Array(n*256),idx=p\n" +
            "  p+=tex.length\n" +
            "  for(let i=0;i<tex.length;i++){\n" +
            "   let x=r[idx++]\n" +
            "   if(i%256===0)var count=0\n" +
            "   if(x===count){pal[count++]=dv.getUint32(p,true);p+=4}\n" +
            "   tex[i]=pal[x]\n" +
            "  }\n" +
            "  src=new Uint8Array(tex.buffer)\n" +
            " }\n" +
            " for(let i=0;i<tiles.length;i++){\n" +
            "  let offset=tiles[i]*1024,dst=(i*16%W+Math.floor(i*16/W)*W*16)*4\n" +
            "  for(let j=0;j<16;j++,offset+=64,dst+=4*W)pixels.set(src.subarray(offset,offset+64),dst)\n" +
            " }\n" +
            " let out={}\n" +
            " for(let k in meta)if(!['states','qvals','blockCount','hasFifth','atlasBytes','qB','atlasRaw'].includes(k))out[k]=meta[k]\n" +
            " return {...out,states,blocks,atlasImage:pixels}\n" +
            "}\n" +
            "const DATA = restore(decode(document.getElementById(\"blob\").textContent));\n" +
            "const ATLAS_URL = DATA.atlasImage;\n" +
            "\n" +
            "const canvas = document.getElementById('view');\n" +
            "const gl = canvas.getContext('webgl2', {antialias: true, alpha: false});\n" +
            "if (!gl) {\n" +
            "  document.body.innerHTML = '<p style=\"padding:32px;line-height:1.8\">当前浏览器不支持 WebGL2，请在系统浏览器（Chrome / Edge / Safari）中打开本文件。</p>';\n" +
            "}\n" +
            "const size = DATA.size;\n" +
            "const maxDim = Math.max(size[0], size[1], size[2]);\n" +
            "const center = [size[0] / 2, size[1] / 2, size[2] / 2];\n" +
            "// 触屏设备隐藏依赖鼠标锁定和键盘的自由视角相关按钮\n" +
            "const isTouch = !!(window.matchMedia && matchMedia('(hover: none) and (pointer: coarse)').matches);\n" +
            "\n" +
            "let instances = DATA.states.map(() => []);\n" +
            "for (const b of DATA.blocks) {\n" +
            "  // b[4] = 1：这个格子的几何已经单独录制在 extra 里，别再铺一遍状态模型\n" +
            "  if (b[4]) continue;\n" +
            "  instances[b[3]].push(b[0], b[1], b[2]);\n" +
            "}\n" +
            "// 体素索引：用于点击拾取\n" +
            "const grid = new Int32Array(size[0] * size[1] * size[2]).fill(-1);\n" +
            "for (const b of DATA.blocks) {\n" +
            "  grid[(b[1] * size[2] + b[2]) * size[0] + b[0]] = b[3];\n" +
            "}\n" +
            "\n" +
            "const VS = `#version 300 es\n" +
            "in vec3 aPos; in vec2 aUV; in vec3 aCol; in vec3 aOff;\n" +
            "uniform mat4 uVP; uniform float uBlockMode;\n" +
            "out vec2 vUV; out vec3 vCol; out float vY; out float vLayer;\n" +
            "void main() {\n" +
            "  vec3 p = aPos + aOff;\n" +
            "  vY = p.y; vUV = aUV; vCol = aCol;\n" +
            "  vLayer = uBlockMode > 0.5 ? aOff.y : -1.0;\n" +
            "  gl_Position = uVP * vec4(p, 1.0);\n" +
            "}`;\n" +
            "\n" +
            "const FS = `#version 300 es\n" +
            "precision highp float;\n" +
            "in vec2 vUV; in vec3 vCol; in float vY; in float vLayer;\n" +
            "uniform sampler2D uTex; uniform float uCut; uniform float uCutLayer; uniform float uAlpha;\n" +
            "out vec4 fragColor;\n" +
            "void main() {\n" +
            "  if (vLayer >= 0.0) {\n" +
            "    if (vLayer >= uCutLayer - 0.001) discard;\n" +
            "  } else if (vY > uCut + 0.001) discard;\n" +
            "  vec4 c = texture(uTex, vUV);\n" +
            "  if (c.a < 0.05) discard;\n" +
            "  fragColor = vec4(c.rgb * vCol, c.a * uAlpha);\n" +
            "}`;\n" +
            "\n" +
            "function compile(type, src) {\n" +
            "  const s = gl.createShader(type);\n" +
            "  gl.shaderSource(s, src);\n" +
            "  gl.compileShader(s);\n" +
            "  if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) {\n" +
            "    throw new Error(gl.getShaderInfoLog(s));\n" +
            "  }\n" +
            "  return s;\n" +
            "}\n" +
            "const program = gl.createProgram();\n" +
            "gl.attachShader(program, compile(gl.VERTEX_SHADER, VS));\n" +
            "gl.attachShader(program, compile(gl.FRAGMENT_SHADER, FS));\n" +
            "gl.linkProgram(program);\n" +
            "gl.useProgram(program);\n" +
            "const loc = {\n" +
            "  pos: gl.getAttribLocation(program, 'aPos'),\n" +
            "  uv: gl.getAttribLocation(program, 'aUV'),\n" +
            "  col: gl.getAttribLocation(program, 'aCol'),\n" +
            "  off: gl.getAttribLocation(program, 'aOff'),\n" +
            "  blockMode: gl.getUniformLocation(program, 'uBlockMode'),\n" +
            "  cutLayer: gl.getUniformLocation(program, 'uCutLayer'),\n" +
            "  vp: gl.getUniformLocation(program, 'uVP'),\n" +
            "  tex: gl.getUniformLocation(program, 'uTex'),\n" +
            "  cut: gl.getUniformLocation(program, 'uCut'),\n" +
            "  alpha: gl.getUniformLocation(program, 'uAlpha')\n" +
            "};\n" +
            "\n" +
            "// 每个状态一套几何 + 一份实例坐标\n" +
            "function makeMesh(q, offsets) {\n" +
            "  const n = q.length / 23;\n" +
            "  const pos = new Float32Array(n * 12);\n" +
            "  const uv = new Float32Array(n * 8);\n" +
            "  const col = new Float32Array(n * 12);\n" +
            "  for (let k = 0; k < n; k++) {\n" +
            "    const base = k * 23;\n" +
            "    for (let v = 0; v < 4; v++) {\n" +
            "      pos[k * 12 + v * 3] = q[base + v * 5];\n" +
            "      pos[k * 12 + v * 3 + 1] = q[base + v * 5 + 1];\n" +
            "      pos[k * 12 + v * 3 + 2] = q[base + v * 5 + 2];\n" +
            "      uv[k * 8 + v * 2] = q[base + v * 5 + 3];\n" +
            "      uv[k * 8 + v * 2 + 1] = q[base + v * 5 + 4];\n" +
            "      col[k * 12 + v * 3] = q[base + 20];\n" +
            "      col[k * 12 + v * 3 + 1] = q[base + 21];\n" +
            "      col[k * 12 + v * 3 + 2] = q[base + 22];\n" +
            "    }\n" +
            "  }\n" +
            "  const index = new Uint32Array(n * 6);\n" +
            "  for (let k = 0; k < n; k++) {\n" +
            "    index[k * 6] = k * 4;\n" +
            "    index[k * 6 + 1] = k * 4 + 1;\n" +
            "    index[k * 6 + 2] = k * 4 + 2;\n" +
            "    index[k * 6 + 3] = k * 4;\n" +
            "    index[k * 6 + 4] = k * 4 + 2;\n" +
            "    index[k * 6 + 5] = k * 4 + 3;\n" +
            "  }\n" +
            "  const mesh = {count: n * 6, vao: gl.createVertexArray(), offsets: offsets.length / 3};\n" +
            "  gl.bindVertexArray(mesh.vao);\n" +
            "  bindAttr(loc.pos, pos, 3);\n" +
            "  bindAttr(loc.uv, uv, 2);\n" +
            "  bindAttr(loc.col, col, 3);\n" +
            "  const indexBuf = gl.createBuffer();\n" +
            "  gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, indexBuf);\n" +
            "  gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, index, gl.STATIC_DRAW);\n" +
            "  const offBuf = gl.createBuffer();\n" +
            "  gl.bindBuffer(gl.ARRAY_BUFFER, offBuf);\n" +
            "  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(offsets), gl.STATIC_DRAW);\n" +
            "  gl.enableVertexAttribArray(loc.off);\n" +
            "  gl.vertexAttribPointer(loc.off, 3, gl.FLOAT, false, 0, 0);\n" +
            "  gl.vertexAttribDivisor(loc.off, 1);\n" +
            "  gl.bindVertexArray(null);\n" +
            "  return mesh;\n" +
            "}\n" +
            "\n" +
            "const meshes = [];\n" +
            "for (let i = 0; i < DATA.states.length; i++) {\n" +
            "  const st = DATA.states[i];\n" +
            "  const mesh = makeMesh(st.q, instances[i]);\n" +
            "  mesh.translucent = false;\n" +
            "  meshes.push(mesh);\n" +
            "  if (st.qAlpha && st.qAlpha.length) {\n" +
            "    const alphaMesh = makeMesh(st.qAlpha, instances[i]);\n" +
            "    alphaMesh.translucent = true;\n" +
            "    meshes.push(alphaMesh);\n" +
            "  }\n" +
            "}\n" +
            "// 方块实体单独录到的几何：坐标已是结构绝对坐标，一份实例固定在原点\n" +
            "const extraMeshes = [];\n" +
            "for (const group of [[DATA.extra, false], [DATA.extraAlpha, true]]) {\n" +
            "  if (!group[0] || !group[0].length) continue;\n" +
            "  const mesh = makeMesh(group[0], [0, 0, 0]);\n" +
            "  mesh.translucent = group[1];\n" +
            "  extraMeshes.push(mesh);\n" +
            "}\n" +
            "// 生物实体单独一份网格，默认不显示，由工具栏开关控制\n" +
            "const entityMeshes = [];\n" +
            "for (const group of [[DATA.entityExtra, false], [DATA.entityAlpha, true]]) {\n" +
            "  if (!group[0] || !group[0].length) continue;\n" +
            "  const mesh = makeMesh(group[0], [0, 0, 0]);\n" +
            "  mesh.translucent = group[1];\n" +
            "  entityMeshes.push(mesh);\n" +
            "}\n" +
            "\n" +
            "function bindAttr(location, data, size) {\n" +
            "  const buf = gl.createBuffer();\n" +
            "  gl.bindBuffer(gl.ARRAY_BUFFER, buf);\n" +
            "  gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW);\n" +
            "  gl.enableVertexAttribArray(location);\n" +
            "  gl.vertexAttribPointer(location, size, gl.FLOAT, false, 0, 0);\n" +
            "}\n" +
            "\n" +
            "// 图集\n" +
            "const texture = gl.createTexture();\n" +
            "gl.bindTexture(gl.TEXTURE_2D, texture);\n" +
            "gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);\n" +
            "gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);\n" +
            "gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);\n" +
            "gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);\n" +
            "const img = {complete: true, width: DATA.atlas.w};\n" +
            "img.onload = () => {\n" +
            "  gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);\n" +
            "  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, DATA.atlas.w, DATA.atlas.h, 0,\n" +
            "                gl.RGBA, gl.UNSIGNED_BYTE, ATLAS_URL);\n" +
            "  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);\n" +
            "  draw();\n" +
            "};\n" +
            "Promise.resolve().then(img.onload);\n" +
            "\n" +
            "// ===== 相机 =====\n" +
            "// 竖屏时水平视野更窄，初始距离相应拉远，保证整个结构能完整入画\n" +
            "const initAspect = (canvas.clientWidth || window.innerWidth || 1)\n" +
            "    / (canvas.clientHeight || window.innerHeight || 1);\n" +
            "let yaw = -0.7, pitch = 0.6, dist = maxDim * Math.max(1.9, 1.25 / initAspect);\n" +
            "const target = center.slice();\n" +
            "\n" +
            "// 自由视角：眼睛坐标 + 朝向角，与轨道相机来回切换\n" +
            "let mode = 'orbit';\n" +
            "const eye = [0, 0, 0];\n" +
            "let fy = 0, fp = 0;\n" +
            "let locked = false;\n" +
            "let rafId = 0;\n" +
            "let lastT = 0;\n" +
            "const keys = new Set();\n" +
            "// 自由视角飞行速度倍率，滚轮调节\n" +
            "let flySpeed = 1.0;\n" +
            "// 移动端自由视角虚拟摇杆\n" +
            "let joyId = null, joyActive = false, joyX = 0, joyY = 0;\n" +
            "\n" +
            "function mat4() { return new Float32Array(16); }\n" +
            "function perspective(out, fovy, aspect, near, far) {\n" +
            "  const f = 1 / Math.tan(fovy / 2), nf = 1 / (near - far);\n" +
            "  out.fill(0);\n" +
            "  out[0] = f / aspect; out[5] = f; out[10] = (far + near) * nf;\n" +
            "  out[11] = -1; out[14] = 2 * far * near * nf;\n" +
            "  return out;\n" +
            "}\n" +
            "function lookAt(out, eye, at, up) {\n" +
            "  let zx = eye[0] - at[0], zy = eye[1] - at[1], zz = eye[2] - at[2];\n" +
            "  let len = Math.hypot(zx, zy, zz) || 1;\n" +
            "  zx /= len; zy /= len; zz /= len;\n" +
            "  let xx = up[1] * zz - up[2] * zy, xy = up[2] * zx - up[0] * zz, xz = up[0] * zy - up[1] * zx;\n" +
            "  len = Math.hypot(xx, xy, xz) || 1;\n" +
            "  xx /= len; xy /= len; xz /= len;\n" +
            "  const yx = zy * xz - zz * xy, yy = zz * xx - zx * xz, yz = zx * xy - zy * xx;\n" +
            "  out[0] = xx; out[1] = yx; out[2] = zx; out[3] = 0;\n" +
            "  out[4] = xy; out[5] = yy; out[6] = zy; out[7] = 0;\n" +
            "  out[8] = xz; out[9] = yz; out[10] = zz; out[11] = 0;\n" +
            "  out[12] = -(xx * eye[0] + xy * eye[1] + xz * eye[2]);\n" +
            "  out[13] = -(yx * eye[0] + yy * eye[1] + yz * eye[2]);\n" +
            "  out[14] = -(zx * eye[0] + zy * eye[1] + zz * eye[2]);\n" +
            "  out[15] = 1;\n" +
            "  return out;\n" +
            "}\n" +
            "function multiply(out, a, b) {\n" +
            "  for (let i = 0; i < 4; i++) {\n" +
            "    for (let j = 0; j < 4; j++) {\n" +
            "      out[i * 4 + j] = a[j] * b[i * 4] + a[4 + j] * b[i * 4 + 1]\n" +
            "          + a[8 + j] * b[i * 4 + 2] + a[12 + j] * b[i * 4 + 3];\n" +
            "    }\n" +
            "  }\n" +
            "  return out;\n" +
            "}\n" +
            "\n" +
            "function orbitEye() {\n" +
            "  const cp = Math.cos(pitch), sp = Math.sin(pitch);\n" +
            "  return [\n" +
            "    target[0] + dist * cp * Math.sin(yaw),\n" +
            "    target[1] + dist * sp,\n" +
            "    target[2] + dist * cp * Math.cos(yaw)\n" +
            "  ];\n" +
            "}\n" +
            "\n" +
            "function viewDir() {\n" +
            "  const cp = Math.cos(fp), sp = Math.sin(fp);\n" +
            "  return [-cp * Math.sin(fy), sp, -cp * Math.cos(fy)];\n" +
            "}\n" +
            "\n" +
            "// 轨道模式下眼睛绕着 target 转；自由模式下眼睛自己走，只能靠视线方向取景\n" +
            "function camera() {\n" +
            "  if (mode === 'free') {\n" +
            "    const d = viewDir();\n" +
            "    return {eye: eye, at: [eye[0] + d[0], eye[1] + d[1], eye[2] + d[2]]};\n" +
            "  }\n" +
            "  return {eye: orbitEye(), at: target};\n" +
            "}\n" +
            "\n" +
            "function setMode(next) {\n" +
            "  if (next === mode) return;\n" +
            "  if (next === 'free') {\n" +
            "    const e = orbitEye();\n" +
            "    eye[0] = e[0]; eye[1] = e[1]; eye[2] = e[2];\n" +
            "    let dx = target[0] - e[0], dy = target[1] - e[1], dz = target[2] - e[2];\n" +
            "    const len = Math.hypot(dx, dy, dz) || 1;\n" +
            "    dx /= len; dy /= len; dz /= len;\n" +
            "    fp = Math.asin(Math.max(-1, Math.min(1, dy)));\n" +
            "    fy = Math.atan2(-dx, -dz);\n" +
            "    mode = 'free';\n" +
            "    modeBtn.textContent = isTouch ? '自由视角' : '自由视角 · Esc 退出';\n" +
            "    modeBtn.title = isTouch ? '拖动屏幕环视，左下摇杆移动' : 'WASD 移动，空格/Shift 升降，鼠标环视，滚轮调速，Esc 回到轨道视角';\n" +
            "    speedLabel.style.display = isTouch ? 'none' : 'inline';\n" +
            "    updateSpeedLabel();\n" +
            "  } else {\n" +
            "    mode = 'orbit';\n" +
            "    keys.clear();\n" +
            "    if (document.pointerLockElement) document.exitPointerLock();\n" +
            "    modeBtn.textContent = '轨道视角';\n" +
            "    modeBtn.title = '点击切换自由飞行视角';\n" +
            "    speedLabel.style.display = 'none';\n" +
            "  }\n" +
            "  updateStick();\n" +
            "  draw();\n" +
            "}\n" +
            "\n" +
            "function moveFree(dt) {\n" +
            "  let speed = maxDim * 0.55 * flySpeed * dt;\n" +
            "  if (keys.has('ControlLeft') || keys.has('ControlRight')) speed *= 3;\n" +
            "  const d = viewDir();\n" +
            "  const rx = Math.cos(fy), rz = -Math.sin(fy);\n" +
            "  let mx = 0, my = 0, mz = 0;\n" +
            "  if (keys.has('KeyW') || keys.has('ArrowUp')) { mx += d[0]; my += d[1]; mz += d[2]; }\n" +
            "  if (keys.has('KeyS') || keys.has('ArrowDown')) { mx -= d[0]; my -= d[1]; mz -= d[2]; }\n" +
            "  if (keys.has('KeyD') || keys.has('ArrowRight')) { mx += rx; mz += rz; }\n" +
            "  if (keys.has('KeyA') || keys.has('ArrowLeft')) { mx -= rx; mz -= rz; }\n" +
            "  if (keys.has('Space')) my += 1;\n" +
            "  if (keys.has('ShiftLeft') || keys.has('ShiftRight')) my -= 1;\n" +
            "  // 摇杆：向上推沿视线方向前进（抬头/低头时自然升降），左右为平移\n" +
            "  if (joyActive) {\n" +
            "    mx += d[0] * -joyY + rx * joyX;\n" +
            "    my += d[1] * -joyY;\n" +
            "    mz += d[2] * -joyY + rz * joyX;\n" +
            "  }\n" +
            "  const len = Math.hypot(mx, my, mz);\n" +
            "  if (len < 1e-4) return;\n" +
            "  const analog = joyActive ? Math.min(1, len) : 1;\n" +
            "  speed *= analog;\n" +
            "  const step = [mx / len * speed, my / len * speed, mz / len * speed];\n" +
            "  if (noclip) {\n" +
            "    eye[0] += step[0]; eye[1] += step[1]; eye[2] += step[2];\n" +
            "    return;\n" +
            "  }\n" +
            "  // 不开穿墙时相机被方块挡住：逐轴试探，撞墙就停在这个轴上\n" +
            "  for (let a = 0; a < 3; a++) {\n" +
            "    const old = eye[a];\n" +
            "    eye[a] += step[a];\n" +
            "    if (blockedAt(eye)) eye[a] = old;\n" +
            "  }\n" +
            "}\n" +
            "\n" +
            "function cutPlane() {\n" +
            "  if (cutLayer <= 0) return -1;\n" +
            "  return cutLayer >= size[1] ? 1.0e9 : cutLayer;\n" +
            "}\n" +
            "\n" +
            "function solidAt(x, y, z) {\n" +
            "  const ix = Math.floor(x), iy = Math.floor(y), iz = Math.floor(z);\n" +
            "  if (ix < 0 || iy < 0 || iz < 0 || ix >= size[0] || iy >= size[1] || iz >= size[2]) {\n" +
            "    return false;\n" +
            "  }\n" +
            "  // 被层剖切隐藏的方块不再拦路，否则会在空气墙上卡住\n" +
            "  if (iy + 0.5 > cutPlane()) return false;\n" +
            "  const st = grid[(iy * size[2] + iz) * size[0] + ix];\n" +
            "  if (st < 0) return false;\n" +
            "  // 水、玻璃这类半透明方块不挡路，否则会卡在池塘里\n" +
            "  return !DATA.states[st].translucent;\n" +
            "}\n" +
            "\n" +
            "function blockedAt(p) {\n" +
            "  const r = 0.2;\n" +
            "  return solidAt(p[0], p[1], p[2])\n" +
            "      || solidAt(p[0] + r, p[1], p[2]) || solidAt(p[0] - r, p[1], p[2])\n" +
            "      || solidAt(p[0], p[1] + r, p[2]) || solidAt(p[0], p[1] - r, p[2])\n" +
            "      || solidAt(p[0], p[1], p[2] + r) || solidAt(p[0], p[1], p[2] - r);\n" +
            "}\n" +
            "\n" +
            "// 只在按住移动键时逐帧重绘，静止时不占 GPU\n" +
            "function frame(t) {\n" +
            "  rafId = 0;\n" +
            "  const dt = lastT > 0 ? Math.min((t - lastT) / 1000, 0.1) : 0.016;\n" +
            "  lastT = t;\n" +
            "  if (mode !== 'free') return;\n" +
            "  moveFree(dt);\n" +
            "  draw();\n" +
            "  if (keys.size > 0 || joyActive) {\n" +
            "    rafId = requestAnimationFrame(frame);\n" +
            "  } else {\n" +
            "    lastT = 0;\n" +
            "  }\n" +
            "}\n" +
            "\n" +
            "function startMoveLoop() {\n" +
            "  if (rafId) return;\n" +
            "  lastT = 0;\n" +
            "  rafId = requestAnimationFrame(frame);\n" +
            "}\n" +
            "\n" +
            "let cutLayer = size[1];\n" +
            "let xray = false;\n" +
            "let noclip = false;\n" +
            "let showEntities = false;\n" +
            "function draw() {\n" +
            "  if (!img.complete || img.width === 0) return;\n" +
            "  const dpr = Math.min(window.devicePixelRatio || 1, 2);\n" +
            "  const w = Math.floor(canvas.clientWidth * dpr);\n" +
            "  const h = Math.floor(canvas.clientHeight * dpr);\n" +
            "  if (canvas.width !== w || canvas.height !== h) {\n" +
            "    canvas.width = w; canvas.height = h;\n" +
            "  }\n" +
            "  gl.viewport(0, 0, w, h);\n" +
            "  gl.clearColor(0.078, 0.094, 0.113, 1);\n" +
            "  gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);\n" +
            "  gl.enable(gl.DEPTH_TEST);\n" +
            "  gl.depthFunc(gl.LEQUAL);\n" +
            "  gl.disable(gl.CULL_FACE);\n" +
            "\n" +
            "  const proj = perspective(mat4(), Math.PI / 4, w / h, 0.1, maxDim * 12);\n" +
            "  const cam = camera();\n" +
            "  const view = lookAt(mat4(), cam.eye, cam.at, [0, 1, 0]);\n" +
            "  const vp = multiply(mat4(), proj, view);\n" +
            "  gl.uniformMatrix4fv(loc.vp, false, vp);\n" +
            "  // 满层时不裁切：模型覆盖层常比方块高一点点（如 y=4.0006），\n" +
            "  // 直接用 size[1] 当切面会把最顶上那层贴图整片丢掉\n" +
            "  gl.uniform1f(loc.cut, cutPlane());\n" +
            "  gl.uniform1f(loc.cutLayer, cutLayer);\n" +
            "  gl.uniform1i(loc.tex, 0);\n" +
            "  gl.activeTexture(gl.TEXTURE0);\n" +
            "  gl.bindTexture(gl.TEXTURE_2D, texture);\n" +
            "\n" +
            "  // 不透明 / 镂空：直接写深度\n" +
            "  gl.disable(gl.BLEND);\n" +
            "  gl.depthMask(true);\n" +
            "  if (xray) {\n" +
            "    // 透视模式：全部半透明且不写深度，建筑内部的方块也能透出来看\n" +
            "    gl.enable(gl.BLEND);\n" +
            "    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);\n" +
            "    gl.depthMask(false);\n" +
            "    gl.uniform1f(loc.alpha, 0.22);\n" +
            "  } else {\n" +
            "    gl.uniform1f(loc.alpha, 1.0);\n" +
            "  }\n" +
            "  drawPass(false);\n" +
            "  // 半透明：最后画，关掉深度写入；透视模式下也要一起变淡，别留一层实心壳\n" +
            "  gl.enable(gl.BLEND);\n" +
            "  gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);\n" +
            "  gl.depthMask(false);\n" +
            "  gl.uniform1f(loc.alpha, xray ? 0.22 : 1.0);\n" +
            "  drawPass(true);\n" +
            "  gl.depthMask(true);\n" +
            "  gl.disable(gl.BLEND);\n" +
            "}\n" +
            "\n" +
            "function drawPass(translucent) {\n" +
            "  gl.uniform1f(loc.blockMode, 1.0);\n" +
            "  for (let i = 0; i < meshes.length; i++) {\n" +
            "    const m = meshes[i];\n" +
            "    if (!m.offsets || m.count === 0 || m.translucent !== translucent) continue;\n" +
            "    gl.bindVertexArray(m.vao);\n" +
            "    gl.drawElementsInstanced(gl.TRIANGLES, m.count, gl.UNSIGNED_INT, 0, m.offsets);\n" +
            "  }\n" +
            "  gl.uniform1f(loc.blockMode, 0.0);\n" +
            "  for (const m of extraMeshes) {\n" +
            "    if (m.count === 0 || m.translucent !== translucent) continue;\n" +
            "    gl.bindVertexArray(m.vao);\n" +
            "    gl.drawElementsInstanced(gl.TRIANGLES, m.count, gl.UNSIGNED_INT, 0, 1);\n" +
            "  }\n" +
            "  if (showEntities) {\n" +
            "    for (const m of entityMeshes) {\n" +
            "      if (m.count === 0 || m.translucent !== translucent) continue;\n" +
            "      gl.bindVertexArray(m.vao);\n" +
            "      gl.drawElementsInstanced(gl.TRIANGLES, m.count, gl.UNSIGNED_INT, 0, 1);\n" +
            "    }\n" +
            "  }\n" +
            "  gl.bindVertexArray(null);\n" +
            "}\n" +
            "\n" +
            "// ===== 交互 =====\n" +
            "let dragging = 0, lastX = 0, lastY = 0, moved = 0;\n" +
            "let lastTouchTime = 0;\n" +
            "canvas.addEventListener('contextmenu', e => e.preventDefault());\n" +
            "canvas.addEventListener('mousedown', e => {\n" +
            "  if (Date.now() - lastTouchTime < 700) return;\n" +
            "  if (mode === 'free') {\n" +
            "    // 自由视角下点击只是抢回鼠标指针，不是拾取\n" +
            "    if (!locked) lockPointer();\n" +
            "    return;\n" +
            "  }\n" +
            "  dragging = e.button === 2 || e.shiftKey ? 2 : 1;\n" +
            "  lastX = e.clientX; lastY = e.clientY; moved = 0;\n" +
            "});\n" +
            "window.addEventListener('mouseup', e => {\n" +
            "  if (mode === 'orbit' && dragging === 1 && moved < 4) pick(e);\n" +
            "  dragging = 0;\n" +
            "});\n" +
            "window.addEventListener('mousemove', e => {\n" +
            "  if (mode === 'free') {\n" +
            "    if (!locked) return;\n" +
            "    fy -= e.movementX * 0.0025;\n" +
            "    fp = Math.max(-1.54, Math.min(1.54, fp - e.movementY * 0.0025));\n" +
            "    draw();\n" +
            "    return;\n" +
            "  }\n" +
            "  if (!dragging) return;\n" +
            "  const dx = e.clientX - lastX, dy = e.clientY - lastY;\n" +
            "  moved += Math.abs(dx) + Math.abs(dy);\n" +
            "  lastX = e.clientX; lastY = e.clientY;\n" +
            "  if (dragging === 1) {\n" +
            "    yaw -= dx * 0.006;\n" +
            "    pitch = Math.max(-1.5, Math.min(1.5, pitch + dy * 0.006));\n" +
            "  } else {\n" +
            "    // 右键/Shift 拖动平移取景中心\n" +
            "    const eye0 = orbitEye();\n" +
            "    let fx = target[0] - eye0[0], fy0 = target[1] - eye0[1], fz = target[2] - eye0[2];\n" +
            "    const fl = Math.hypot(fx, fy0, fz) || 1;\n" +
            "    fx /= fl; fy0 /= fl; fz /= fl;\n" +
            "    let rx = -fz, rz = fx;\n" +
            "    const rl = Math.hypot(rx, rz) || 1;\n" +
            "    rx /= rl; rz /= rl;\n" +
            "    const scale = dist * 0.0016;\n" +
            "    target[0] -= (rx * dx - fx * dy) * scale;\n" +
            "    target[2] -= (rz * dx - fz * dy) * scale;\n" +
            "  }\n" +
            "  draw();\n" +
            "});\n" +
            "canvas.addEventListener('wheel', e => {\n" +
            "  e.preventDefault();\n" +
            "  if (mode === 'free') {\n" +
            "    // 自由视角：滚轮调飞行速度（锁定鼠标时也能用），想挪位置用 WASD\n" +
            "    flySpeed = Math.max(0.1, Math.min(8, flySpeed * Math.exp(-e.deltaY * 0.0015)));\n" +
            "    updateSpeedLabel();\n" +
            "    return;\n" +
            "  }\n" +
            "  dist = Math.max(maxDim * 0.25, Math.min(maxDim * 8, dist * Math.exp(e.deltaY * 0.0012)));\n" +
            "  draw();\n" +
            "}, {passive: false});\n" +
            "\n" +
            "// ===== 触摸交互（移动端） =====\n" +
            "let touchCount = 0, tLastX = 0, tLastY = 0, tMoved = 0, tStartT = 0;\n" +
            "let tPinchDist = 0, tMidX = 0, tMidY = 0, tTapOkay = false;\n" +
            "// 只统计落在画布上的触点，避免左下摇杆的手指干扰视角手势\n" +
            "function canvasTouches(e) {\n" +
            "  const out = [];\n" +
            "  for (const t of e.touches) if (t.target === canvas) out.push(t);\n" +
            "  return out;\n" +
            "}\n" +
            "function pinchInfo(list) {\n" +
            "  const a = list[0], b = list[1];\n" +
            "  return {\n" +
            "    dist: Math.hypot(b.clientX - a.clientX, b.clientY - a.clientY) || 1,\n" +
            "    mx: (a.clientX + b.clientX) / 2,\n" +
            "    my: (a.clientY + b.clientY) / 2\n" +
            "  };\n" +
            "}\n" +
            "// 双指拖动平移取景中心（和右键拖动一致）\n" +
            "function panBy(dx, dy) {\n" +
            "  const eye0 = orbitEye();\n" +
            "  let fx = target[0] - eye0[0], fy0 = target[1] - eye0[1], fz = target[2] - eye0[2];\n" +
            "  const fl = Math.hypot(fx, fy0, fz) || 1;\n" +
            "  fx /= fl; fy0 /= fl; fz /= fl;\n" +
            "  let rx = -fz, rz = fx;\n" +
            "  const rl = Math.hypot(rx, rz) || 1;\n" +
            "  rx /= rl; rz /= rl;\n" +
            "  const scale = dist * 0.0016;\n" +
            "  target[0] -= (rx * dx - fx * dy) * scale;\n" +
            "  target[2] -= (rz * dx - fz * dy) * scale;\n" +
            "}\n" +
            "canvas.addEventListener('touchstart', e => {\n" +
            "  e.preventDefault();\n" +
            "  lastTouchTime = Date.now();\n" +
            "  const own = canvasTouches(e);\n" +
            "  if (own.length === 1) {\n" +
            "    const t = own[0];\n" +
            "    touchCount = 1;\n" +
            "    tLastX = t.clientX; tLastY = t.clientY;\n" +
            "    tMoved = 0;\n" +
            "    tStartT = performance.now();\n" +
            "    tTapOkay = mode === 'orbit';\n" +
            "  } else if (own.length >= 2) {\n" +
            "    touchCount = 2;\n" +
            "    tTapOkay = false;\n" +
            "    tMoved = 100;\n" +
            "    const p = pinchInfo(own);\n" +
            "    tPinchDist = p.dist; tMidX = p.mx; tMidY = p.my;\n" +
            "  }\n" +
            "}, {passive: false});\n" +
            "canvas.addEventListener('touchmove', e => {\n" +
            "  e.preventDefault();\n" +
            "  lastTouchTime = Date.now();\n" +
            "  const own = canvasTouches(e);\n" +
            "  if (own.length === 1 && touchCount === 1) {\n" +
            "    const t = own[0];\n" +
            "    const dx = t.clientX - tLastX, dy = t.clientY - tLastY;\n" +
            "    tMoved += Math.abs(dx) + Math.abs(dy);\n" +
            "    tLastX = t.clientX; tLastY = t.clientY;\n" +
            "    if (mode === 'free') {\n" +
            "      fy -= dx * 0.004;\n" +
            "      fp = Math.max(-1.54, Math.min(1.54, fp - dy * 0.004));\n" +
            "    } else {\n" +
            "      yaw -= dx * 0.008;\n" +
            "      pitch = Math.max(-1.5, Math.min(1.5, pitch + dy * 0.008));\n" +
            "    }\n" +
            "    draw();\n" +
            "  } else if (own.length >= 2 && mode === 'orbit') {\n" +
            "    const p = pinchInfo(own);\n" +
            "    if (tPinchDist > 0) {\n" +
            "      dist = Math.max(maxDim * 0.25, Math.min(maxDim * 8, dist * (tPinchDist / p.dist)));\n" +
            "    }\n" +
            "    const dx = p.mx - tMidX, dy = p.my - tMidY;\n" +
            "    tPinchDist = p.dist; tMidX = p.mx; tMidY = p.my;\n" +
            "    panBy(dx, dy);\n" +
            "    draw();\n" +
            "  }\n" +
            "}, {passive: false});\n" +
            "canvas.addEventListener('touchend', e => {\n" +
            "  e.preventDefault();\n" +
            "  lastTouchTime = Date.now();\n" +
            "  const own = canvasTouches(e);\n" +
            "  if (own.length === 0) {\n" +
            "    // 单指轻点：拾取方块\n" +
            "    if (tTapOkay && touchCount === 1 && tMoved < 12\n" +
            "            && performance.now() - tStartT < 500) {\n" +
            "      for (const t of e.changedTouches) {\n" +
            "        if (t.target === canvas) { pick(t); break; }\n" +
            "      }\n" +
            "    }\n" +
            "    touchCount = 0;\n" +
            "    tTapOkay = false;\n" +
            "  } else if (own.length === 1) {\n" +
            "    // 双指松开一指：继续用单指旋转，避免视角跳变\n" +
            "    const t = own[0];\n" +
            "    touchCount = 1;\n" +
            "    tLastX = t.clientX; tLastY = t.clientY;\n" +
            "    tMoved = 100;\n" +
            "    tTapOkay = false;\n" +
            "  }\n" +
            "}, {passive: false});\n" +
            "canvas.addEventListener('touchcancel', e => {\n" +
            "  touchCount = 0;\n" +
            "  tTapOkay = false;\n" +
            "});\n" +
            "\n" +
            "// ===== 自由视角虚拟摇杆 =====\n" +
            "const stick = document.getElementById('stick');\n" +
            "const knob = document.getElementById('knob');\n" +
            "function resetJoy() {\n" +
            "  joyId = null; joyActive = false; joyX = 0; joyY = 0;\n" +
            "  knob.style.transform = '';\n" +
            "}\n" +
            "function updateStick() {\n" +
            "  const show = isTouch && mode === 'free';\n" +
            "  stick.style.display = show ? 'block' : 'none';\n" +
            "  if (!show) resetJoy();\n" +
            "}\n" +
            "function setJoy(cx, cy) {\n" +
            "  const rect = stick.getBoundingClientRect();\n" +
            "  const ox = rect.left + rect.width / 2, oy = rect.top + rect.height / 2;\n" +
            "  let dx = cx - ox, dy = cy - oy;\n" +
            "  const max = rect.width * 0.34;\n" +
            "  const len = Math.hypot(dx, dy);\n" +
            "  if (len > max) { dx = dx / len * max; dy = dy / len * max; }\n" +
            "  joyX = dx / max; joyY = dy / max;\n" +
            "  knob.style.transform = 'translate(' + dx + 'px,' + dy + 'px)';\n" +
            "}\n" +
            "stick.addEventListener('touchstart', e => {\n" +
            "  e.preventDefault();\n" +
            "  if (joyId !== null) return;\n" +
            "  const t = e.changedTouches[0];\n" +
            "  joyId = t.identifier;\n" +
            "  joyActive = true;\n" +
            "  setJoy(t.clientX, t.clientY);\n" +
            "  startMoveLoop();\n" +
            "}, {passive: false});\n" +
            "stick.addEventListener('touchmove', e => {\n" +
            "  e.preventDefault();\n" +
            "  for (const t of e.changedTouches) {\n" +
            "    if (t.identifier === joyId) { setJoy(t.clientX, t.clientY); break; }\n" +
            "  }\n" +
            "  if (joyActive) startMoveLoop();\n" +
            "}, {passive: false});\n" +
            "function endJoy(e) {\n" +
            "  e.preventDefault();\n" +
            "  for (const t of e.changedTouches) {\n" +
            "    if (t.identifier === joyId) { resetJoy(); break; }\n" +
            "  }\n" +
            "}\n" +
            "stick.addEventListener('touchend', endJoy, {passive: false});\n" +
            "stick.addEventListener('touchcancel', endJoy, {passive: false});\n" +
            "window.addEventListener('resize', () => draw());\n" +
            "\n" +
            "// ===== 自由视角切换 =====\n" +
            "function lockPointer() {\n" +
            "  try {\n" +
            "    const pending = canvas.requestPointerLock();\n" +
            "    // 浏览器可能因为用户手势/沙箱拒绝，别让它冒成未捕获异常\n" +
            "    if (pending && typeof pending.catch === 'function') pending.catch(() => {});\n" +
            "  } catch (err) {\n" +
            "  }\n" +
            "}\n" +
            "\n" +
            "const modeBtn = document.getElementById('mode');\n" +
            "const xrayBtn = document.getElementById('xray');\n" +
            "xrayBtn.addEventListener('click', () => {\n" +
            "  xray = !xray;\n" +
            "  xrayBtn.textContent = xray ? '透视：开' : '透视：关';\n" +
            "  draw();\n" +
            "});\n" +
            "const noclipBtn = document.getElementById('noclip');\n" +
            "noclipBtn.addEventListener('click', () => {\n" +
            "  noclip = !noclip;\n" +
            "  noclipBtn.textContent = noclip ? '穿墙：开' : '穿墙：关';\n" +
            "});\n" +
            "const showEntBtn = document.getElementById('showEnt');\n" +
            "showEntBtn.addEventListener('click', () => {\n" +
            "  showEntities = !showEntities;\n" +
            "  showEntBtn.textContent = showEntities ? '生物：开' : '生物：关';\n" +
            "  const box = document.getElementById('ent');\n" +
            "  if (box && DATA.entities && DATA.entities.length) {\n" +
            "    box.style.display = showEntities ? 'block' : 'none';\n" +
            "  }\n" +
            "  draw();\n" +
            "});\n" +
            "const speedLabel = document.getElementById('speedLabel');\n" +
            "function updateSpeedLabel() {\n" +
            "  speedLabel.textContent = '速度 ' + flySpeed.toFixed(2) + '×（滚轮调节）';\n" +
            "}\n" +
            "modeBtn.title = '点击切换自由飞行视角';\n" +
            "modeBtn.addEventListener('click', () => {\n" +
            "  if (mode === 'free') {\n" +
            "    setMode('orbit');\n" +
            "  } else {\n" +
            "    setMode('free');\n" +
            "    if (!isTouch) lockPointer();\n" +
            "  }\n" +
            "});\n" +
            "document.addEventListener('pointerlockchange', () => {\n" +
            "  locked = document.pointerLockElement === canvas;\n" +
            "  // 按住 Alt 临时释放鼠标时不算退出自由视角\n" +
            "  if (!locked && mode === 'free' && !altHeld) setMode('orbit');\n" +
            "});\n" +
            "// 自由视角下鼠标被锁在画布里，按住 Alt 暂时放出来点界面按钮，松开自动收回\n" +
            "let altHeld = false;\n" +
            "window.addEventListener('keydown', e => {\n" +
            "  if (e.code === 'AltLeft' || e.code === 'AltRight') {\n" +
            "    if (mode === 'free' && !altHeld) {\n" +
            "      altHeld = true;\n" +
            "      if (document.pointerLockElement) document.exitPointerLock();\n" +
            "    }\n" +
            "    return;\n" +
            "  }\n" +
            "  if (mode !== 'free') return;\n" +
            "  if (e.code === 'Escape') return;\n" +
            "  if (e.code === 'Space' || e.code.startsWith('Arrow')) e.preventDefault();\n" +
            "  if (keys.has(e.code)) return;\n" +
            "  keys.add(e.code);\n" +
            "  startMoveLoop();\n" +
            "});\n" +
            "window.addEventListener('keyup', e => {\n" +
            "  if (e.code === 'AltLeft' || e.code === 'AltRight') {\n" +
            "    altHeld = false;\n" +
            "    if (mode === 'free' && !locked) lockPointer();\n" +
            "    return;\n" +
            "  }\n" +
            "  keys.delete(e.code);\n" +
            "});\n" +
            "window.addEventListener('blur', () => keys.clear());\n" +
            "\n" +
            "const cutEl = document.getElementById('cut');\n" +
            "const cutLabel = document.getElementById('cutLabel');\n" +
            "cutEl.max = String(size[1]);\n" +
            "cutEl.value = String(size[1]);\n" +
            "cutLayer = size[1];\n" +
            "function refreshCut() {\n" +
            "  cutLayer = parseInt(cutEl.value, 10) || 0;\n" +
            "  cutLabel.textContent = cutLayer >= size[1] ? '全部'\n" +
            "      : (cutLayer + ' / ' + size[1]);\n" +
            "  draw();\n" +
            "}\n" +
            "cutEl.addEventListener('input', refreshCut);\n" +
            "\n" +
            "// ===== 拾取 =====\n" +
            "const panel = document.getElementById('panel');\n" +
            "const panelBody = document.getElementById('panelBody');\n" +
            "function pick(e) {\n" +
            "  const rect = canvas.getBoundingClientRect();\n" +
            "  const nx = ((e.clientX - rect.left) / rect.width) * 2 - 1;\n" +
            "  const ny = 1 - ((e.clientY - rect.top) / rect.height) * 2;\n" +
            "  const cam0 = camera();\n" +
            "  const proj = perspective(mat4(), Math.PI / 4, rect.width / rect.height, 0.1, maxDim * 12);\n" +
            "  const view = lookAt(mat4(), cam0.eye, cam0.at, [0, 1, 0]);\n" +
            "  // 反投影：把屏幕远近两点变换回世界空间\n" +
            "  const inv = invert(multiply(mat4(), proj, view));\n" +
            "  if (!inv) return;\n" +
            "  const p0 = transform(inv, [nx, ny, -1]);\n" +
            "  const p1 = transform(inv, [nx, ny, 1]);\n" +
            "  let dir = [p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2]];\n" +
            "  const dl = Math.hypot(dir[0], dir[1], dir[2]) || 1;\n" +
            "  dir = [dir[0] / dl, dir[1] / dl, dir[2] / dl];\n" +
            "  const step = 0.08;\n" +
            "  const maxT = maxDim * 4;\n" +
            "  const cutY = cutPlane();\n" +
            "  for (let t = 0; t < maxT; t += step) {\n" +
            "    const x = Math.floor(p0[0] + dir[0] * t);\n" +
            "    const y = Math.floor(p0[1] + dir[1] * t);\n" +
            "    const z = Math.floor(p0[2] + dir[2] * t);\n" +
            "    if (x < 0 || y < 0 || z < 0 || x >= size[0] || y >= size[1] || z >= size[2]) continue;\n" +
            "    // 被层剖切隐藏的方块不参与拾取\n" +
            "    if (y + 0.5 > cutY) continue;\n" +
            "    const st = grid[(y * size[2] + z) * size[0] + x];\n" +
            "    if (st >= 0) {\n" +
            "      showBlock(x, y, z, st);\n" +
            "      return;\n" +
            "    }\n" +
            "  }\n" +
            "  panel.style.display = 'none';\n" +
            "}\n" +
            "\n" +
            "function transform(m, v) {\n" +
            "  const w = m[3] * v[0] + m[7] * v[1] + m[11] * v[2] + m[15];\n" +
            "  return [\n" +
            "    (m[0] * v[0] + m[4] * v[1] + m[8] * v[2] + m[12]) / w,\n" +
            "    (m[1] * v[0] + m[5] * v[1] + m[9] * v[2] + m[13]) / w,\n" +
            "    (m[2] * v[0] + m[6] * v[1] + m[10] * v[2] + m[14]) / w\n" +
            "  ];\n" +
            "}\n" +
            "\n" +
            "function invert(m) {\n" +
            "  const a = m, inv = new Float32Array(16);\n" +
            "  inv[0] = a[5]*a[10]*a[15] - a[5]*a[11]*a[14] - a[9]*a[6]*a[15] + a[9]*a[7]*a[14] + a[13]*a[6]*a[11] - a[13]*a[7]*a[10];\n" +
            "  inv[4] = -a[4]*a[10]*a[15] + a[4]*a[11]*a[14] + a[8]*a[6]*a[15] - a[8]*a[7]*a[14] - a[12]*a[6]*a[11] + a[12]*a[7]*a[10];\n" +
            "  inv[8] = a[4]*a[9]*a[15] - a[4]*a[11]*a[13] - a[8]*a[5]*a[15] + a[8]*a[7]*a[13] + a[12]*a[5]*a[11] - a[12]*a[7]*a[9];\n" +
            "  inv[12] = -a[4]*a[9]*a[14] + a[4]*a[10]*a[13] + a[8]*a[5]*a[14] - a[8]*a[6]*a[13] - a[12]*a[5]*a[10] + a[12]*a[6]*a[9];\n" +
            "  inv[1] = -a[1]*a[10]*a[15] + a[1]*a[11]*a[14] + a[9]*a[2]*a[15] - a[9]*a[3]*a[14] - a[13]*a[2]*a[11] + a[13]*a[3]*a[10];\n" +
            "  inv[5] = a[0]*a[10]*a[15] - a[0]*a[11]*a[14] - a[8]*a[2]*a[15] + a[8]*a[3]*a[14] + a[12]*a[2]*a[11] - a[12]*a[3]*a[10];\n" +
            "  inv[9] = -a[0]*a[9]*a[15] + a[0]*a[11]*a[13] + a[8]*a[1]*a[15] - a[8]*a[3]*a[13] - a[12]*a[1]*a[11] + a[12]*a[3]*a[9];\n" +
            "  inv[13] = a[0]*a[9]*a[14] - a[0]*a[10]*a[13] - a[8]*a[1]*a[14] + a[8]*a[2]*a[13] + a[12]*a[1]*a[10] - a[12]*a[2]*a[9];\n" +
            "  inv[2] = a[1]*a[6]*a[15] - a[1]*a[7]*a[14] - a[5]*a[2]*a[15] + a[5]*a[3]*a[14] + a[13]*a[2]*a[7] - a[13]*a[3]*a[6];\n" +
            "  inv[6] = -a[0]*a[6]*a[15] + a[0]*a[7]*a[14] + a[4]*a[2]*a[15] - a[4]*a[3]*a[14] - a[12]*a[2]*a[7] + a[12]*a[3]*a[6];\n" +
            "  inv[10] = a[0]*a[5]*a[15] - a[0]*a[7]*a[13] - a[4]*a[1]*a[15] + a[4]*a[3]*a[13] + a[12]*a[1]*a[7] - a[12]*a[3]*a[5];\n" +
            "  inv[14] = -a[0]*a[5]*a[14] + a[0]*a[6]*a[13] + a[4]*a[1]*a[14] - a[4]*a[2]*a[13] - a[12]*a[1]*a[6] + a[12]*a[2]*a[5];\n" +
            "  inv[3] = -a[1]*a[6]*a[11] + a[1]*a[7]*a[10] + a[5]*a[2]*a[11] - a[5]*a[3]*a[10] - a[9]*a[2]*a[7] + a[9]*a[3]*a[6];\n" +
            "  inv[7] = a[0]*a[6]*a[11] - a[0]*a[7]*a[10] - a[4]*a[2]*a[11] + a[4]*a[3]*a[10] + a[8]*a[2]*a[7] - a[8]*a[3]*a[6];\n" +
            "  inv[11] = -a[0]*a[5]*a[11] + a[0]*a[7]*a[9] + a[4]*a[1]*a[11] - a[4]*a[3]*a[9] - a[8]*a[1]*a[7] + a[8]*a[3]*a[5];\n" +
            "  inv[15] = a[0]*a[5]*a[10] - a[0]*a[6]*a[9] - a[4]*a[1]*a[10] + a[4]*a[2]*a[9] + a[8]*a[1]*a[6] - a[8]*a[2]*a[5];\n" +
            "  let det = a[0] * inv[0] + a[1] * inv[4] + a[2] * inv[8] + a[3] * inv[12];\n" +
            "  if (!det) return null;\n" +
            "  det = 1 / det;\n" +
            "  for (let i = 0; i < 16; i++) inv[i] *= det;\n" +
            "  return inv;\n" +
            "}\n" +
            "\n" +
            "function showBlock(x, y, z, stateIndex) {\n" +
            "  const state = DATA.states[stateIndex].id;\n" +
            "  const key = x + ',' + y + ',' + z;\n" +
            "  let text = state + '\\\\n坐标 (' + x + ', ' + y + ', ' + z + ')';\n" +
            "  const be = DATA.blockEntities[key];\n" +
            "  if (be) text += '\\\\n\\\\n方块实体 NBT:\\\\n' + be;\n" +
            "  panelBody.textContent = text;\n" +
            "  panel.style.display = 'block';\n" +
            "}\n" +
            "\n" +
            "// ===== 抬头信息 =====\n" +
            "function escapeHtml(text) {\n" +
            "  return String(text).replace(/[&<>\"]/g, function (c) {\n" +
            "    return {'&': '&amp;', '<': '&lt;', '>': '&gt;', '\"': '&quot;'}[c];\n" +
            "  });\n" +
            "}\n" +
            "function clip(text, max) {\n" +
            "  return text.length > max ? text.slice(0, max) + '…' : text;\n" +
            "}\n" +
            "(function initHud() {\n" +
            "  const actual = DATA.blocks.length;\n" +
            "  const plan = size[0] * size[1] * size[2];\n" +
            "  document.getElementById('hud').innerHTML =\n" +
            "    '<b>' + DATA.id + '</b><br>' +\n" +
            "    '<span class=\"meta\">尺寸 ' + size[0] + ' × ' + size[1] + ' × ' + size[2] +\n" +
            "    ' · 方块 ' + actual + ' / ' + plan + ' · 状态 ' + DATA.states.length + '</span>';\n" +
            "  document.getElementById('stat').textContent = '';\n" +
            "  // 群系/维度：色卡与定义摘要；结构页这两项不存在\n" +
            "  let extra = '';\n" +
            "  if (DATA.colors) {\n" +
            "    extra += '<div class=\"chips\">';\n" +
            "    for (const name in DATA.colors) {\n" +
            "      extra += '<span class=\"chip\"><i style=\"background:' + DATA.colors[name] +\n" +
            "          '\"></i>' + escapeHtml(name) + '</span>';\n" +
            "    }\n" +
            "    extra += '</div>';\n" +
            "  }\n" +
            "  if (DATA.terrainMissing) {\n" +
            "    extra += '<div class=\"kv\"><span>地形</span><b>没有取到切片，只有定义</b></div>';\n" +
            "  }\n" +
            "  if (DATA.meta) {\n" +
            "    extra += '<hr>';\n" +
            "    for (const name in DATA.meta) {\n" +
            "      const value = DATA.meta[name];\n" +
            "      const text = typeof value === 'string' ? value : JSON.stringify(value);\n" +
            "      extra += '<div class=\"kv\"><span>' + escapeHtml(name) + '</span><b>' +\n" +
            "          escapeHtml(clip(text || '', 260)) + '</b></div>';\n" +
            "    }\n" +
            "  }\n" +
            "  if (extra) {\n" +
            "    document.getElementById('hud').innerHTML += extra;\n" +
            "  }\n" +
            "  const ent = DATA.entities || [];\n" +
            "  if (ent.length) {\n" +
            "    const box = document.getElementById('ent');\n" +
            "    const head = document.getElementById('entHead');\n" +
            "    const list = document.getElementById('entList');\n" +
            "    head.textContent = '结构内实体 ' + ent.length;\n" +
            "    let html = '';\n" +
            "    for (const e of ent.slice(0, 12)) {\n" +
            "      html += escapeHtml(String(e.type)) + ' @ (' + e.pos[0] + ', ' + e.pos[1] + ', ' + e.pos[2] + ')<br>';\n" +
            "    }\n" +
            "    if (ent.length > 12) html += '…';\n" +
            "    list.innerHTML = html;\n" +
            "    box.open = !isTouch;\n" +
            "    box.style.display = showEntities ? 'block' : 'none';\n" +
            "  }\n" +
            "})();\n" +
            "\n" +
            "window.addEventListener('resize', draw);\n" +
            "updateStick();\n" +
            "draw();\n" +
            "</script>\n" +
            "</body>\n" +
            "</html>\n";
}
