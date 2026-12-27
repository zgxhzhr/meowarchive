# MeowArchive 结构预览统一渲染器（方案 A）

消费方只集成**一套渲染器**（`assets/`）即可显示 MeowArchive 各版本导出的结构预览：

| 输入 | 支持的导出版本 | 路径 |
|---|---|---|
| `#blob` 数据段（导出的 `.html`） | **1.14.4–26.4** | 直接 `decodeStructure` → `renderStructure`，无需适配 |
| `<ns>_structures.jsonl` / `structures/*.json` | **1.7.10–26.4（全部 27 版）** | `structure-model.js` 自动识别行格式，按需加载模型 |
| 自包含预览 HTML（含 `#blob` 的现代页、旧四版页） | 全部 | 直接打开或 `iframe.srcdoc` 显示 |

> 1.14.4–26.4 的渲染资源同源（`codec.js`/`motion.js`/`preview.css`/`preview.html` 在 1.14.4–26.4 逐字节一致；`viewer.js` 在 1.15.2–26.4 逐字节一致，1.14.4 只差贴片绘制实现、数据格式相同）。旧四版（1.7.10–1.13.2）的数据模型与 1.14.4+ 的 plain JSON 同构，由适配层归一化后交给同一个现代 `renderStructure`。

## 目录

```
tools/structure-renderer/
├─ assets/                 # 现代统一渲染器（与 1.21.1 逐字节一致，1.15.2–26.4 同源）
│  ├─ preview.html         # 页面模板（{{STYLE}}/{{CODEC}}/{{VIEWER}}/{{DATA}}）
│  ├─ preview.css
│  ├─ codec.js             # decodeStructure(#blob) → { model, texture }
│  ├─ motion.js            # 动态预览（贴图帧/流体/刷怪笼）；没有 motion 的结构不会调用
│  └─ viewer.js            # renderStructure(model, texture)
├─ structure-model.js      # JSONL/JSON → 统一模型/贴图的适配层（浏览器 + Node 通用）
├─ index.html              # 本地演示/调试页（选择 JSONL/JSON/HTML，或 ?url=...&row=N 深链）
└─ test/
   ├─ run-tests.cjs        # 离线单测（Node 18+；无需浏览器）
   ├─ browser-test.cjs     # 无头 Chrome/Edge 冒烟测试（CDP；真实调用 renderStructure）
   ├─ helpers.cjs          # 测试 PNG 编码/合成 fixture/真实样本反推
   └─ fixtures/the_retreat.blob.txt   # 真实 1.21.1 导出样本数据段（测试用）
```

## 快速集成

### 1. 页面骨架（每页一个预览）

`renderStructure(model, texture)` 依赖 `assets/preview.html` 里的控件 ID 与 WebGL2，设计为每页初始化一个预览。可以直接把 `preview.html` 当模板，替换占位符：

```js
const html = previewTemplate
  .replace('{{STYLE}}', previewCss)
  .replace('{{CODEC}}', codecJs)
  .replace('{{VIEWER}}', motionJs + '\n' + viewerJs)
  .replace('{{DATA}}', blobText); // 只有 blob 路径需要；数据首尾空白是数据，不能 trim()
```

如果你已有自己的站点，也可以保留 `preview.html` 的 DOM 结构 / `preview.css` / `viewer.js` 即可；`viewer.js` 依赖的控件 ID 见 `assets/preview.html`。

### 压缩 JSONL 与旧数据共存

`encoding` 等于 `meowarchive-v1` 的行在 `structure`（结构）或 `data`（群系、维度）内保存完整的 HTML 数据段。无编码标志的旧记录继续使用对象。不要根据游戏版本猜格式。展示列表时只取外层名称和注册名，点击目标条目后再解码。空对象和未知编码的行不会进入预览列表。

浏览器请先加载 `assets/codec.js`。使用模块或 Node 时可把解码函数作为第二个参数传给 `decodeStructureJson(payload, decodeStructure)`。传入 JSON 解析后的原字符串，保留所有首尾空白。单条压缩数据不能直接传给只处理普通对象的 `modelFromStructure`。

通过 HTTP 使用演示页时，带 `#blob` 的现代 HTML 会提取原数据并使用当前渲染器，旧导出页也能获得玻璃接缝修复。透明玻璃块和染色窗格现在只移除同材质、接触范围一致的内部面。贴图本身的边框仍然可见。没有 `#blob` 的旧 HTML 继续用内联渲染器。

### 2. 渲染 JSONL 里的结构（全部版本）

```html
<script src="structure-model.js"></script>
<script>
  // 假设 DOM 已按 assets/preview.html 搭好，且 codec.js/motion.js/viewer.js 已加载
  const rows = MeowArchiveStructure.rowsFromText(jsonlText);   // 也支持单个 structure .json
  const row = rows.find((item) => MeowArchiveStructure.hasStructureData(item)); // 跳过失败/空占位行
  const payload = MeowArchiveStructure.structureOfRow(row);
  const { model, texture } = await MeowArchiveStructure.decodeStructureJson(payload);
  renderStructure(model, texture);
</script>
```

