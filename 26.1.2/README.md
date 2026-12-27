# Meow Archive Exporter

Minecraft **26.1.2 / Fabric 与 NeoForge** 模组：在游戏内导出物品、方块、实体、BUFF/DEBUFF、流体的图标与数据，JSON 字段按模组资料页展示需要导出。导出功能只在客户端运行；因为模组注册了物品「喵呜机」，它不是纯客户端模组。

Mozilla Public License 2.0（MPL-2.0）。

## 功能

- 物品 / 方块（BlockItem）图标：32×32、128×128，GUI 内真实渲染
- 实体图标：默认「虚空生成」渲染（在专用虚空维度真实生成实体，等客户端同步后用单实体渲染逻辑出图，采用斜俯视角），可切换为离屏渲染；失败/空白会标记
- 虚空生成会临时移动玩家并在结束后还原；对拒绝原版朝向字段的实体自动回退默认视角
- 无名字且分类为 MISC 的技术性实体固定跳过，不写入 JSON（不提供界面开关）
- BUFF / DEBUFF 图标：直接读取 `textures/mob_effect/<id>.png` 原图，NEAREST 放大，并校验颜色数
- 物品 `<ns>/<ns>_items.json`、实体 `<ns>/<ns>_entities.json` 为每行一条的 JSON
- 物品 / 方块变体：从创造物品栏分类与搜索栏抓取真实 ItemStack，先按组件去重，再按真实图标筛选搜索栏补充项，每个变体一行 JSONL；`registerName` 可直接用于 `/give`
- 结构 / 群系 / 维度：导出定义、结构与地形切片并生成独立 3D 预览 HTML；失败条目写入对应 JSONL 占位行（1.7.10~1.13.2 群系/维度切片按特征合成，1.14.4+ 为真实地表切片）
- 效果 `<ns>/<ns>_effects.json` 为缩进的 JSON 数组，字段见 `docs/export-json.md`
- 物品 / 方块 / 流体图标统一成对输出：检测到动画纹理时只输出 128 / 32 一对动图；没有动画时只输出 128 / 32 一对静态 PNG；同一尺寸不会同时保留两种形态，重新导出会清理旧的重复文件
- 批量流体图标默认在关键帧间补帧，包含末帧到首帧的过渡。GIF 和 WebP 都沿用原始循环时长，通常平均每秒 40 帧。相同帧会合并，长动画会减少补帧。静态贴图仍输出 PNG。
- 流体 `<ns>/<ns>_fluids.json` 为本仓库扩展：只导 source 流体；主图标与小图标同源：静止贴图优先（自动取动画首帧），缺失时退回桶物品；大图标按源纹理原生尺寸渲染；有动画纹理时只输出一对动图（128/32），无动画时只输出一对静态 PNG（128/32），重新导出会清理旧的重复 `_still`/异形态文件；药水等带数据组件的流体按实际外观（贴图与着色）去重后每类各出一行，`variant` 记录组件 SNBT
- 配方 `<ns>/<ns>_recipes.json`（JSONL）与 `<ns>/<ns>_guis.json`（GUI 底图与变体）：仅在 NeoForge 端、且安装了配套的 JEI 时可用，详见「配方导出」
- 预览页 `<ns>/preview.html`：单文件、图标内嵌，可筛选/搜索，点卡片复制注册名；配方另有 `<ns>_recipes_preview.html`
- 失败、无可见模型与可疑条目写入 `failures.txt`，`status.json` 同步列出注册名与原因
- 进度、日志、错误都在界面内显示

## 使用

1. 把 jar 放进 `mods/`。Fabric 端需要 Fabric API，NeoForge 端无需额外前置。
2. 进入一个世界。
3. 输入 `/meowarchive` 或手持喵呜机右键打开导出器。
4. 左侧点选命名空间；右侧选择模式、类型、尺寸。
5. 点「开始导出」。导出期间会自动放开鼠标，不会把光标锁在窗口里。

### 四种模式

| 模式 | 行为 |
|---|---|
| 完整导出（JSON + 图标） | 渲染图标、写 `<namespace>/icons` PNG，并写出 JSON |
| 只导出 JSON | 不写 PNG/WebP 文件；图标仍会按 32/128 渲染，并以 base64 内嵌到 JSON 的图标字段，同时生成预览页 |
| 只导出图标 | 只写 `<namespace>/icons` PNG，不写 JSON |
| 导出单个图标 | 打开条目搜索列表，选一个物品/实体/效果/流体，只导它的图 |

