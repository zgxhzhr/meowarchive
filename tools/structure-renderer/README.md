# MeowArchive 结构预览统一渲染器（方案 A）

消费方只集成**一套渲染器**（`assets/`）即可显示 MeowArchive 各版本导出的结构预览：

| 输入 | 支持的导出版本 | 路径 |
|---|---|---|
| `#blob` 数据段（导出的 `.html`） | **1.14.4–26.4** | 直接 `decodeStructure` → `renderStructure`，无需适配 |
| `<ns>_structures.jsonl` / `structures/*.json` | **1.7.10–26.4（全部 27 版）** | `structure-model.js` 自动识别行格式，按需加载模型 |
| 自包含预览 HTML（含 `#blob` 的现代页、旧四版页） | 全部 | 直接打开或 `iframe.srcdoc` 显示 |

> 1.14.4–26.4 的渲染资源同源（`codec.js`/`motion.js`/`preview.css`/`preview.html` 在 1.14.4–26.4 逐字节一致；`viewer.js` 在 1.15.2–26.4 逐字节一致，1.14.4 只差贴片绘制实现、数据格式相同）。旧四版（1.7.10–1.13.2）的数据模型与 1.14.4+ 的 plain JSON 同构，由适配层归一化后交给同一个现代 `renderStructure`。

## 升级与操作

群系与维度支持地表沙盘和地下漫游。站点请同时更新 `structure-model.js`、`assets/` 和后端 `MeowArchiveDecoder.php`，并刷新缓存。先加载 `codec.js`、`motion.js`、`terrain.js`，再加载 `viewer.js`。已有单文件 HTML 仍可独立打开。

JSONL 外层沿用 `meowarchive-v1`。内部编码 0 和 12 保持兼容，13 用于分区地貌。分区 JSON 使用 `terrainTiles`，保留方块位置、隐藏标记和状态。PHP 提取名称和数量时优先调用 `metadata`，保存时保留原始字符串。解码后的地貌模型使用 `grid` 和 `terrainCounts`，各状态的 `instances` 为空，预览器按视野生成网格。普通结构继续使用 `blocks`。