`decodeStructureJson` 返回的 `{model, texture}` 与 `decodeStructure(#blob)` 同形：
- `model`：`{...meta, states, grid, instances, hidden, blockCount}`；`blocks`/`atlasImage` 已移除；`extra`/`extraAlpha`/`entityExtra`/`entityAlpha` 为 `Float32Array`（空则省略）；`states[].q` 为 `Float32Array`、`states[].qAlpha` 为数字数组（与打包解码结果一致）。
- `texture`：RGBA `Uint8Array`，长度 `model.atlas.w * model.atlas.h * 4`。

> 如果站点已经有 `#blob`（HTML 导出或 `StructureHtmlPacker.pack(model, texture)` 的结果），直接用 `assets/codec.js` 的 `decodeStructure(blobText)` 即可，不必经过 JSON 适配层；`#blob` 文本务必原样 UTF-8 传递、不要 `trim()`。

### 3. 直接显示导出的 HTML

现代（1.14.4–26.4）和旧四版（1.7.10–1.13.2）导出的 `.html` 都是自包含页面，直接分发 / `iframe.srcdoc` 即可；它们各自内联对应版本的渲染器。直接用 file 协议打开演示页时，HTML 采用自带渲染器。使用统一渲染器请通过 HTTP 打开。

## `structure-model.js` API

| 函数 | 说明 |
|---|---|
| `modelFromStructure(structure)` | 同步纯逻辑：JSON → 统一 `model`（不碰 `atlasImage`、无 DOM 依赖）。不修改入参。缺字段/尺寸非法抛 `Error`。 |
| `decodeStructureJson(structure)` | 异步读取普通模型或压缩字符串，返回 `{model, texture}`。 |
| `decodeAtlasImage(dataUrl, width, height)` | 异步：PNG data URL → RGBA `Uint8Array`，并核对尺寸与 `atlas` 一致。 |
| `parseStructuresJsonl(text)` | 逐行解析 JSONL（空行忽略；坏行报行号）。 |
| `rowsFromText(text)` | 自动识别 JSONL / 单个完整结构 `.json` / 单行包装对象，返回行数组。 |
| `structureOfRow(row)` | 取模型对象或压缩字符串。`row.structure`（结构 JSONL）或 `row.data`（群系/维度 JSONL）。 |
| `hasStructureData(row)` | 是否有可渲染模型（失败/空占位 `structure: {}` 返回 `false`）。 |
| `extractBlobFromHtml(html)` | 提取 `#blob` 的 `textContent`（保留首尾空白）；旧四版 HTML 返回 `null`。 |

浏览器全局名 `MeowArchiveStructure`，Node 下 `require()` 得到同一组函数。

## 适配规则（各版本差异）

1. **旧四版半透明**：1.7.10–1.13.2 只有 `states[].translucent` + `q`（整状态走透明 pass），没有 `qAlpha`。适配层把 `translucent: true` 状态的 `q` 移入 `qAlpha`、`q` 清空，现代 viewer 的透明 pass 行为才一致。
   - 判定为旧四版：根 JSON **没有** `extra`/`entityExtra` 键（旧四版不写，现代数据在没有附加几何时也可能省略）。现代数据即使是半透明状态也原样保留 `q`/`qAlpha`。
2. **旧四版缺项**：没有 `extra`/`extraAlpha`/`entityExtra`/`entityAlpha`、没有 `motion`、没有三维实体（只有 `entitySprites` 贴片）；适配层补空/保持缺省，viewer 对空数组有保护。旧四版不会凭空产生动画与三维实体。
3. **旧 9 项贴片（1.14.4 对齐前 / 旧四版旧数据）**：`entitySprites` 每项 `[x,y,z,w,h,u0,v0,u1,v1]` 没有第 10 项常显标记。适配层按 `entities` 里 `type === 'minecraft:painting'` 且 `pos` 与贴片 `[x,y,z]` 相同的画作补 `[9] = true`，使关闭「生物」时画作仍显示；普通贴片保持 9 项。
4. **旧数据无 `box`**：`entities[].box` 缺失时 viewer 自身有 `legacyBounds` 兜底（旧四版 HTML 同样逻辑）；新导出都有 `box`。
5. **`blocks` → `grid`/`instances`/`hidden`**：五元组 `[x,y,z,state,(hidden)]`；`hidden` 格在 `grid` 写成 `state + states.length` 并记入 `hidden`，与 `codec.js` 解码一致。`blockCount` 按 `blocks` 条数补齐（HUD 用）。
6. **贴图**：`atlasImage` 是 PNG data URL（Java ImageIO 输出，8 位 RGBA）。适配层用纯 JS 解 PNG（`DecompressionStream('deflate')` + 0–4 行过滤器反滤波；支持灰度/RGB/索引/RGBA，8 位非隔行），不依赖 canvas；PNG 更高位深/隔行等特殊情况回退 `createImageBitmap`/`Image` canvas 路径。尺寸必须等于 `atlas.w × atlas.h`。
7. **元数据**：`row.structure` 或 `structures/<path>.json` 里含完整模型 + `atlasImage`；`exporterVersion` 是模组版本号（各 MC 版本可能相同，如 `2.6.0`），**不能**用来判断 MC 版本；用 `extra`/`entityExtra` 是否存在区分旧四版即可。`motion`（动态预览）随结构存在时 viewer 自动启用，`motion.js` 可始终加载（无 `motion` 时不会启动）。