### 结构、群系与维度

- 导出界面右侧可勾选「结构」「群系」「维度」；它们在图标 / JSON 导出后接着执行，进度与失败明细独立显示。
- 结构：导出世界生成结构、裸模板、拼图结构与追加部件，生成 `structures/<path>.html` 三维预览；整体结构按注册表和当前数据包中的 `worldgen/structure/*.json` 取并集，条件未满足的结构也会尝试读取模板并输出局部预览，整体生成失败时尝试按模板合成，失败条目写入 `<ns>_structures.jsonl` 占位行。来源字段见 [`docs/export-json.md`](docs/export-json.md)。
- 群系：优先采样实际维度，再尝试使用原版主世界类型的独立采样维度及镜像。未取得地表时，按目标群系在内存生成噪声与地表，失败再尝试按定义生成参考图。超平坦存档无需额外设置。
- 维度：合并维度注册表、存档维度表与服务端已加载维度，按 ID 去重并排除内部采样维度。切片取自目标维度的 2×2 区块。对未加载或未取得地表的噪声维度，尝试按原群系源和噪声设置在内存重建。
- 1.7.10~1.13.2 没有数据驱动群系/维度定义，地形切片按群系表层方块或维度特征合成。

每个结构预览只需复制对应的一个 HTML 文件，图片、脚本、样式都在文件里。画作作为固定装饰默认显示，生物开关不会隐藏画作。已导出的旧页面需要重新生成。

#### 结构动态预览

导出时会自动收集结构中的动画和流体，无需启动参数或配置。双击单文件 HTML 即可离线播放。点击左上角「暂停动画」可定格查看，点击「继续播放」从原处恢复。暂停只影响当前页面，刷新后会从导出时的状态重新播放。没有动态内容的结构会省略动画数据、播放脚本和按钮。

- 方块贴图按资源包 `.png.mcmeta` 中的帧序、时长和插值设置播放。
- 水和岩浆在结构边界内按主世界规则模拟流动，气泡柱会产生粒子。
- 普通刷怪笼和试炼刷怪笼按各自的生成数据展示生物，笼内模型根据冷却时间与状态旋转。隐藏「生物」不会隐藏笼内模型。

预览不会修改存档，拾取仍显示导出时的方块。当前未模拟水火反应、方块破坏、红石更新和模组自定义渲染逻辑。旧文件需要重新导出才能包含新增动画。

#### 在网站复用结构预览

结构、群系、维度和选区预览仍可离线打开。页面中只有 `#blob` 存放压缩数据，内容为模型与纹理共用的一个数据段。页面布局、样式和脚本按原文内联，保留注释。含动态内容的独立结构 JSON 会增加 `motion` 字段。网站复用动态预览时需要同时加载 `motion.js`。

网页源码放在 [common/src/main/resources/meowarchive/structure](common/src/main/resources/meowarchive/structure/)。修改布局和样式时编辑 `preview.html`、`preview.css`，修改渲染与交互时编辑 `viewer.js`。二进制格式的读写分别在 `codec.js` 和 `StructureHtmlPacker.java`。方块由 `StructureBlocks.java` 按层或按列编码，站点需同步使用能识别编码 0 和 12 的解码器。

网站可以复用一份页面控件、样式与脚本。每个结构只需传输 `StructureHtmlPacker.pack(model, texture)` 返回的字符串，也可以从导出的 HTML 中读取 `document.getElementById('blob').textContent`。请按 UTF-8 原样传递，首尾空白也是数据，不能调用 `trim()`。

```js
// packedText 是单个结构的数据段。解码不需要 DOM 或 WebGL。
const { model, texture } = decodeStructure(packedText);
// texture 是 RGBA 字节数组，尺寸为 model.atlas.w × model.atlas.h。
renderStructure(model, texture);
```

`renderStructure` 依赖模板中的控件 ID 和 WebGL2，当前用于每页初始化一个预览。上传显存后会释放部分模型数组，需要重复使用时请保留原始数据段。

### 图标文件与断点续跑

同批导出时，多个种类、流体变体或带子目录的注册名可能对应同一个图标文件名。发生冲突时，基础物品优先沿用旧文件名，其他条目用 `~` 区分路径和种类。断点续跑会重新生成同批次有歧义的图标，跳过尺寸不符或明显损坏的缓存。读取缓存不会删除已有文件。

### 物品去重

