'use strict';

// tools/structure-renderer 浏览器冒烟测试：用无头 Chrome/Edge（DevTools 协议）打开 index.html，
// 验证 JSONL（现代/旧四版/真实本地样本）经适配层解码后能真正调用 renderStructure，
// 以及导出 HTML 直接显示路径。运行：node tools/structure-renderer/test/browser-test.cjs

const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const vm = require('node:vm');
const { spawn, execFileSync } = require('node:child_process');
const helpers = require('./helpers.cjs');

const TOOL = path.resolve(__dirname, '..');
const REPO = path.resolve(TOOL, '..', '..');

function findBrowser() {
  const candidates = [
    process.env.CHROME_PATH,
    'C:/Program Files/Google/Chrome/Application/chrome.exe',
    'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
    'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
    'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    '/usr/bin/google-chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser', '/usr/bin/microsoft-edge',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
  ].filter(Boolean);
  for (const candidate of candidates) {
    if (fs.existsSync(candidate)) return candidate;
  }
  return null;
}

function decodeLocalBlob(html) {
  const codecSource = fs.readFileSync(path.join(TOOL, 'assets', 'codec.js'), 'utf8');
  const context = {
    TextDecoder, DataView, Uint8Array, Uint16Array, Uint32Array, Int32Array, Float32Array,
    ArrayBuffer, Math, JSON, atob, console, String, Error, Object, Number
  };
  vm.createContext(context);
  vm.runInContext(codecSource, context, { filename: 'assets/codec.js' });
  const match = /<script[^>]*\bid=["']blob["'][^>]*>([\s\S]*?)<\/script>/i.exec(html);
  if (!match) return null;
  return { decodeStructure: context.decodeStructure, blob: match[1] };
}

function buildFixtures() {
  const modern = helpers.makeModernSynthetic().structure;
  const old4 = helpers.makeOld4Synthetic().structure;
  old4.states[0].emission = 12; // 模拟自定义发光方块，覆盖三维光照纹理与日月贴图共存的路径。
  const phases = new Uint8Array(4 * 2 * 4);
  phases.set([12, 34, 56, 255]);
  old4.sky = {
    sun: helpers.pngDataUrl(new Uint8Array([234, 201, 122, 255]), 1, 1),
    moon: helpers.pngDataUrl(phases, 4, 2)
  };
  // 合成非原版固定天空，随消费端 JSONL 路径进入真实 WebGL 渲染。
  modern.sky={profile:{dimension:'example:twilight',aurora:true,skybox:'overworld',skylight:true,
    periodTicks:0,frames:[{sky:0x20224a,fog:0x666688,light:0xa5a5ff,factor:.35,stars:1,sun:0,moon:0}]}};
  const modernRow = {
    name: '合成现代结构', Englishname: 'synthetic', registerName: 'example:synthetic',
    kind: 'structure', kindName: '结构', exporterVersion: '2.6.0', structure: modern
  };
  const old4Row = {
    name: '合成旧四版结构', Englishname: 'old4', registerName: 'example:old4',
    kind: 'structure', kindName: '结构', exporterVersion: '2.6.0', structure: old4
  };
  const emptyRow = {
    name: '空占位', Englishname: 'empty', registerName: 'example:empty',
    kind: '', kindName: '', exporterVersion: '2.6.0', structure: {}
  };
  const fixtures = {
    '/terrain.json': JSON.stringify({...modern,id:'example:terrain',size:[32,4,16],blocks:undefined,
      terrainTiles:{version:1,count:2048,lengths:'gAgA',values:'AgA='}}),
    '/tools-smoke.html': fs.readFileSync(path.join(REPO, '1.7.10/src/main/resources/assets/meowarchive/structure-preview.html'), 'utf8')
        .replace('__DATA__', () => JSON.stringify(old4)),
    '/sample-modern.jsonl': [modernRow, emptyRow].map((row) => JSON.stringify(row)).join('\n') + '\n',
    '/sample-old4.jsonl': JSON.stringify(old4Row) + '\n',
    // 旧四版导出 HTML 自包含但没有 #blob；这里用最小页面验证“自包含 HTML 直接显示”分支。
    '/legacy-preview.html': '<!DOCTYPE html><html><body><h1>legacy self-contained preview</h1></body></html>\n'
  };

  const previewPath = path.join(REPO, 'previews', 'the_retreat-fixed.html');
  if (fs.existsSync(previewPath)) {
    const html = fs.readFileSync(previewPath, 'utf8');
    const decoded = decodeLocalBlob(html);
    if (decoded) {
      const reference = decoded.decodeStructure(decoded.blob);
      const structure = helpers.structureFromDecodedModel(reference.model, reference.texture, 1);
      const row = {
        name: '真实样本 the_retreat', Englishname: 'the_retreat',
        registerName: 'touhou_little_maid_spell:the_retreat', kind: 'structure', kindName: '结构',
        exporterVersion: reference.model.exporterVersion || '', structure
      };
      fixtures['/real.jsonl'] = JSON.stringify(row) + '\n';
      fixtures['/exported.html'] = html;
    }
  }
  return fixtures;
}

function contentType(file) {
  if (file.endsWith('.html')) return 'text/html; charset=utf-8';
  if (file.endsWith('.js') || file.endsWith('.cjs')) return 'text/javascript; charset=utf-8';
  if (file.endsWith('.css')) return 'text/css; charset=utf-8';
  if (file.endsWith('.jsonl') || file.endsWith('.json')) return 'application/json; charset=utf-8';
  return 'application/octet-stream';
}

function startServer(fixtures) {
  return new Promise((resolve) => {
    const server = http.createServer((request, response) => {
      const url = new URL(request.url, 'http://127.0.0.1');
      const pathname = decodeURIComponent(url.pathname);
      if (Object.prototype.hasOwnProperty.call(fixtures, pathname)) {
        response.writeHead(200, { 'Content-Type': contentType(pathname), 'Cache-Control': 'no-store' });
        response.end(fixtures[pathname]);
        return;
      }
      const target = path.resolve(TOOL, '.' + pathname);
      if (!target.startsWith(TOOL + path.sep) || !fs.existsSync(target) || fs.statSync(target).isDirectory()) {
        response.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
        response.end('not found: ' + pathname);
        return;
      }
      response.writeHead(200, { 'Content-Type': contentType(target), 'Cache-Control': 'no-store' });
      response.end(fs.readFileSync(target));
    });
    server.listen(0, '127.0.0.1', () => resolve({ server, port: server.address().port }));
  });
}

function sleep(ms) { return new Promise((resolve) => setTimeout(resolve, ms)); }

async function waitForFile(file, timeoutMs) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    if (fs.existsSync(file)) {
      const text = fs.readFileSync(file, 'utf8').trim();
      if (text) return text;
    }
    await sleep(100);
  }
  throw new Error('等待 ' + file + ' 超时');
}