- 右上角的方块和实体列表按注册名合并状态，按数量降序排列。名称优先显示中文，其次英文，最后注册名；中英文名与注册名均可搜索，支持部分匹配，完整匹配或唯一匹配时可用回车切换勾选。方块按占用格统计，包括只记录额外模型的格子。容器根据常见注册名及物品栏、战利品表字段推断，模组自定义存储可能无法识别。
- 勾选方块显示金色框，勾选实体显示青色框。两者可以同时穿墙显示，独立于透视开关。触摸设备共用 512 个标记，其他设备共用 2048 个。超出剩余额度的条目仍显示数量。定位逐个切换目标，必要时显示全部楼层。返回可恢复原取景和层切高度。
- 环境光照默认开启，初始时刻为正午。日月循环默认关闭，可选 0.25× 至 120×，1× 时主世界一昼夜为 20 分钟。模型含 `sky.profile` 时默认跟随来源维度，按 `periodTicks` 和每秒 20 刻换算周期，固定天空（0 刻）不自动循环。可手动切换回原版环境。采样基于代表群系的晴天属性，无法重放模组自定义绘制代码。旧模型沿用原有预设。
- 预览器在 `sky.profile.aurora` 为 `true` 时绘制动态极光，P 键暂停。26.3 支持资源包在 `assets/<命名空间>/meowarchive/sky_effects/aurora.json` 声明群系白名单，如 `{"biomes":["example:ice_fields"]}`。NeoForge 还识别带 `shaders/**/aurora.fsh` 且同名模组的 `<模组ID>-client.toml` 声明了 `auroraBiomes`、`aurora_biomes` 或 `aurora.biomes` 的情形。只判断代表群系，预览器不执行第三方着色器。切到后台时暂停计时。手动设定时刻会暂停循环，关闭环境光照可恢复导出原色。材质动画的播放开关独立。天空、方向光和基于实心列顶高度的遮光是预览近似，未模拟游戏内逐格光照传播。
- 触屏识别结合设备和实际输入。在桌面模式下首次触摸也会显示触控操作，进入自由视角后可用摇杆。混合设备使用鼠标时可切回鼠标模式。高分屏手机查看大结构时限制渲染像素量，移动时进一步降低分辨率，停止后恢复。
- 触屏自由视角下，左边摇杆移动，右边按住上升或下降，可同时操作。按减号和加号调整飞行速度，范围 0.01× 到 8×，点中间的倍率恢复 1×。飞行速度和日月循环速度彼此独立。
- 关闭穿墙时，玻璃板、门、活板门、栅栏门及标记为半透明的状态仍可通过。1.14.4 及以上的新导出通过可选的 `states[].collision` 记录相机碰撞范围。值为 `true` 表示完整方块，空数组表示可通过，扁平数组每六个数依次为方块局部坐标的最小 x、y、z 和最大 x、y、z。每种状态取结构中首次出现的位置采样一次。依赖具体位置或方块实体的模型可能有偏差。旧数据或查询失败时按模型外框估算，无法恢复外框内部的空隙。拾取和高亮不受通行规则影响。
- 新导出可带可选的 `model.sky.sun` 和 `model.sky.moon`，均为当前客户端资源包的 PNG data URL。月亮支持独立满月和旧版 4×2 月相图，取左上角满月。单张 PNG 超过 1 MiB 或缺失时跳过该贴图。旧数据在新版预览器中使用简化方形天体。网站若有自己的贴图，可在调用 `renderStructure(model, texture)` 前补充这两个字段。无需改动解码器，站点的图片策略需允许 `data:`。
- 开启光照时，预览器按方块状态的 `emission`（0 至 15）生成局部照明。新快照的显式零值会覆盖旧版推断。可选的 `lightBlock` 是光线穿入该格时的衰减等级，至少衰减一级。可选的 `lightFaces` 按下、上、北、南、西、东依次使用第 0 至 5 位表示完整遮光面。保留 `states[]` 的扩展字段即可，JSONL 解码方式不变。
- 每种状态采样一次。旧快照缺少发光数据时只能按常见原版注册名和属性估算，模组光源建议重新导出。较老的游戏版本可能只提供方块级发光值。依赖位置、方块实体或时间的动态发光效果无法完全还原。
- 预览器在本地沿六个方向传播方块光，同一格取最亮值。亮度纹理只在首次启用光照时生成，不写入导出文件。透视、剖切、日月变化沿用完整结构的方块光。超出设备三维纹理限制或 16777216 个光照采样点时降低光照分辨率。
- 透视省略同注册名完整不透明立方体之间的面，保留异种材料交界。剖切复用外露面，只扫描当前切面补顶。玻璃、树叶、流体和非完整模型保留各自路径。

## 目录

```
tools/structure-renderer/
├─ assets/                 # 现代统一渲染器（基础资源与 1.21.1 一致，terrain.js 与 1.20.1 一致）
│  ├─ preview.html         # 页面模板（{{STYLE}}/{{CODEC}}/{{VIEWER}}/{{DATA}}）
│  ├─ preview.css
│  ├─ codec.js             # decodeStructure(#blob) → { model, texture }
│  ├─ motion.js            # 动态预览（贴图帧/流体/刷怪笼）；没有 motion 的结构不会调用
│  ├─ terrain.js           # 地貌分区、取景和可见网格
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

如果你已有自己的站点，请使用 `preview.html` 的 DOM 结构和 `preview.css`，按上述顺序加载脚本；`viewer.js` 依赖的控件 ID 见 `assets/preview.html`。

### 压缩 JSONL 与旧数据共存

`encoding` 等于 `meowarchive-v1` 的行在 `structure`（结构）或 `data`（群系、维度）内保存完整的 HTML 数据段。无编码标志的旧记录继续使用对象。不要根据游戏版本猜格式。展示列表时只取外层名称和注册名，点击目标条目后再解码。空对象和未知编码的行不会进入预览列表。

浏览器请先加载 `assets/codec.js`。使用模块或 Node 时可把解码函数作为第二个参数传给 `decodeStructureJson(payload, decodeStructure)`。传入 JSON 解析后的原字符串，保留所有首尾空白。单条压缩数据不能直接传给只处理普通对象的 `modelFromStructure`。

通过 HTTP 使用演示页时，带 `#blob` 的现代 HTML 会提取原数据并使用当前渲染器，旧导出页也能获得玻璃接缝修复。透明玻璃块和染色窗格现在只移除同材质、接触范围一致的内部面。贴图本身的边框仍然可见。没有 `#blob` 的旧 HTML 继续用内联渲染器。