导出器在同一轮、同一输出命名空间内合并注册表、创造栏和外部数据包物品。物品及其有效组件完全相同才合并，忽略堆叠数量。名称、模型、药水内容等组件不同时保留为独立变体。跨命名空间的资料各自保留。

重复条目优先沿用模组的名称、分类和标签。`status.json` 的 `mergedDatapackItems` 列出同时来自数据包的注册表导出条目 ID。数据包独有条目使用本轮的 `dpN` 编号，不复用上次同编号的图片。

中断图标任务时，已落盘的图标保留，物品等清单和预览页不会被未完成的数据重写。`status.json` 使用 `state: "FAILED"`、`cancelled: true`，`processed` 表示已处理条数。

### 输出

默认在 `.minecraft/meowarchive-export/`，可在 `config/meowarchive.json` 改 `outputDir`。

```text
meowarchive-export/
├─ status.json
├─ failures.txt                  失败/无可见模型/可疑明细，无异常时不生成
└─ <namespace>/
   ├─ <namespace>_items.json     物品，每行一条 JSON
   ├─ <namespace>_entities.json  实体，每行一条 JSON
   ├─ <namespace>_effects.json   效果，JSON 数组
   ├─ <namespace>_fluids.json    流体，每行一条 JSON（含变体）
   ├─ <namespace>_recipes.json   配方，每行一条 JSON（仅在配方导出时生成）
   ├─ <namespace>_guis.json      GUI 底图与画面变体（仅在配方导出时生成）
   ├─ <namespace>_animated-report.txt  配方底图动图判定明细
   ├─ <namespace>_structures.jsonl 结构，每行一条 JSON
   ├─ <namespace>_biomes.jsonl     群系，每行一条 JSON
   ├─ <namespace>_dimensions.jsonl 维度，每行一条 JSON
   ├─ structures/                 结构模型 JSON、3D 预览 HTML 与图集
   ├─ biomes/                     群系 JSON、地形预览 HTML 与图集
   ├─ dimensions/                 维度 JSON、地形预览 HTML 与图集
   ├─ preview.html               单文件预览页，图标内嵌
   ├─ <namespace>_recipes_preview.html  配方预览页
   ├─ icons/<path>_32.png
   ├─ icons/<path>_128.png
   └─ guis/<hash>.png|gif        配方底图与动图（由 guis.json 引用）
```

### 自动导出

不想每次手动点按钮时，可以把参数写进 `config/meowarchive-auto.json`。文件存在且 `namespace` 不为空时，客户端进入世界后会自动执行一次完整导出。

```json
{
  "namespace": "minecraft",
  "world": "meow-export",
  "targets": ["items", "entities", "effects", "fluids"],
  "sizes": [32, 128],
  "outputDir": "meowarchive-export",
  "effectNeutral": "BUFF",
  "embedIcons": true,
  "iconBrightness": 1.0,
  "autoConfirm": true,
  "exitWhenDone": false
}
```

`world` 可省略，省略时需要自己先进入世界。

| 字段 | 说明 |
|---|---|
| `namespace` | 要导出的命名空间，必填；留空即关闭自动导出 |
| `world` | 启动后自动进入该名字的存档；存档不存在时自动新建超平坦创造世界 |
| `targets` | 导出类型：`items`、`entities`、`effects`、`fluids`，缺省四类全导 |
| `sizes` | 图标尺寸列表，缺省 `[32, 128]` |
| `outputDir` | 输出目录，含义与 `config/meowarchive.json` 的同名项一致 |
| `effectNeutral` | 状态效果导出名，默认 `BUFF` |
| `entityRenderMode` | 实体图标渲染方式：默认虚空生成（旧版本配置值为 `void`，新版本为 `capture`）；`offscreen` 为离屏渲染 |
| `embedIcons` | 完整导出是否在 JSON 内嵌图标，默认 `true`。仅数据模式和预览页仍会内嵌图标 |
| `iconBrightness` | 图标亮度倍数，范围 0.5–3.0，默认 `1.0` |
| `autoConfirm` | 自动确认启动提示，默认 `true` |
| `exitWhenDone` | 导出结束后关闭客户端，默认 `false` |

自动配置只覆盖本次运行的内存值，不会写回 `config/meowarchive.json`。

## 配方导出

配方导出把「这个物品是怎么来的」导成数据：每条配方一行 JSON，附带干净的 GUI 底图与画面变体。它需要读取助手模组的配方枚举与界面绘制，因此有额外前提：