## 本地演示页

`index.html` 通过 `fetch` 读取 `assets/`，需经本地 HTTP 服务打开（直接双击 `file://` 不行）：

```powershell
# 仓库根目录（或 tools/structure-renderer 目录内）任选其一
python -m http.server 8000
# 然后打开 http://127.0.0.1:8000/tools/structure-renderer/index.html
```

- 选择/拖入 `_structures.jsonl`、单个结构 `.json` 或导出 HTML；JSONL 列表自动跳过失败/空占位行。
- 深链：`index.html?url=/path/to/file.jsonl&row=0`（`row` 是可预览条目的下标），供脚本/测试自动加载；路径可为同源相对 URL。
- JSON 条目通过 `assets/preview.html` 模板 + 内联 `viewer.js`/`motion.js`/`structure-model.js` 在 `iframe` 里渲染；带 #blob 的现代 HTML 也走统一渲染器。渲染结果通过 `postMessage` 回报到 `#status`。

## 测试

```powershell
node tools/structure-renderer/test/run-tests.cjs
node tools/structure-renderer/test/browser-test.cjs
```

- `run-tests.cjs`（Node 18+，离线）：
  - `assets/` 与 `1.21.1`、`26.4` 参考资源逐字节一致（漂移会失败，提醒重新复制）；
  - 真实 `#blob` 样本（`fixtures/the_retreat.blob.txt`）`decodeStructure` ↔ `modelFromStructure(反推 JSON)` 模型逐字段一致、PNG 贴图逐字节一致；
  - 若本地存在 `previews/*.html`，额外对所有带 `#blob` 的真实样本（含额外几何、实体、motion）做同样往返；
  - 合成现代 fixture（额外几何/实体贴片/画作/隐藏格/半透明）与 1.14.4 形态（现代 `q`/`qAlpha` 不迁移、旧 9 项贴片补 `[9]`）；
  - 旧四版形态（无 `extra*`、`translucent` q→qAlpha、无 `box`、旧 9 项贴片）；
  - JSONL/JSON/HTML 读取、空占位跳过、错误提示；非法输入/尺寸不符/非 PNG 报错。
- `browser-test.cjs`（需要 Chrome 或 Edge；可用 `CHROME_PATH` 指定；未找到时 `SKIP`）：
  - 启动本地 HTTP 服务 + 无头浏览器，通过 DevTools 协议真实打开 `index.html`；
  - 覆盖：现代合成 JSONL、旧四版合成 JSONL、真实 `the_retreat` JSONL（motion/2.9 万方块）、现代导出 HTML 重绘和压缩 JSONL、旧四版风格自包含 HTML；
  - 断言页面 `data-render="ok"`、状态文本（HUD 中的结构 ID / 尺寸 / 方块数）且无未捕获异常；`SAVE_SHOTS=<目录>` 可保存截图。

本次提交前实测：`run-tests.cjs` 8/8 通过；`browser-test.cjs` 5/5 通过（Chrome headless + SwiftShader；真实 `the_retreat` 样本实际渲染出 32×48×32 结构）。

## 限制与说明

- 本目录是**消费方参考实现 + 演示**，不参与各 MC 版本导出器的构建；`assets/` 从 `1.21.1/common/src/main/resources/meowarchive/structure/` 复制（1.15.2–26.4 同 hash）。上游若更新 `viewer.js`/`codec.js`/模板，需要重新复制并重跑测试（`run-tests.cjs` 会提示不一致）。
- 1.14.4 的旧 `viewer.js`（独立贴片 VAO + 旧 9 项 `decorationKeys` 兜底）未合并进统一 `viewer.js`；统一用现代 `viewer.js`。本适配层已把旧 9 项画作贴片补成 `[9]=true`，覆盖该差异；1.14.4 旧导出数据若 `box` 来自旧的方块尺寸、画作未带 `[9]`，拾取/常显以导出数据为准，重新导出即一致。
- 旧四版旧数据的 `entitySprites`/`box` 语义由适配层归一化；仓库测试用合成旧格式样本，另已用 1.7.10 的选区、群系及维度 JSONL 在浏览器中验证。
- 未在游戏客户端做端到端导出→渲染验收；异步/GL/驱动差异以离线单测与无头浏览器冒烟为准。
- `renderStructure` 每次页面初始化一个预览；批量列表页建议每条开独立页面/iframe（本演示即如此），或按 README 的 `#blob` 复用方式在 `renderStructure` 前自行重建页面。