### 2. 渲染 JSONL 里的结构（全部版本）

```html
<script src="structure-model.js"></script>
<script>
  // 假设 DOM 已按 assets/preview.html 搭好，且 codec.js/motion.js/terrain.js/viewer.js 已加载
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
- JSON 条目通过 `assets/preview.html` 模板 + 内联 `codec.js`/`motion.js`/`terrain.js`/`viewer.js`/`structure-model.js` 在 `iframe` 里渲染；带 #blob 的现代 HTML 也走统一渲染器。渲染结果通过 `postMessage` 回报到 `#status`。

## 测试

```powershell
node tools/structure-renderer/test/run-tests.cjs
node tools/structure-renderer/test/browser-test.cjs
```

- `run-tests.cjs`（Node 18+，离线）：
  - `assets/` 基础资源与 `1.21.1`、`26.4` 逐字节一致，`terrain.js` 与 `1.20.1` 一致（漂移会失败，提醒重新复制）；
  - 真实 `#blob` 样本（`fixtures/the_retreat.blob.txt`）`decodeStructure` ↔ `modelFromStructure(反推 JSON)` 模型逐字段一致、PNG 贴图逐字节一致；
  - 若本地存在 `previews/*.html`，额外对所有带 `#blob` 的真实样本（含额外几何、实体、motion）做同样往返；
  - 合成现代 fixture（额外几何/实体贴片/画作/隐藏格/半透明）与 1.14.4 形态（现代 `q`/`qAlpha` 不迁移、旧 9 项贴片补 `[9]`）；
  - 旧四版形态（无 `extra*`、`translucent` q→qAlpha、无 `box`、旧 9 项贴片）；
  - JSONL/JSON/HTML 读取、空占位跳过、错误提示；非法输入/尺寸不符/非 PNG 报错。
- `browser-test.cjs`（需要 Chrome 或 Edge；可用 `CHROME_PATH` 指定；未找到时 `SKIP`）：
  - 启动本地 HTTP 服务 + 无头浏览器，通过 DevTools 协议真实打开 `index.html`；
  - 覆盖：现代合成 JSONL、旧四版合成 JSONL、真实 `the_retreat` JSONL（motion/2.9 万方块）、现代导出 HTML 重绘和压缩 JSONL、旧四版风格自包含 HTML；
  - 断言页面 `data-render="ok"`、状态文本（HUD 中的结构 ID / 尺寸 / 方块数）且无未捕获异常；`SAVE_SHOTS=<目录>` 可保存截图。

在完整源码仓库中，更新统一资源后运行 `node tools/structure-renderer/sync-legacy.cjs` 生成 1.7.10 至 1.13.2 的四份单文件模板。加 `--check` 仅检查同步状态。旧版仍使用原有 Java 数据表达式和 PNG 图集，无需运行时安装 Node。此步骤只面向模组维护者，网站部署无需执行。

## 限制与说明

- 本目录是**消费方参考实现 + 演示**，不参与各 MC 版本导出器的构建；基础资源来自 `1.21.1/common/src/main/resources/meowarchive/structure/`。`assets/terrain.js` 来自 `1.20.1` 同一路径，更新时需单独同步。上游若更新 `viewer.js`/`codec.js`/模板，需要重新复制并重跑测试（`run-tests.cjs` 会提示不一致）。
- 1.14.4 的旧 `viewer.js`（独立贴片 VAO + 旧 9 项 `decorationKeys` 兜底）未合并进统一 `viewer.js`；统一用现代 `viewer.js`。本适配层已把旧 9 项画作贴片补成 `[9]=true`，覆盖该差异；1.14.4 旧导出数据若 `box` 来自旧的方块尺寸、画作未带 `[9]`，拾取/常显以导出数据为准，重新导出即一致。
- 旧四版旧数据的 `entitySprites`/`box` 语义由适配层归一化；仓库测试用合成旧格式样本，另已用 1.7.10 的选区、群系及维度 JSONL 在浏览器中验证。
- 未在游戏客户端做端到端导出→渲染验收；异步/GL/驱动差异以离线单测与无头浏览器冒烟为准。
- `renderStructure` 每次页面初始化一个预览；批量列表页建议每条开独立页面/iframe（本演示即如此），或按 README 的 `#blob` 复用方式在 `renderStructure` 前自行重建页面。