- **仅 NeoForge 端实现**；Fabric 端没有配方导出。
- 需要安装**配套的 JEI 构建**（本仓库不打包、不作为编译依赖）。未安装时界面不显示「导出配方」按钮，自动化侧按「没有可用的配方导出提供方」处理。
- 必须在已进入世界的客户端里运行；配方与图标一样依赖运行时注册表。

### 入口

1. `/meowarchive` 打开导出界面，左侧选中要导出的命名空间；
2. 点「导出配方」进入确认页；若该模组的配方依赖别家模组的机器或合成逻辑，在列表中勾选那些模组，它们不会被命名空间过滤掉；
3. 确认页顶部是「导出动图底图」开关，**默认关闭**（动画底图采集可能极慢）；点确认后开始。
4. 导出分三阶段推进：扫描图案 → 采集底图 → 渲染配方，进度与当前条目显示在界面上，完成后聊天栏给出条数、跳过数、失败数与预览页文件名。

无界面触发：在游戏目录放 `jei_export.txt`，首行为命名空间，第二行为可选条数上限，第三行为可选的联动模组（逗号分隔），第四行写 `gui` 表示只导底图。触发文件读取后即删除。也可以用 `/meowarchive rei <namespace>` 直接开始。

### 产物

```text
<namespace>_recipes.json        每条配方一行，字段见 docs/recipe-json.md
<namespace>_guis.json           每个布局一行：槽位几何、机器、底图变体（PNG/GIF 的 base64）
guis/<hash>.png|gif             底图文件，由 guis.json 的 file 字段引用
<namespace>_animated-report.txt 底图动图判定明细
<namespace>_recipes_preview.html 配方预览页
```

配方行不再内嵌整张底图，只保留 `gui` 与 `background` 引用；底图按布局归并，同一布局的不同画面作为 `variants` 挂在同一条 GUI 记录下。

### 动图

动画底图默认不采集。先跑一次静态导出，查看 `<namespace>_animated-report.txt`（制表符分隔：`底图 id / 类别 / 帧数 / static|animated`），把需要动的底图 id 或整个类别写进同目录的 `force-animated.txt`（UTF-8，每行一条，`#` 开头为注释），再导一次即可；未被指定的底图仍走静态快速路径。

## 构建

需要 JDK 25。仓库采用 MultiLoader 结构，已实现 Fabric 与 NeoForge 客户端。

```bash
./gradlew :fabric:build
./gradlew :neoforge:build
```

产物分别在 `fabric/build/libs/` 与 `neoforge/build/libs/`。

开发客户端：

```bash
./gradlew :fabric:runClient
./gradlew :neoforge:runClient
```

## 项目结构

```text
build-logic/  构建约定插件
common/       与加载器无关的导出逻辑（扫描、离屏渲染、JSON 写出、界面）
fabric/       Fabric 入口、命令、平台服务实现
neoforge/     NeoForge 入口、命令、平台服务实现
docs/         JSON 字段说明与架构设计
```

图标渲染基于当前版本的提交节点管线：新建 RGBA 纹理、以正交投影提交物品/实体模型、GPU 异步回读后转 PNG；
物品使用与物品图集一致的姿态，实体使用与实体预览（PIP）一致的姿态。

## 已知限制