/** 极简 CDP 客户端：只够跑一个页面、取状态/控制台/异常/截图。 */
async function openPage(browser, url, timeoutMs = 45000, exercise) {
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'mama-structure-renderer-'));
  const args = [
    '--headless=new', '--no-sandbox', '--disable-gpu', '--enable-unsafe-swiftshader',
    '--disable-extensions', '--no-first-run', '--disable-background-networking',
    '--remote-debugging-port=0', '--remote-allow-origins=*',
    '--window-size=1280,900', '--hide-scrollbars',
    '--user-data-dir=' + profile, 'about:blank'
  ];
  const child = spawn(browser, args, { stdio: 'ignore', windowsHide: true });
  let socket = null;
  const consoleLines = [];
  const exceptions = [];
  try {
    const portAndPath = (await waitForFile(path.join(profile, 'DevToolsActivePort'), 15000)).split(/\r?\n/);
    const port = Number(portAndPath[0]);
    if (!port) throw new Error('DevToolsActivePort 无效：' + portAndPath.join('|'));

    let target = null;
    for (let attempt = 0; attempt < 50 && !target; attempt++) {
      try {
        const response = await fetch(`http://127.0.0.1:${port}/json/list`);
        const list = await response.json();
        target = list.find((item) => item.type === 'page' && item.webSocketDebuggerUrl) || null;
      } catch (ignored) {
        // Chrome 刚启动，稍后重试
      }
      if (!target) await sleep(150);
    }
    if (!target) throw new Error('找不到可用的页面 target');

    socket = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
      socket.addEventListener('open', resolve, { once: true });
      socket.addEventListener('error', () => reject(new Error('CDP WebSocket 连接失败')), { once: true });
    });
    let nextId = 1;
    const pending = new Map();
    socket.addEventListener('message', (event) => {
      let message;
      try { message = JSON.parse(typeof event.data === 'string' ? event.data : String(event.data)); } catch (ignored) { return; }
      if (message.id && pending.has(message.id)) {
        const { resolve, reject } = pending.get(message.id);
        pending.delete(message.id);
        if (message.error) reject(new Error(message.error.message || JSON.stringify(message.error)));
        else resolve(message.result);
        return;
      }
      if (message.method === 'Runtime.consoleAPICalled') {
        const text = (message.params.args || []).map((arg) => arg.value !== undefined ? arg.value : (arg.description || arg.type)).join(' ');
        if (message.params.type === 'error' || message.params.type === 'warning') consoleLines.push(`[${message.params.type}] ${text}`);
      } else if (message.method === 'Runtime.exceptionThrown') {
        const details = message.params.exceptionDetails || {};
        exceptions.push((details.exception && (details.exception.description || details.exception.value)) || details.text || '未知异常');
      }
    });
    const send = (method, params = {}) => new Promise((resolve, reject) => {
      const id = nextId++;
      pending.set(id, { resolve, reject });
      socket.send(JSON.stringify({ id, method, params }));
    });
    const evaluate = async (expression) => {
      const result = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
      if (result.exceptionDetails) throw new Error(result.exceptionDetails.text || '页面脚本求值异常');
      return result.result && result.result.value;
    };

    await send('Runtime.enable');
    await send('Page.enable');
    await send('Page.navigate', { url });
    if (exercise) return await exercise({evaluate,send,sleep,exceptions,consoleLines});
    if (url.endsWith('/tools-smoke.html')) {
      for (let i=0; i<100; i++) {
        if (await evaluate("document.getElementById('timeLabel')?.textContent==='12:00'").catch(()=>false)) break;
        await sleep(100);
      }
      const result = await evaluate(`(async()=>{
        const get=id=>document.getElementById(id);
        const open=name=>document.querySelector('[data-tool='+name+']').click();
        const frame=()=>new Promise(resolve=>requestAnimationFrame(resolve));
        const shortcuts={blocks:'B',entities:'N',light:'L',xray:'R',noclip:'G',showEnt:'V'};
        const toolButton=id=>document.querySelector('[data-tool='+id+']') || get(id);
        const sendKey=(target,key,opts={})=>target.dispatchEvent(new KeyboardEvent('keydown',{code:'Key'+key,bubbles:true,...opts}));
        for (const [id,key] of Object.entries(shortcuts)) {
          const button=toolButton(id);
          if (getComputedStyle(button,'::before').content!==JSON.stringify(key)
              || button.scrollWidth>button.clientWidth || button.scrollHeight>button.clientHeight)
            throw Error(id+' 快捷键缺失或溢出');
          for (const state of ['true','false']) {
            sendKey(document.body,key);
            sendKey(document.body,key,{repeat:true});
            if (button.getAttribute(button.dataset.tool?'aria-expanded':'aria-pressed')!==state) throw Error(key+' 无法切换 '+id);
            if (id==='showEnt' && button.textContent!==(state==='true'?'隐藏实体':'显示实体')) throw Error('实体显隐动作不符');
          }
        }
        sendKey(document.body,'B',{ctrlKey:true});
        if (!get('drawer').hidden) throw Error('占用了浏览器组合键');
        open('blocks');
        sendKey(get('lookup'),'N');
        if (get('drawerTitle').textContent!=='方块统计') throw Error('输入注册名误触快捷键');
        const stoneRow=get('results').querySelector('label');
        if (!stoneRow || !stoneRow.textContent.includes('石头') || !stoneRow.textContent.includes('Stone')
            || !stoneRow.textContent.includes('minecraft:stone')) throw Error('方块统计未显示中文、英文和注册名');
        for (const query of ['石头','Stone']) {
          get('lookup').value=query;
          get('lookup').dispatchEvent(new Event('input'));
          if (get('results').querySelectorAll('label').length!==1) throw Error('按名称搜索失败：'+query);
        }
        get('lookup').value='minecraft:stone';
        get('lookup').dispatchEvent(new Event('input'));
        get('results').querySelector('input').click();
        open('entities');
        const entityRows=get('results').querySelectorAll('label');
        const cowRow=entityRows[0];
        if (!cowRow || !cowRow.textContent.includes('牛') || !cowRow.textContent.includes('Cow')
            || !cowRow.textContent.includes('minecraft:cow')) throw Error('实体统计未显示中文、英文和注册名');
        if (entityRows.length!==2 || !entityRows[1].textContent.trim().startsWith('minecraft:painting')
            || entityRows[1].querySelector('.entry-alt'))
          throw Error('缺少译名时未只回退注册名');
        get('results').querySelector('input').click();
        get('locate').click();
        await frame();
        const located=get('focusLabel').textContent;
        get('backToScene').click();
        open('light');
        const cycle=get('cycle'), rate=get('cycleRate'), light=get('sunlight');
        if (!light.checked || cycle.checked || rate.value!=='1') throw Error('初始光照状态错误');
        const select=(id,value)=>{
          get(id).value=value;
          get(id).dispatchEvent(new Event('change'));
        };
        if (get('environment').value!=='overworld' || get('skyMode').value!=='follow'
            || get('dayControls').hidden || !get('fluidControls').hidden) throw Error('默认环境或静态结构的流体控件错误');
        for (const dimension of ['the_nether','the_end']) {
          select('environment',dimension);
          await frame();
          if (!get('dayControls').hidden) throw Error('无日月的维度仍展示时钟');
          select('skyMode','overworld');
          if (get('dayControls').hidden || get('environment').value!==dimension) throw Error('天空覆盖改变了维度');
          select('skyMode','follow');
        }
        select('environment','overworld');
        const icon=get('celestial');
        const pixel=()=>Array.from(icon.getContext('2d').getImageData(52,52,1,1).data);
        for(let i=0;icon.hidden && i<60;i++) await frame();
        const noon=pixel();
        get('hours').lastElementChild.click();
        for(let i=0;icon.hidden && i<60;i++) await frame();
        const midnight=pixel();
        const wait=ms=>new Promise(resolve=>setTimeout(resolve,ms));
        rate.value='120';
        rate.dispatchEvent(new Event('change'));
        cycle.click();
        await wait(850);
        if (!/^[1-9]\\d* FPS$/.test(get('fps').textContent)) throw Error('连续绘制未更新帧率');
        if (+get('clock').value<10 || get('dayLength').textContent!=='一昼夜 10 秒') throw Error('倍速循环未推进');
        cycle.click();
        const held=get('clock').value;
        await wait(1550);
        if (get('fps').textContent!=='— FPS') throw Error('静止后帧率未复位');
        if (get('clock').value!==held) throw Error('关闭循环后时刻仍在变化');
        cycle.click();
        get('hours').lastElementChild.click();
        if (cycle.checked) throw Error('手动调时未暂停循环');
        cycle.click();
        light.click();
        if (cycle.checked || light.checked) throw Error('关闭光照后时钟仍在运行');
        light.click();
        get('closeTool').click();
        // 模拟报告桌面指针能力的浏览器，首次真实触屏输入应切换到摇杆模式。
        get('mode').dispatchEvent(new PointerEvent('pointerdown',{pointerType:'touch',bubbles:true}));
        for (const id of Object.keys(shortcuts))
          if (getComputedStyle(toolButton(id),'::before').content!=='none') throw Error(id+' 触控时未隐藏快捷键');
        get('mode').click();
        if (getComputedStyle(get('stick')).display==='none' || getComputedStyle(get('escHint')).display!=='none') throw Error('触控模式未生效');
        if (get('flight').hidden) throw Error('缺少飞行面板');
        get('slower').click();
        if (get('resetSpeed').textContent!=='0.75×') throw Error('飞行减速未生效');
        for(let i=0;i<16;i++) get('slower').click();
        if (!get('slower').disabled || get('resetSpeed').textContent!=='0.01×') throw Error('飞行速度下限错误');
        get('resetSpeed').click();
        get('faster').click();
        if (get('resetSpeed').textContent!=='1.5×') throw Error('飞行加速未生效');
        get('resetSpeed').click();
        const gl=get('view').getContext('webgl2');
        const matrix=()=>{
          const program=gl.getParameter(gl.CURRENT_PROGRAM);
          return gl.getUniform(program,gl.getUniformLocation(program,'uVP'))[13];
        };
        const press=(id,type)=>get(id).dispatchEvent(new PointerEvent(type,{pointerType:'touch',pointerId:12,bubbles:true}));
        await frame();
        const start=matrix();
        press('rise','pointerdown');
        await frame();
        press('rise','pointercancel');
        const up=matrix();
        if (!(up<start)) throw Error('上升未移动视角');
        await frame();
        if (matrix()!==up) throw Error('取消触点后仍上升');
        press('sink','pointerdown');
        await frame();
        press('sink','pointerup');
        if (!(matrix()>up)) throw Error('下降未移动视角');
        get('mode').click();
        if (!get('flight').hidden) throw Error('轨道模式仍在显示飞行面板');
        get('mode').dispatchEvent(new PointerEvent('pointerdown',{pointerType:'mouse',bubbles:true}));
        if (getComputedStyle(get('escHint')).display==='none') throw Error('鼠标模式未恢复');
        get('xray').click();
        get('cut').value=0;
        get('cut').dispatchEvent(new Event('input'));
        await frame();
        get('clearMarks').click();
        return [located, get('timeLabel').textContent, get('finder').hidden, get('view').getContext('webgl2').getError(),noon,midnight];
      })()`);
      assert.match(result[0], /minecraft:stone/);
      assert.deepEqual(result.slice(1), ['00:00',true,0,[234,201,122,255],[12,34,56,255]]);
      return {snapshot:{status:'交互通过'},consoleLines,exceptions};
    }

    const start = Date.now();
    let snapshot = null;
    while (Date.now() - start < timeoutMs) {
      await sleep(250);
      snapshot = await evaluate(`JSON.stringify({
        status: (document.getElementById('status') || {}).textContent || '',
        render: document.body ? (document.body.dataset.render || '') : '',
        options: (document.getElementById('rows') || {}).options ? document.getElementById('rows').options.length : 0
      })`).then((text) => JSON.parse(text)).catch(() => null);
      // 等窗口加载事件 + 一轮渲染；HTML 模式没有 data-render，用状态文本判定。
      if (snapshot && (snapshot.render === 'ok' || snapshot.render === 'error' ||
        snapshot.status.includes('HTML 预览已加载') || snapshot.status.includes('失败') || snapshot.status.includes('没有可渲染'))) {
        // 再等一小会儿，确保 HUD 的二次 RAF 回报已经到达（render 会在第二次 RAF 后置位）。
        if (snapshot.render === 'ok' || snapshot.render === 'error' || snapshot.status.includes('HTML 预览已加载') ||
          snapshot.status.includes('失败') || snapshot.status.includes('没有可渲染')) break;
      }
    }
    let screenshot = null;
    if (process.env.SAVE_SHOTS) {
      try {
        const shot = await send('Page.captureScreenshot', { format: 'png' });
        const out = path.join(process.env.SAVE_SHOTS, path.basename(url.replace(/[?&]/g, '_')) + '.png');
        fs.mkdirSync(path.dirname(out), { recursive: true });
        fs.writeFileSync(out, Buffer.from(shot.data, 'base64'));
        screenshot = out;
      } catch (ignored) {}
    }
    return { snapshot, consoleLines, exceptions, screenshot };
  } finally {
    try { if (socket) socket.close(); } catch (ignored) {}
    try { child.kill(); } catch (ignored) {}
    if (process.platform === 'win32') {
      try { execFileSync('taskkill', ['/PID', String(child.pid), '/T', '/F'], { stdio: 'ignore' }); } catch (ignored) {}
    }
    await sleep(300);
    try { fs.rmSync(profile, { recursive: true, force: true }); } catch (ignored) {}
  }
}

