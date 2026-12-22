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

    private StructureHtmlWriter() {
    }

    public static void write(Path html, Path jsonFile, StructureModelBuilder.Result result) throws IOException {
        String atlas = dataUrl(result.atlas);
        // 图集直接内联进 JSON，这样单独一份 json 就自带贴图
        result.json.addProperty("atlasImage", atlas);
        String dataJson = GSON.toJson(result.json);
        // 内联进 <script> 时把 </ 拆开，避免字符串里出现 </script 提前结束脚本
        String htmlText = TEMPLATE.replace("__DATA__", dataJson.replace("</", "<\\/"));
        Files.writeString(html, htmlText, StandardCharsets.UTF_8);
        if (jsonFile != null) {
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
              @media (max-width: 720px), (max-height: 520px) {
                #hud { left: 8px; top: 8px; padding: 8px 10px; max-width: calc(100% - 16px);
                       max-height: 36%; font-size: 12px; }
                #hud b { font-size: 13px; }
                #panel { left: 8px; right: 8px; top: auto; width: auto; padding: 10px 12px;
                         bottom: calc(96px + env(safe-area-inset-bottom)); max-height: 40%; }
                #ent { left: 8px; right: 8px; bottom: calc(96px + env(safe-area-inset-bottom));
                       max-width: none; max-height: 40%; overflow: auto; }
                #bar { left: 8px; right: 8px; bottom: calc(10px + env(safe-area-inset-bottom));
                       transform: none; flex-wrap: wrap; justify-content: center; gap: 6px 10px;
                       padding: 8px 10px; border-radius: 16px; max-height: 38%; overflow: auto; }
                #bar input[type=range] { width: min(36vw, 170px); min-height: 28px; }
                #bar button { min-height: 34px; padding: 6px 12px; font-size: 13px;
                              border-radius: 17px; }
                #hud, #panel, #ent { touch-action: auto; -webkit-overflow-scrolling: touch; }
              }
            </style>
            </head>
            <body>
            <canvas id="view"></canvas>
            <div id="hud"></div>
            <div id="panel"><h2>方块</h2><pre id="panelBody"></pre></div>
            <div id="ent"></div>
            <div id="bar">
              <button id="mode">轨道视角</button>
              <button id="xray" title="所有方块半透明显示，方便看穿建筑（不影响相机移动）">透视：关</button>
              <button id="noclip" title="自由视角下相机可以穿过方块飞行（不改变方块透明度）">穿墙：关</button>
              <span id="speedLabel" style="color:#9fb0c0; display:none"></span>
              <label>层剖切</label>
              <input id="cut" type="range" min="0" max="100" value="100">
              <label id="cutLabel">全部</label>
              <span id="stat" style="color:#78828d"></span>
            </div>
            <script>
            const DATA = __DATA__;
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
            uniform mat4 uVP;
            out vec2 vUV; out vec3 vCol; out float vY;
            void main() {
              vec3 p = aPos + aOff;
              vY = p.y; vUV = aUV; vCol = aCol;
              gl_Position = uVP * vec4(p, 1.0);
            }`;

            const FS = `#version 300 es
            precision highp float;
            in vec2 vUV; in vec3 vCol; in float vY;
            uniform sampler2D uTex; uniform float uCut; uniform float uAlpha;
            out vec4 fragColor;
            void main() {
              if (vY > uCut) discard;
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
              const mesh = makeMesh(DATA.states[i].q, instances[i]);
              mesh.translucent = !!DATA.states[i].translucent;
              meshes.push(mesh);
            }
            // 方块实体单独录到的几何：坐标已是结构绝对坐标，一份实例固定在原点
            const extraMeshes = [];
            for (const group of [[DATA.extra, false], [DATA.extraAlpha, true]]) {
              if (!group[0] || !group[0].length) continue;
              const mesh = makeMesh(group[0], [0, 0, 0]);
              mesh.translucent = group[1];
              extraMeshes.push(mesh);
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
            const img = new Image();
            img.onload = () => {
              gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
              gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, img);
              // 不生成 mipmap：图集里的精灵是紧挨着排的，降采样会把 16×16 贴图平均成
              // 一个纯色，并混入隔壁精灵的颜色，缩小看就是一整块色斑
              gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
              draw();
            };
            img.src = ATLAS_URL;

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
                modeBtn.textContent = '自由视角 · Esc 退出';
                modeBtn.title = 'WASD 移动，空格/Shift 升降，鼠标环视，滚轮调速，Esc 回到轨道视角';
                speedLabel.style.display = 'inline';
                updateSpeedLabel();
              } else {
                mode = 'orbit';
                keys.clear();
                if (document.pointerLockElement) document.exitPointerLock();
                modeBtn.textContent = '轨道视角';
                modeBtn.title = '点击切换自由飞行视角';
                speedLabel.style.display = 'none';
              }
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
              const len = Math.hypot(mx, my, mz);
              if (len < 1e-4) return;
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
              return cutFraction >= 1 ? 1.0e9 : size[1] * cutFraction + 0.05;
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
              if (keys.size > 0) {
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

            let cutFraction = 1;
            let xray = false;
            let noclip = false;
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
              gl.disable(gl.CULL_FACE);

              const proj = perspective(mat4(), Math.PI / 4, w / h, 0.1, maxDim * 12);
              const cam = camera();
              const view = lookAt(mat4(), cam.eye, cam.at, [0, 1, 0]);
              const vp = multiply(mat4(), proj, view);
              gl.uniformMatrix4fv(loc.vp, false, vp);
              // 满层时不裁切：模型覆盖层常比方块高一点点（如 y=4.0006），
              // 直接用 size[1] 当切面会把最顶上那层贴图整片丢掉
              gl.uniform1f(loc.cut, cutPlane());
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
              for (let i = 0; i < meshes.length; i++) {
                const m = meshes[i];
                if (!m.offsets || m.count === 0 || m.translucent !== translucent) continue;
                gl.bindVertexArray(m.vao);
                gl.drawElementsInstanced(gl.TRIANGLES, m.count, gl.UNSIGNED_INT, 0, m.offsets);
              }
              for (const m of extraMeshes) {
                if (m.count === 0 || m.translucent !== translucent) continue;
                gl.bindVertexArray(m.vao);
                gl.drawElementsInstanced(gl.TRIANGLES, m.count, gl.UNSIGNED_INT, 0, 1);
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
            function pinchInfo(e) {
              const a = e.touches[0], b = e.touches[1];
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
              if (e.touches.length === 1) {
                const t = e.touches[0];
                touchCount = 1;
                tLastX = t.clientX; tLastY = t.clientY;
                tMoved = 0;
                tStartT = performance.now();
                tTapOkay = mode === 'orbit';
              } else if (e.touches.length >= 2) {
                touchCount = 2;
                tTapOkay = false;
                tMoved = 100;
                const p = pinchInfo(e);
                tPinchDist = p.dist; tMidX = p.mx; tMidY = p.my;
              }
            }, {passive: false});
            canvas.addEventListener('touchmove', e => {
              e.preventDefault();
              lastTouchTime = Date.now();
              if (e.touches.length === 1 && touchCount === 1) {
                const t = e.touches[0];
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
              } else if (e.touches.length >= 2 && mode === 'orbit') {
                const p = pinchInfo(e);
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
              if (e.touches.length === 0) {
                // 单指轻点：拾取方块
                if (tTapOkay && touchCount === 1 && tMoved < 12
                        && performance.now() - tStartT < 500 && e.changedTouches.length > 0) {
                  pick(e.changedTouches[0]);
                }
                touchCount = 0;
                tTapOkay = false;
              } else if (e.touches.length === 1) {
                // 双指松开一指：继续用单指旋转，避免视角跳变
                const t = e.touches[0];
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
            if (isTouch) {
              modeBtn.style.display = 'none';
              noclipBtn.style.display = 'none';
            }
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
                lockPointer();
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
            cutEl.addEventListener('input', () => {
              cutFraction = cutEl.value / 100;
              cutLabel.textContent = cutFraction >= 1 ? '全部'
                  : (Math.round(size[1] * cutFraction) + ' / ' + size[1]);
              draw();
            });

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
                let html = '<b style="color:#8ec2ff">结构内实体 ' + ent.length + '</b><br>';
                for (const e of ent.slice(0, 12)) {
                  html += e.type + ' @ (' + e.pos[0] + ', ' + e.pos[1] + ', ' + e.pos[2] + ')<br>';
                }
                if (ent.length > 12) html += '…';
                box.innerHTML = html;
                box.style.display = 'block';
              }
            })();

            window.addEventListener('resize', draw);
            draw();
            </script>
            </body>
            </html>
            """;
}