- 支持 26.1.2 的 Fabric 与 NeoForge。导出在客户端执行；模组注册了物品「喵呜机」，不是纯客户端模组，客户端与服务端需保持一致。
- 实体渲染器如果依赖乘客、坐骑、特殊 AI 状态，可能渲染不出来，会在数据里标记。
- 物品、实体按注册名命名空间归属：附属模组复用前置注册项、往前置物品添加创造栏变体或改写前置实体实现时，导出器无法识别内容实际由哪个模组提供，这些条目会归入前置模组目录。
- 结构按 `worldgen/structure` 注册名归属，整体结构按注册表和当前数据包中的 `worldgen/structure/*.json` 取并集，同一 ID 只处理一次。附属模组通过数据包覆盖或 mixin 替换/改造前置结构时，结构仍归在前置模组下，不会出现在附属模组导出目录；依赖可选模组或运行时条件才注入的结构，条件未满足时也会尝试读取模板并输出局部预览。来源见 `structure.templateSource`；消费端统计当前实例实际启用的结构时，排除 `registered: false` 以及空占位行。
- 查看 JSONL 的 `data.meta.terrainSource.mode` 区分实际维度（`world`）、普通主世界采样（`normal`）、镜像（`mirror`）、指定群系（`fixed`）、维度噪声（`noise`）、参考图（`reference`）和仅定义（`empty`）。内存重建不执行全部装饰和模组事件，纯虚空且没有地表时保留定义。
- 排查群系缺图时，先区分“未找到群系”和“没有可读取的地表”。前者检查存档类型与模组的注入条件。例如 The Slumbering Omen 4.2 unfinished 的 `taintedscar` 需要主世界使用多噪声群系源，超平坦平原不会触发该注入。后者检查维度是否依赖额外的建筑生成或进入事件，例如 `fleshabysskeep` 的默认方块和流体均为空气。
- 为发现按维度注入的群系和稀有群系，导出器会扫描真实原版维度并可能在其采样点生成少量 2×2 区块。
- 结构导出有体积与高度保护上限（当前约 3200 万方块、384 格高）；超过上限的结构会跳过并写入占位行。
- 末影龙这类翼展远大于身高的实体按最长边适配，图中会偏扁。
- 物品默认条目是不带额外组件的默认 ItemStack；变体先来自创造物品栏分类，搜索栏补充项需组件可编码且图标与已有不同才新增；`registerName` 在物品 ID 后附带可用于 `/give` 的组件参数，文件名后缀只用于区分图标。
- 配方导出仅在 NeoForge 端、且安装配套 JEI 时可用；它不参与 job 文件与自动导出，只能从界面、`/meowarchive rei` 或 `jei_export.txt` 触发。附魔暂不导出。

## 许可

- 本仓库代码：MPL-2.0，见 [LICENSE](LICENSE)。
- 物品贴图 `assets/meowarchive/textures/item/miao_wu_ji.png` 为项目作者自制素材，随本仓库以 MPL-2.0 授权。
- Fabric API 为运行时依赖，不打包。

## 数据包物品导出

有些项目是**纯数据包**（不注册任何物品/方块），机器由"原版物品 + 数据模型组件"实现，例如 Factory Mechanics：机械钻头其实是 `minecraft:item_frame`，靠 `item_model` 组件显示成机器外观。这类内容不会被常规的物品/方块扫描发现。

为此提供独立的**数据包导出**：

1. 打开导出界面 → 点底部「**数据包导出…**」
2. 界面列出从配方里发现的命名空间，按可导出物品数排序，显示为 `模组名 (命名空间)`，例如 `Factory Mechanics (fm)`
3. 点某个条目即开始导出

### 产出

```
<输出目录>/<命名空间>/<命名空间>_items.json
<输出目录>/<命名空间>/icons/<序号>_32.png
<输出目录>/<命名空间>/icons/<序号>_128.png
<输出目录>/<命名空间>/preview.html
```

每条物品的关键字段：

```json
{
  "name": "Chute",
  "englishName": "Chute",
  "type": "Item",
  "registerName": "minecraft:item_frame[minecraft:entity_data={...},minecraft:item_name=\"Chute\",...]",
  "smallIcon": "...",
  "largeIcon": "..."
}
```

- `registerName` 是**完整的 `/give` 写法**（含数据组件），可直接复制到游戏里复现
- 图标按带组件的那份 ItemStack 渲染，所以显示的是机器外观而不是展示框

### 实现要点

- 数据来源：`RecipeManager` 里该命名空间的配方 → `recipe.display()` → `SlotDisplay.ItemStackSlotDisplay` → `stack().create()`
- 只保留**带组件**的产出（纯原版物品不属于该数据包）
- 按 `/give` 写法去重，一个物品只导一次
- 方块：这类数据包本身没有注册方块，不会产出方块条目

### 命令行触发（无人值守）

`config/meowarchive-auto.json` 里加 `datapack` 字段即可：

```json
{ "datapack": "fm", "world": "新的世界", "exitWhenDone": true }
```

## 第三方组件与许可义务

随 jar 打包（非运行时依赖）：

- **webp-imageio 0.3.3**（Apache-2.0）：`com/luciad/imageio/webp/**` 类与 `native/**` 原生库；许可证全文见 jar 内 `META-INF/licenses/APACHE-2.0-webp-imageio.txt`。
- **libwebp**（BSD-3-Clause）：随 webp-imageio 分发的原生二进制；全文见 `META-INF/licenses/BSD-3-Clause-libwebp.txt`。

运行时不打包：Fabric API（Apache-2.0）。汇总声明与其它说明见仓库根目录 `NOTICE` 及 jar 内 `META-INF/THIRD-PARTY-NOTICES.txt`。