module.exports = {openPage, findBrowser};
if (require.main === module) (async () => {
  const browser = findBrowser();
  if (!browser) {
    console.log('SKIP - 未找到 Chrome/Edge（可设置 CHROME_PATH）；浏览器冒烟测试未运行');
    return;
  }
  console.log('browser:', browser);
  const fixtures = buildFixtures();
  const blob = fs.readFileSync(path.join(__dirname, 'fixtures/the_retreat.blob.txt'), 'utf8');
  fixtures['/packed.jsonl'] = JSON.stringify({encoding:'meowarchive-v1',data:blob});
  const cavePath=path.join(REPO,'previews','terrain-deep-dark.html');
  if (fs.existsSync(cavePath)) {
    const cave=decodeLocalBlob(fs.readFileSync(cavePath,'utf8'));
    fixtures['/cave.jsonl']=JSON.stringify({encoding:'meowarchive-v1',kind:'biome',data:cave.blob});
  }
  const { server, port } = await startServer(fixtures);
  const base = `http://127.0.0.1:${port}/index.html`;
  const cases = [
    { name:'地貌分区 JSON',url:`${base}?url=/terrain.json`,expect:'渲染完成 · example:terrain',render:'ok' },
    { name:'旧版单文件方块与实体多选、定位、手动调时、透视及层切',url:`http://127.0.0.1:${port}/tools-smoke.html`,expect:'交互通过' },
    { name: '压缩 JSONL 维度', url: `${base}?url=/packed.jsonl`, expect: '渲染完成 · touhou_little_maid_spell:the_retreat', render:'ok' },
    { name: 'JSONL 现代结构（额外几何/实体贴片/画作）', url: `${base}?url=/sample-modern.jsonl&row=0`, expect: '渲染完成 · example:synthetic', render: 'ok' },
    { name: 'JSONL 旧四版结构（translucent→qAlpha、旧 9 项贴片）', url: `${base}?url=/sample-old4.jsonl&row=0`, expect: '渲染完成 · example:old4', render: 'ok' }
  ];
  if (fixtures['/cave.jsonl']) {
    cases.push({name:'压缩分区群系与地下漫游',url:`${base}?url=/cave.jsonl`,expect:'渲染完成 · minecraft:deep_dark',render:'ok'});
  }
  if (fixtures['/real.jsonl']) {
    cases.push({ name: 'JSONL 真实导出样本（the_retreat，含 motion/大量方块）', url: `${base}?url=/real.jsonl&row=0`, expect: '渲染完成 · touhou_little_maid_spell:the_retreat', render: 'ok' });
    cases.push({ name: '导出 HTML 使用统一渲染器', url: `${base}?url=/exported.html`, expect: '渲染完成 · touhou_little_maid_spell:the_retreat', render: 'ok' });
  }
  cases.push({ name: '旧四版自包含 HTML（无 #blob）直接显示', url: `${base}?url=/legacy-preview.html`, expect: 'HTML 预览已加载', render: null });
  let failures = 0;
  try {
    for (const item of cases) {
      let result;
      try {
        result = await openPage(browser, item.url);
        const snapshot = result.snapshot || { status: '', render: '' };
        assert.equal(snapshot.status.length > 0, true, '页面状态为空');
        if (item.render) assert.equal(snapshot.render, item.render, `data-render=${snapshot.render}，状态：${snapshot.status}`);
        assert.ok(snapshot.status.includes(item.expect), `状态文本不符：期望包含「${item.expect}」，实际「${snapshot.status}」`);
        if (result.exceptions.length) assert.fail('页面异常：' + result.exceptions.join(' | '));
        console.log('ok - ' + item.name + '（' + snapshot.status + '）' + (result.screenshot ? ' [截图 ' + result.screenshot + ']' : ''));
        if (result.consoleLines.length) console.log('  console: ' + result.consoleLines.slice(0, 3).join(' ; '));
      } catch (error) {
        failures++;
        console.error('FAIL - ' + item.name);
        console.error('  ' + (error && error.message || error));
        if (result) {
          console.error('  snapshot: ' + JSON.stringify(result.snapshot));
          if (result.exceptions.length) console.error('  exceptions: ' + result.exceptions.join(' | '));
          if (result.consoleLines.length) console.error('  console: ' + result.consoleLines.join(' | '));
        }
      }
    }
  } finally {
    server.close();
  }
  if (failures) {
    console.error(`\n浏览器冒烟测试失败：${failures}/${cases.length}`);
    process.exitCode = 1;
  } else {
    console.log(`\n浏览器冒烟测试全部通过：${cases.length}/${cases.length}`);
  }
})().catch((error) => {
  console.error(error && error.stack || error);
  process.exitCode = 1;
});
